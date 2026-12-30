from __future__ import annotations
import base64
import hashlib
import hmac
import ipaddress
import json
import tempfile
import copy
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import queue
import secrets
import socket
import ssl
import threading
import time
from pathlib import Path
from urllib.parse import urlencode

from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.x509.oid import ExtendedKeyUsageOID, NameOID
from datetime import datetime, timedelta, timezone

PORT_DEFAULT = 38471
TOKEN_TTL = 600
SESSION_TTL = 1800
MAX_BODY = 131_072
MAX_ANSWER = 4_000


def is_private_ipv4(value: str) -> bool:
    try:
        address = ipaddress.ip_address(value)
        networks = (ipaddress.ip_network("10.0.0.0/8"), ipaddress.ip_network("172.16.0.0/12"), ipaddress.ip_network("192.168.0.0/16"))
        return address.version == 4 and any(address in network for network in networks)
    except ValueError:
        return False


def local_ipv4_addresses() -> list[str]:
    found: set[str] = set()
    try:
        for info in socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET, socket.SOCK_STREAM):
            value = info[4][0]
            if is_private_ipv4(value):
                found.add(value)
    except OSError:
        pass
    return sorted(found)


def create_certificate(ip_text: str) -> tuple[bytes, bytes, str]:
    address = ipaddress.ip_address(ip_text)
    key = ec.generate_private_key(ec.SECP256R1())
    name = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, "Chronos local lesson")])
    now = datetime.now(timezone.utc)
    cert = (x509.CertificateBuilder().subject_name(name).issuer_name(name).public_key(key.public_key())
        .serial_number(x509.random_serial_number()).not_valid_before(now - timedelta(minutes=2))
        .not_valid_after(now + timedelta(days=2)).add_extension(x509.SubjectAlternativeName([x509.IPAddress(address)]), critical=False)
        .add_extension(x509.BasicConstraints(ca=False, path_length=None), critical=True)
        .add_extension(x509.KeyUsage(digital_signature=True, content_commitment=False, key_encipherment=False,
            data_encipherment=False, key_agreement=False, key_cert_sign=False, crl_sign=False,
            encipher_only=None, decipher_only=None), critical=True)
        .add_extension(x509.ExtendedKeyUsage([ExtendedKeyUsageOID.SERVER_AUTH]), critical=False)
        .sign(key, hashes.SHA256()))
    cert_bytes = cert.public_bytes(serialization.Encoding.PEM)
    key_bytes = key.private_bytes(serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8, serialization.NoEncryption())
    digest = hashlib.sha256(key.public_key().public_bytes(serialization.Encoding.DER,
        serialization.PublicFormat.SubjectPublicKeyInfo)).digest()
    pin = "sha256/" + base64.b64encode(digest).decode("ascii")
    return cert_bytes, key_bytes, pin


LESSON_FIELDS = frozenset({
    "title", "coreIdea", "analogy", "outline", "steps", "workedExample", "commonMistake",
    "recallQuestion", "transferQuestion",
})


def valid_text(value, limit=MAX_ANSWER):
    # Kotlin String.length counts UTF-16 units. Do not truncate emoji or code.
    try:
        return isinstance(value, str) and "\x00" not in value and len(value.encode("utf-16-le")) <= 2 * limit
    except UnicodeError:
        return False


def valid_draft(value):
    return (isinstance(value, dict) and set(value) == {"recall", "transfer"}
            and all(valid_text(value[key]) for key in value))


def valid_lesson(value):
    return (isinstance(value, dict) and set(value) <= LESSON_FIELDS
            and all(valid_text(text, 24_000) for text in value.values())
            and all(value.get(field, "").strip() for field in ("title", "recallQuestion", "transferQuestion"))
            and sum(map(len, value.values())) <= 24_000)


def matches(candidate, expected):
    return (isinstance(candidate, str) and candidate.isascii() and expected is not None
            and hmac.compare_digest(candidate, expected))


class PairStore:
    """One lesson, one phone, one coherent revision. Everything stays in memory."""

    def __init__(self, token, expires_at):
        self.lock = threading.RLock()
        self.token = token
        self.token_expires_at = expires_at
        self.session_token = None
        self.session_expires_at = 0
        self.lesson = None
        self.session = None
        self.events = queue.SimpleQueue()
        self.closed = False

    def paired(self, token, payload):
        with self.lock:
            if (self.closed or self.session is not None or time.time() >= self.token_expires_at
                    or not matches(token, self.token) or not isinstance(payload, dict)):
                return None
            lesson_id = payload.get("lessonId")
            lesson = payload.get("lesson")
            draft = payload.get("draft")
            if not lesson_id or not valid_text(lesson_id, 128) or not valid_lesson(lesson) or not valid_draft(draft):
                return None
            self.token = None
            self.session_token = secrets.token_urlsafe(32)
            self.session_expires_at = time.time() + SESSION_TTL
            self.lesson = dict(lesson)
            self.session = {"revision": 0, "draft": dict(draft), "conflict": None}
            self.events.put("pair")
            return {"status": "paired", "sessionToken": self.session_token}

    def live(self):
        return self.session is not None and not self.closed and time.time() < self.session_expires_at

    def auth(self, bearer):
        with self.lock:
            return self.live() and matches(bearer, self.session_token)

    def state(self):
        with self.lock:
            return copy.deepcopy(self.session) if self.live() else None

    def apply(self, side, base, draft):
        with self.lock:
            if not self.live() or side not in ("phone", "computer") or not valid_draft(draft):
                return False, {"error": "invalid edit"}
            current = self.session
            if current["conflict"] is not None:
                return False, self.state()
            if current["draft"] == draft:
                # The previous response may have been lost after committing.
                return True, self.state()
            if base != current["revision"]:
                other = "computer" if side == "phone" else "phone"
                current["conflict"] = {side: dict(draft), other: current["draft"]}
                current["revision"] += 1
                self.events.put("conflict")
                return False, self.state()
            current["draft"] = dict(draft)
            current["revision"] += 1
            self.events.put(side)
            return True, self.state()

    def resolve(self, choice, base):
        with self.lock:
            if not self.live() or choice not in ("phone", "computer"):
                return False, {"error": "invalid choice"}
            conflict = self.session["conflict"]
            if not conflict or self.session["revision"] != base:
                return False, self.state()
            self.session["draft"] = conflict[choice]
            self.session["conflict"] = None
            self.session["revision"] += 1
            self.events.put("resolved")
            return True, self.state()

    def close(self):
        with self.lock:
            if self.closed:
                return
            self.closed = True
            self.lesson = self.session = self.session_token = self.token = None
            self.events.put("close")


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, fmt, *args):
        pass  # Pairing and classroom content have no place in access logs.

    def send_json(self, code, value):
        body = json.dumps(value, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
        self.send_response(code)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Cache-Control", "no-store")
        self.send_header("X-Content-Type-Options", "nosniff")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def allowed(self):
        header = self.headers.get("Authorization", "")
        return header.startswith("Bearer ") and self.server.store.auth(header[7:])

    def do_GET(self):
        if self.path != "/v1/state" or not self.allowed():
            return self.send_json(404, {"error": "not found"})
        value = self.server.store.state()
        self.send_json(200 if value else 410, value or {"error": "session expired"})

    def do_POST(self):
        try:
            if self.headers.get_content_type() != "application/json" or "Transfer-Encoding" in self.headers:
                raise ValueError
            size = int(self.headers.get("Content-Length", "0"))
            if not 2 <= size <= MAX_BODY:
                raise ValueError
            body = json.loads(self.rfile.read(size))
            if not isinstance(body, dict):
                raise ValueError
        except (ValueError, UnicodeError, RecursionError):
            self.close_connection = True
            return self.send_json(400, {"error": "invalid request"})
        store = self.server.store
        if self.path == "/v1/pair":
            result = store.paired(body.get("token"), body)
            return self.send_json(200 if result else 403, result or {"error": "invalid pairing"})
        if not self.allowed():
            return self.send_json(404, {"error": "not found"})
        if self.path == "/v1/close":
            store.close()
            return self.send_json(200, {"closed": True})
        base = body.get("baseRevision")
        if type(base) is not int or base < 0:
            return self.send_json(400, {"error": "invalid revision"})
        if self.path == "/v1/draft":
            ok, state = store.apply("phone", base, {k: body.get(k) for k in ("recall", "transfer")})
        elif self.path == "/v1/resolve":
            ok, state = store.resolve(body.get("choice"), base)
        else:
            return self.send_json(404, {"error": "not found"})
        self.send_json(200 if ok else 400 if "error" in state else 409, state)


class LessonServer(ThreadingHTTPServer):
    daemon_threads = True
    allow_reuse_address = False

    def __init__(self, address, store, cert_bytes, key_bytes):
        self.store = store
        self.connections = threading.BoundedSemaphore(8)
        context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        context.minimum_version = ssl.TLSVersion.TLSv1_2
        with tempfile.TemporaryDirectory(prefix="chronos-") as directory:
            chain = Path(directory) / "server.pem"
            chain.write_bytes(cert_bytes + key_bytes)
            context.load_cert_chain(str(chain))
        self.context = context
        super().__init__(address, Handler)

    def process_request(self, request, client_address):
        if not self.connections.acquire(blocking=False):
            request.close()
            return
        try:
            super().process_request(request, client_address)
        except BaseException:
            self.connections.release()
            raise

    def process_request_thread(self, request, client_address):
        # One slow handshake should not block accepting the phone or closing the app.
        try:
            request.settimeout(10)
            with self.context.wrap_socket(request, server_side=True) as wrapped:
                self.finish_request(wrapped, client_address)
        except OSError:
            pass
        finally:
            request.close()
            self.connections.release()


def start_server(bind_ip, port):
    if not is_private_ipv4(bind_ip) or port not in range(1024, 65536):
        raise ValueError("请选择电脑真实的局域网 IPv4 和 1024–65535 的端口。")
    token = secrets.token_urlsafe(32)
    store = PairStore(token, time.time() + TOKEN_TTL)
    cert, key, pin = create_certificate(bind_ip)
    server = LessonServer((bind_ip, port), store, cert, key)
    link = "chronos-link://connect?" + urlencode({"url": f"https://{bind_ip}:{port}", "token": token, "pin": pin})
    threading.Thread(target=server.serve_forever, args=(0.1,), daemon=True).start()
    return server, link
