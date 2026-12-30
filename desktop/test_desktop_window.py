import os
import time
import tkinter as tk
import unittest
from http.server import ThreadingHTTPServer
from unittest.mock import patch

import chronos_desktop as desktop
from pairing import PairStore


@unittest.skipUnless(os.environ.get("CHRONOS_TEST_TK") == "1", "Requires a graphical Windows session")
class DesktopWindowTests(unittest.TestCase):
    def setUp(self):
        self.root = tk.Tk()
        self.root.withdraw()
        self.ui = desktop.DesktopApp(self.root)
        self.addCleanup(self.ui.close)
        self.addCleanup(self.ui.stop)
        self.store = PairStore("local-test", time.time() + 60)
        self.server = unittest.mock.Mock(spec=ThreadingHTTPServer)
        self.server.store = self.store
        self.ui.ip.set("192.168.1.40")
        with patch.object(desktop, "start_server", return_value=(self.server, "chronos-link://connect?fixture")):
            self.ui.start()
        self.assertIsNotNone(self.ui.photo)
        self.store.paired("local-test", {"lessonId": "one", "lesson": {
            "title": "课题", "coreIdea": "演示", "steps": "方法一", "recallQuestion": "问一", "transferQuestion": "问二"},
            "draft": {"recall": "草稿", "transfer": "文字"}})
        self.ui.read_events(self.store)
        self.root.update()

    def test_window_sends_twice_and_erases_lesson_on_stop(self):
        self.assertEqual("", self.ui.link)
        self.assertEqual("课题", self.ui.heading["text"])
        self.assertIn("问二", self.ui.body.get("1.0", "end"))
        for change in ["a", "b"]:
            self.ui.recall.insert("end", change)
            self.root.update()
            self.assertEqual("normal", self.ui.send["state"])
            self.ui.send.invoke()
            self.assertEqual(self.ui.answers(), self.store.state()["draft"])
        self.ui.stop()
        self.assertIsNone(self.store.state())
        self.assertEqual({"recall": "", "transfer": ""}, self.ui.answers())
        self.assertFalse(self.ui.body.get("1.0", "end").strip())

    def test_phone_change_before_first_keypress_cannot_overwrite_local_work(self):
        self.store.apply("phone", 0, {"recall": "手机修改", "transfer": "另一项"})
        self.ui.recall.insert("end", "旧版本上的新输入")
        self.root.update()
        self.ui.read_events(self.store)
        self.ui.send_answer()
        conflict = self.store.state()
        self.assertEqual("手机修改", conflict["conflict"]["phone"]["recall"])
        self.assertEqual("草稿旧版本上的新输入", conflict["conflict"]["computer"]["recall"])
        self.store.resolve("phone", conflict["revision"])
        self.ui.read_events(self.store)
        self.assertEqual("手机修改", self.ui.answers()["recall"])

    def test_accidental_close_does_not_discard_unsubmitted_drafts(self):
        self.ui.transfer.insert("end", "不小心按了退出")
        with patch.object(desktop.messagebox, "askyesno", return_value=False) as confirm:
            self.ui.close()
            confirm.assert_called_once()
        self.assertTrue(self.store.live())
        self.assertIn("不小心", self.ui.answers()["transfer"])
        with patch.object(desktop.messagebox, "askyesno", return_value=True):
            self.ui.request_stop()
        self.assertIsNone(self.store.state())
        self.assertEqual("", self.ui.answers()["transfer"])

    def test_refreshing_network_list_after_connecting_wifi(self):
        self.ui.stop()
        self.ui.ip.set("")
        with patch.object(desktop, "local_ipv4_addresses", return_value=["192.168.1.30"]):
            self.ui.refresh_addresses()
        self.assertEqual("192.168.1.30", self.ui.ip.get())
