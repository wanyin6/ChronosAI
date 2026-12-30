"""Local-only peer used by the Android client contract test. No credentials or user files."""
import base64
import json
import secrets
import threading
import time
from urllib.parse import urlencode

import segno
from pairing import LessonServer, PairStore, create_certificate


def main():
    token = secrets.token_urlsafe(32)
    store = PairStore(token, time.time() + 45)
    cert, key, pin = create_certificate("127.0.0.1")
    with LessonServer(("127.0.0.1", 0), store, cert, key) as server:
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        try:
            # The JVM fixture substitutes loopback only after validating the real QR format.
            link = "chronos-link://connect?" + urlencode({
                "url": f"https://192.168.1.23:{server.server_port}", "token": token, "pin": pin})
            qr = segno.make_qr(link, error="m")
            pixels = bytes(pixel for row in qr.matrix_iter(scale=4, border=4) for pixel in row)
            print(base64.b64encode(pixels).decode(), flush=True)
            while not store.closed:
                command = input()
                if command == "inspect":
                    print(json.dumps(sorted(store.lesson or {})), flush=True)
                elif command == "answer":
                    success, _ = store.apply("computer", 0, {"recall": "PC", "transfer": "电脑新情境"})
                    print("ok" if success else "conflict", flush=True)
                elif command == "done":
                    break
        finally:
            server.shutdown()


if __name__ == "__main__":
    main()
