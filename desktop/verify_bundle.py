"""Offline installation check for the portable build. No network adapter or account required."""
import http.client
import json
import secrets
import ssl
import threading
import time
import tkinter as tk
import base64

from pairing import LessonServer, PairStore, create_certificate


def check_bundle(window_type, qr_png):
    root = tk.Tk()
    root.withdraw()
    window = window_type(root)
    try:
        image = tk.PhotoImage(data=base64.b64encode(qr_png("chronos-check", 3)))
        if image.width() < 60:
            raise RuntimeError("QR rendering failed")
        token = secrets.token_urlsafe(32)
        store = PairStore(token, time.time() + 30)
        cert, key, _ = create_certificate("127.0.0.1")
        server = LessonServer(("127.0.0.1", 0), store, cert, key)
        threading.Thread(target=server.serve_forever, args=(0.05,), daemon=True).start()
        window.server = server
        peer = http.client.HTTPSConnection("127.0.0.1", server.server_port, timeout=4,
                                           context=ssl.create_default_context(cadata=cert.decode("ascii")))
        try:
            lesson = {"title": "自检", "recallQuestion": "问题一", "transferQuestion": "问题二"}
            payload = {"token": token, "lessonId": "sample", "lesson": lesson, "draft": {"recall": "", "transfer": ""}}
            peer.request("POST", "/v1/pair", json.dumps(payload), {"Content-Type": "application/json"})
            reply = json.loads(peer.getresponse().read())
            window.read_events(store)
            if window.heading["text"] != lesson["title"]:
                raise RuntimeError("Classroom unavailable")
            window.recall.insert("1.0", "中文测试")
            window.transfer.insert("1.0", "return 42")
            window.send_answer()
            peer.request("GET", "/v1/state", headers={"Authorization": "Bearer " + reply["sessionToken"]})
            state = json.loads(peer.getresponse().read())
            if state["draft"] != window.answers() or state["revision"] != 1:
                raise RuntimeError("Draft transfer failed")
        finally:
            peer.close()
    finally:
        window.stop()
        window.close()
