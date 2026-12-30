import base64
import hashlib
import ipaddress
import json
import secrets
import ssl
import threading
import time
import unittest
import urllib.error
import urllib.request
from concurrent.futures import ThreadPoolExecutor

from cryptography import x509
from cryptography.hazmat.primitives import serialization
from cryptography.x509.oid import ExtendedKeyUsageOID

import pairing as app


def draft(recall, transfer="练习"):
    return {"recall": recall, "transfer": transfer}


class DesktopPairingTests(unittest.TestCase):
    def setUp(self):
        self.token = secrets.token_urlsafe(32)
        self.store = app.PairStore(self.token, time.time() + 10)
        self.payload = {"lessonId": "lesson-1", "lesson": {
            "title": "函数", "coreIdea": "输入与输出",
            "recallQuestion": "Recall", "transferQuestion": "Apply in a new situation",
        }, "draft": draft("手机初稿")}

    def pair(self):
        result = self.store.paired(self.token, self.payload)
        self.assertEqual("paired", result["status"])
        return result["sessionToken"]

    def test_rfc1918_only(self):
        for ip in ["10.0.1.3", "172.16.1.1", "172.31.255.254", "192.168.1.5"]:
            self.assertTrue(app.is_private_ipv4(ip), ip)
        for ip in ["127.0.0.1", "169.254.10.2", "8.8.8.8", "100.64.0.1", "192.0.2.2", "::1"]:
            self.assertFalse(app.is_private_ipv4(ip), ip)

    def test_ephemeral_certificate_pins_spki_and_ip_san(self):
        cert_pem, key_pem, pin = app.create_certificate("192.168.2.33")
        cert = x509.load_pem_x509_certificate(cert_pem)
        self.assertEqual([ipaddress.ip_address("192.168.2.33")],
                         cert.extensions.get_extension_for_class(x509.SubjectAlternativeName).value
                         .get_values_for_type(x509.IPAddress))
        self.assertIn(ExtendedKeyUsageOID.SERVER_AUTH, cert.extensions.get_extension_for_class(x509.ExtendedKeyUsage).value)
        self.assertTrue(cert.extensions.get_extension_for_class(x509.KeyUsage).value.digital_signature)
        public = cert.public_key().public_bytes(serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo)
        self.assertEqual("sha256/" + base64.b64encode(hashlib.sha256(public).digest()).decode(), pin)
        self.assertNotIn(key_pem, cert_pem)

    def test_pair_is_single_use_and_session_token_is_distinct(self):
        first = self.pair()
        self.assertNotEqual(self.token, first)
        self.assertFalse(self.store.auth(self.token))
        self.assertTrue(self.store.auth(first))
        self.assertIsNone(self.store.paired(self.token, self.payload))
        self.assertNotIn("lesson", self.store.state())

    def test_stale_edit_preserves_both_until_explicit_choice(self):
        self.pair()
        ok, state = self.store.apply("phone", 0, draft("手机"))
        self.assertTrue(ok)
        ok, clash = self.store.apply("computer", 0, draft("电脑"))
        self.assertFalse(ok)
        self.assertEqual({"phone": draft("手机"), "computer": draft("电脑")}, clash["conflict"])
        self.assertFalse(self.store.resolve("computer", 1)[0])
        self.assertFalse(self.store.apply("computer", 2, draft("覆盖"))[0])
        self.assertEqual(clash, self.store.state())
        ok, state = self.store.resolve("computer", clash["revision"])
        self.assertTrue(ok)
        self.assertEqual(draft("电脑"), state["draft"])
        self.assertIsNone(state["conflict"])

    def test_concurrent_drafts_keep_both_and_duplicate_delivery_is_idempotent(self):
        self.pair()
        with ThreadPoolExecutor(max_workers=2) as pool:
            values = list(pool.map(lambda side: self.store.apply(side, 0, draft(side)), ["computer", "phone"]))
        self.assertEqual(1, sum(ok for ok, _ in values))
        clash = self.store.state()
        self.assertEqual({k: draft(k) for k in ("phone", "computer")}, clash["conflict"])
        ok, state = self.store.resolve("phone", clash["revision"])
        self.assertTrue(ok)
        self.assertEqual((True, state), self.store.apply("phone", 0, draft("phone")))

    def test_session_expiry_and_closed_state_are_enforced(self):
        session = self.pair()
        self.store.session_expires_at = time.time() - 1
        self.assertFalse(self.store.auth(session))
        self.assertIsNone(self.store.state())
        self.assertFalse(self.store.apply("phone", 0, draft("late"))[0])
        self.store.close()
        self.assertIsNone(self.store.lesson)
        self.assertIsNone(self.store.session_token)
        self.assertIsNone(self.store.token)

    def test_rejects_private_fields_and_too_long_answers_without_truncating(self):
        rejected = {**self.payload, "lesson": {**self.payload["lesson"], "expectedAnswer": "private"}}
        self.assertIsNone(self.store.paired(self.token, rejected))
        self.pair()
        self.assertTrue(self.store.apply("phone", 0, draft("🔬" * 2000))[0])
        self.assertFalse(self.store.apply("computer", 1, draft("🔬" * 2001))[0])
        self.assertEqual(1, self.store.state()["revision"])

    def test_https_loopback_auth_and_payload_contract(self):
        cert, key, _ = app.create_certificate("127.0.0.1")
        server = app.LessonServer(("127.0.0.1", 0), self.store, cert, key)
        self.addCleanup(server.server_close)
        self.addCleanup(server.shutdown)
        threading.Thread(target=server.serve_forever, daemon=True).start()
        base = "https://127.0.0.1:" + str(server.server_port)
        context = ssl.create_default_context(cadata=cert.decode())
        client = urllib.request.build_opener(urllib.request.ProxyHandler({}), urllib.request.HTTPSHandler(context=context))

        def call(path, data=None, token=None):
            headers = {"Content-Type": "application/json"}
            if token:
                headers["Authorization"] = "Bearer " + token
            body = json.dumps(data).encode() if data is not None else None
            request = urllib.request.Request(base + "/v1/" + path, data=body, headers=headers)
            with client.open(request, timeout=3) as response:
                return json.load(response)

        with self.assertRaises(urllib.error.HTTPError) as error:
            call("pair", {"token": "wrong"})
        self.assertEqual(403, error.exception.code)
        with self.assertRaises(urllib.error.HTTPError) as unauthenticated:
            call("state")
        self.assertEqual(404, unauthenticated.exception.code)
        token = call("pair", {**self.payload, "token": self.token})["sessionToken"]
        self.assertEqual(self.store.state(), call("state", token=token))
        self.assertEqual(1, call("draft", {"baseRevision": 0, **draft("new")}, token)["revision"])
        self.assertTrue(call("close", {}, token)["closed"])
        self.assertFalse(self.store.auth(token))


if __name__ == "__main__":
    unittest.main()
