"""Private desktop worksheet. All network state is owned by a single window."""
import base64
import io
import queue
import sys
import time
import tkinter as tk
from tkinter import messagebox, ttk

import segno

from pairing import PORT_DEFAULT, local_ipv4_addresses, start_server, valid_draft

PAPER, WHITE, INK, SEA, MUTED = "#f1f6f4", "#ffffff", "#123831", "#006b5a", "#44695f"


def qr_png(link, scale=5):
    buffer = io.BytesIO()
    segno.make_qr(link, error="m").save(buffer, kind="png", scale=scale, border=4)
    return buffer.getvalue()


class DesktopApp:
    def __init__(self, root):
        self.root = root
        root.title("Chronos · 电脑课堂")
        if sys.platform == "win32" and getattr(sys, "frozen", False):
            try:
                root.iconbitmap(default=sys.executable)
            except tk.TclError:
                pass
        root.configure(bg=PAPER)
        root.geometry(f"{min(1050, root.winfo_screenwidth()-40)}x{min(790, root.winfo_screenheight()-96)}")
        root.minsize(680, 570)
        self.server = None
        self.link = ""
        self.copied = False
        self.photo = None
        self.base = 0
        self.last_shown = {"recall": "", "transfer": ""}
        self.status = tk.StringVar()
        self.timer = tk.StringVar()
        self.ips = local_ipv4_addresses()
        self.ip = tk.StringVar(value=self.ips[0] if self.ips else "")
        self.port = tk.StringVar(value=str(PORT_DEFAULT))
        self._build()
        self.reset()
        root.protocol("WM_DELETE_WINDOW", self.close)
        self.tick_id = root.after(200, self.tick)

    @staticmethod
    def label(parent, text="", size=11, color=INK, bold=False, **kwargs):
        return tk.Label(parent, text=text, bg=parent["bg"], fg=color,
                        font=("Microsoft YaHei UI", size, "bold" if bold else "normal"), **kwargs)

    @staticmethod
    def button(parent, text, command, primary=False):
        return tk.Button(parent, text=text, command=command, bd=0, relief="flat", cursor="hand2",
                         font=("Microsoft YaHei UI", 10, "bold"), bg=SEA if primary else "#dcece6",
                         fg=WHITE if primary else SEA, padx=16, pady=8,
                         activeforeground=WHITE, activebackground="#005044")

    @staticmethod
    def editor(parent, rows):
        frame = tk.Frame(parent, bg=WHITE, highlightthickness=1, highlightbackground="#d9e6e1")
        frame.pack(fill="both", expand=True, pady=(5, 12))
        text = tk.Text(frame, height=rows, width=16, wrap="word", font=("Microsoft YaHei UI", 11),
                       foreground=INK, background=WHITE, insertbackground=SEA,
                       padx=12, pady=10, spacing3=4, relief="flat", undo=False)
        scroll = ttk.Scrollbar(frame, orient="vertical", command=text.yview)
        text.configure(yscrollcommand=scroll.set)
        scroll.pack(side="right", fill="y")
        text.pack(fill="both", expand=True)
        return text

    def _build(self):
        bar = tk.Frame(self.root, bg=INK, padx=22, pady=11)
        bar.pack(fill="x")
        self.label(bar, "Chronos   /   电脑课堂", 16, WHITE, True).pack(side="left")
        self.end = self.button(bar, "结束连接", self.request_stop)
        self.end.pack(side="right")
        self.label(bar, textvariable=self.timer, color="#bedfd1").pack(side="right", padx=16)
        self.label(self.root, textvariable=self.status, color=SEA, anchor="w", justify="left", wraplength=640).pack(
            side="bottom", fill="x", padx=22, pady=10)
        self.setup = tk.Frame(self.root, bg=WHITE, padx=16, pady=12)
        self.label(self.setup, "让手机上的课堂在这里继续", 16, INK, True).pack(pady=(0, 4))
        self.label(self.setup, "连接同一可信 Wi-Fi，在手机课堂选择「扫码连接」。", color=MUTED).pack()
        settings = tk.Frame(self.setup, bg=WHITE)
        settings.pack(pady=10)
        self.label(settings, "本机 IPv4").pack(side="left")
        self.combo = ttk.Combobox(settings, textvariable=self.ip, values=self.ips, width=18,
                                  postcommand=self.refresh_addresses)
        self.combo.pack(side="left", padx=8)
        self.label(settings, "端口").pack(side="left")
        self.entry = ttk.Entry(settings, textvariable=self.port, width=7)
        self.entry.pack(side="left", padx=8)
        self.start_button = self.button(settings, "生成配对码", self.start, True)
        self.start_button.pack(side="left", padx=6)
        self.copy = self.button(self.setup, "复制一次性链接", self.copy_link)
        self.copy.pack(side="bottom", pady=4)
        self.qr = self.label(self.setup, color=MUTED, justify="center")
        self.qr.pack(expand=True)
        self.lesson = tk.Frame(self.root, bg=PAPER)
        self.heading = self.label(self.lesson, size=15, bold=True, anchor="w", justify="left", wraplength=620)
        self.heading.pack(fill="x", pady=(0, 10))
        pane = tk.PanedWindow(self.lesson, bg=PAPER, borderwidth=0, sashwidth=12, sashrelief="flat")
        pane.pack(fill="both", expand=True)
        left, right = (tk.Frame(pane, bg=WHITE, padx=14, pady=12) for _ in range(2))
        pane.add(left, minsize=240, stretch="always", width=440)
        pane.add(right, minsize=290, stretch="always", width=500)
        self.label(left, "讲义与问题", 12, SEA, True).pack(anchor="w")
        self.body = self.editor(left, 13)
        self.body.tag_configure("section", font=("Microsoft YaHei UI", 11, "bold"), foreground=SEA, spacing1=6)
        self.send = self.button(right, "把草稿传回手机", self.send_answer, True)
        self.send.pack(side="bottom", fill="x")
        self.label(right, "只同步草稿，提交评分请回到手机。", 10, MUTED).pack(side="bottom", pady=4)
        self.label(right, "01   主动回忆", 12, SEA, True).pack(anchor="w")
        self.recall = self.editor(right, 5)
        self.label(right, "02   迁移应用", 12, SEA, True).pack(anchor="w")
        self.transfer = self.editor(right, 5)
        for text in (self.recall, self.transfer):
            text.bind("<<Modified>>", self.on_edit)

    def reset(self):
        self.lesson.pack_forget()
        self.setup.pack(fill="both", expand=True, padx=20, pady=(14, 0))
        self.timer.set("")
        self.end.config(state="disabled")
        self.copy.config(state="disabled")
        self.qr.config(image="", text="配对码只使用一次，10 分钟后失效。\n电脑不会接收 API 密钥、教务 Cookie 或原始附件。")
        self.photo = None
        self.start_button.config(state="normal")
        self.combo.config(state="normal")
        self.entry.config(state="normal")
        self.status.set("未开启网络监听。只在自己信任的电脑和局域网上配对。")
        self.heading.config(text="")
        for text in (self.body, self.recall, self.transfer):
            text.config(state="normal")
            text.delete("1.0", "end")
            text.edit_modified(False)
        self.last_shown = {"recall": "", "transfer": ""}
        self.base = 0

    def start(self):
        if self.server:
            return
        try:
            ip = self.ip.get().strip()
            self.server, self.link = start_server(ip, int(self.port.get()))
            height = max(210, self.setup.winfo_height() - 220)
            size = segno.make_qr(self.link, error="m").symbol_size(border=4)[0]
            self.photo = tk.PhotoImage(data=base64.b64encode(qr_png(self.link, max(2, min(6, height // size)))))
        except (ValueError, OSError, tk.TclError):
            self.stop()
            messagebox.showerror("配对未启动", "请检查本机局域网地址和端口。端口已占用时，请换一个 1024 到 65535 之间的数字。")
            return
        self.qr.config(image=self.photo, text="")
        self.copy.config(state="normal")
        self.end.config(state="normal")
        for widget in (self.combo, self.entry, self.start_button):
            widget.config(state="disabled")
        self.status.set(f"等待手机连接  ·  {ip}:{self.port.get()}   请不要分享二维码和链接。")

    def refresh_addresses(self):
        self.ips = local_ipv4_addresses()
        self.combo.configure(values=self.ips)
        if self.ips and not self.ip.get().strip():
            self.ip.set(self.ips[0])

    def copy_link(self):
        if self.link:
            self.root.clipboard_clear()
            self.root.clipboard_append(self.link)
            self.copied = True
            self.status.set("一次性链接已复制，请勿对外分享。")

    def clear_link(self):
        if self.copied:
            try:
                if self.link and self.root.clipboard_get() == self.link:
                    self.root.clipboard_clear()
            except tk.TclError:
                pass
        self.copied = False
        self.link = ""
        self.qr.config(image="")
        self.photo = None

    def show_lesson(self, lesson):
        self.clear_link()
        self.setup.pack_forget()
        self.lesson.pack(fill="both", expand=True, padx=20, pady=(12, 0))
        self.heading.config(text=lesson["title"][:70])
        self.body.config(state="normal")
        self.body.delete("1.0", "end")
        sections = [("核心概念", "coreIdea"), ("换个角度", "analogy"), ("概念图", "outline"),
                    ("方法", "steps"), ("示例", "workedExample"), ("易错点", "commonMistake"),
                    ("01   主动回忆", "recallQuestion"), ("02   迁移应用", "transferQuestion")]
        for label, key in sections:
            if lesson.get(key):
                self.body.insert("end", label + "\n", "section")
                self.body.insert("end", lesson[key] + "\n\n")
        self.body.config(state="disabled")
        self.status.set("连接成功。可在左边阅读，在右边作答。离开手机课堂会结束连接。")

    def answers(self):
        return {key: getattr(self, key).get("1.0", "end-1c") for key in ("recall", "transfer")}

    def display(self, state):
        self.base = state["revision"]
        self.last_shown = state["draft"]
        for key, value in self.last_shown.items():
            editor = getattr(self, key)
            editor.config(state="normal")
            editor.delete("1.0", "end")
            editor.insert("1.0", value)
            editor.edit_modified(False)
        self.send.config(state="disabled")

    def on_edit(self, event):
        if not event.widget.edit_modified():
            return
        event.widget.edit_modified(False)
        if self.server and self.server.store.live():
            dirty = self.last_shown != self.answers()
            self.send.config(state="normal" if dirty else "disabled")
            if dirty:
                self.status.set("电脑有未发送的修改。发送后请在手机上确认。")

    def send_answer(self):
        answers = self.answers()
        if not self.server or not self.server.store.live():
            return
        if not valid_draft(answers):
            messagebox.showwarning("请缩短答案", "每题最多 4000 字，部分符号占两格。")
            return
        ok, result = self.server.store.apply("computer", self.base, answers)
        if ok:
            self.base = result["revision"]
            self.last_shown = answers
            self.send.config(state="disabled")
            self.status.set("草稿已发送。请在手机查看并提交检验。")
        else:
            self.show_conflict()

    def show_conflict(self):
        self.status.set("两端都修改了草稿。两份已保留，请在手机上选择。")
        for widget in (self.recall, self.transfer, self.send):
            widget.config(state="disabled")

    def tick(self):
        if self.server:
            store = self.server.store
            seconds = int((store.session_expires_at or store.token_expires_at) - time.time())
            if store.closed or seconds < 0:
                self.stop("手机已断开或配对已过期，电脑已清除本课内容。")
            else:
                label = "即将结束，请发送草稿" if store.live() and seconds <= 90 else "剩余"
                self.timer.set(f"{label} {seconds // 60:02d}:{seconds % 60:02d}")
                self.read_events(store)
        self.tick_id = self.root.after(200, self.tick)

    def read_events(self, store):
        while True:
            try:
                kind = store.events.get_nowait()
            except queue.Empty:
                return
            with store.lock:
                state = store.state()
                lesson = store.lesson
            if not state or not lesson:
                return
            if kind == "pair":
                self.show_lesson(lesson)
                self.display(state)
            if state["conflict"]:
                self.show_conflict()
            elif kind == "resolved":
                self.display(state)
                self.status.set("已采用手机上选定的版本。")
            elif kind == "phone":
                if self.answers() == self.last_shown:
                    self.display(state)
                    self.status.set("手机修改已同步。")
                else:
                    self.status.set("手机也有新修改。发送后请在手机选择要保留的版本。")

    def request_stop(self):
        if self.server and self.server.store.live() and self.last_shown != self.answers():
            if not messagebox.askyesno("还有未发送的草稿", "断开后这份修改会丢失。确定放弃修改并断开吗？",
                                       default=messagebox.NO, parent=self.root):
                return False
        self.stop()
        return True

    def stop(self, message="连接已结束，电脑已清除这节课的内容。"):
        if self.server:
            self.server.store.close()
            self.server.shutdown()
            self.server.server_close()
            self.server = None
        self.clear_link()
        self.reset()
        self.status.set(message)

    def close(self):
        if not self.request_stop():
            return
        self.root.after_cancel(self.tick_id)
        self.root.destroy()


if __name__ == "__main__":
    if sys.argv[1:] == ["--self-test"]:
        # Run entirely on loopback and never display or persist test credentials.
        try:
            from verify_bundle import check_bundle
            check_bundle(DesktopApp, qr_png)
        except Exception:
            sys.exit(1)
        sys.exit(0)
    root = tk.Tk()
    DesktopApp(root)
    root.mainloop()
