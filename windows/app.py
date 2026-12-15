"""PDF to EPUB for Windows. Window code only; the work is done in converter.py."""
import json
import multiprocessing as mp
import os
import queue
import subprocess
import sys
import threading
import time
import tkinter as tk
import traceback
from tkinter import filedialog, messagebox, ttk

import converter as C

VERSION = "1.1.2"
SETTINGS = os.path.join(os.environ.get("APPDATA", os.path.expanduser("~")), "PdfToEpub", "settings.json")


def load_settings():
    try:
        with open(SETTINGS, "r", encoding="utf-8") as f:
            return json.load(f)
    except Exception:
        return {}


def save_settings(d):
    try:
        os.makedirs(os.path.dirname(SETTINGS), exist_ok=True)
        with open(SETTINGS, "w", encoding="utf-8") as f:
            json.dump(d, f)
    except Exception:
        pass


def child_run(path, out_dir, o, q, cancel_ev):
    """Runs in its own process so the window never freezes."""
    try:
        p = C.convert(
            path, out_dir, o,
            progress=lambda fr, m: q.put(("progress", fr, m)),
            cancel=lambda: cancel_ev.is_set(),
            log=lambda s: q.put(("log", s)),
        )
        q.put(("done", p))
    except C.Cancelled:
        q.put(("cancelled",))
    except C.NoText as e:
        q.put(("notext", str(e)))
    except Exception as e:
        q.put(("fail", "%s: %s" % (type(e).__name__, e), traceback.format_exc()))


class App(tk.Tk):
    def __init__(self):
        super().__init__()
        self.title("PDF to EPUB " + VERSION)
        self.geometry("860x700")
        self.minsize(760, 600)
        s = load_settings()
        self.files = []          # list of dicts: path, status, mode_override
        self.q = queue.Queue()
        self.cancel_flag = False
        self.working = False
        self.retry_pending = False

        self.v_mode = tk.StringVar(value=s.get("mode", "text"))
        self.v_width = tk.IntVar(value=s.get("width", 1400))
        self.v_quality = tk.IntVar(value=s.get("quality", 80))
        self.v_split = tk.IntVar(value=s.get("split", 10))
        self.v_outline = tk.BooleanVar(value=s.get("outline", True))
        self.v_headings = tk.BooleanVar(value=s.get("headings", True))
        self.v_dehyph = tk.BooleanVar(value=s.get("dehyph", True))
        self.v_numbers = tk.BooleanVar(value=s.get("numbers", True))
        self.v_cover = tk.BooleanVar(value=s.get("cover", True))
        self.v_lang = tk.StringVar(value=s.get("lang", "auto"))
        self.v_title = tk.StringVar()
        self.v_author = tk.StringVar()
        self.v_outdir = tk.StringVar(value=s.get("outdir", ""))
        self.v_status = tk.StringVar(value="Add PDF files to start.")

        self.build_ui()
        self.protocol("WM_DELETE_WINDOW", self.on_close)
        self.after(100, self.poll)

    # ---------- layout ----------
    def build_ui(self):
        pad = {"padx": 8, "pady": 4}
        top = ttk.Frame(self)
        top.pack(fill="x", **pad)
        ttk.Button(top, text="Add PDFs", command=self.add_files).pack(side="left")
        ttk.Button(top, text="Remove selected", command=self.remove_selected).pack(side="left", padx=6)
        ttk.Button(top, text="Clear", command=self.clear).pack(side="left")

        mid = ttk.Frame(self)
        mid.pack(fill="both", expand=True, **pad)
        self.tree = ttk.Treeview(mid, columns=("file", "status"), show="headings", height=7, selectmode="extended")
        self.tree.heading("file", text="File")
        self.tree.heading("status", text="Status")
        self.tree.column("file", width=520)
        self.tree.column("status", width=260)
        sb = ttk.Scrollbar(mid, orient="vertical", command=self.tree.yview)
        self.tree.configure(yscrollcommand=sb.set)
        self.tree.pack(side="left", fill="both", expand=True)
        sb.pack(side="left", fill="y")

        nb = ttk.Notebook(self)
        nb.pack(fill="x", **pad)
        t1 = ttk.Frame(nb, padding=8)
        t2 = ttk.Frame(nb, padding=8)
        t3 = ttk.Frame(nb, padding=8)
        t4 = ttk.Frame(nb, padding=8)
        nb.add(t1, text="Mode")
        nb.add(t2, text="Chapters")
        nb.add(t3, text="Book")
        nb.add(t4, text="Extras")

        ttk.Radiobutton(t1, text="Text (reflowable). Best for books.", variable=self.v_mode, value="text").grid(row=0, column=0, sticky="w")
        ttk.Radiobutton(t1, text="Page images. Looks exactly like the PDF. Use for scanned PDFs.", variable=self.v_mode, value="images").grid(row=1, column=0, sticky="w")
        r = ttk.Frame(t1)
        r.grid(row=2, column=0, sticky="w", pady=6)
        ttk.Label(r, text="Page width (px):").pack(side="left")
        ttk.Spinbox(r, from_=800, to=2000, increment=100, textvariable=self.v_width, width=6).pack(side="left", padx=6)
        ttk.Label(r, text="JPEG quality:").pack(side="left")
        ttk.Spinbox(r, from_=50, to=95, increment=5, textvariable=self.v_quality, width=4).pack(side="left", padx=6)

        ttk.Checkbutton(t2, text="Use the PDF bookmarks as chapters", variable=self.v_outline).grid(row=0, column=0, sticky="w")
        r = ttk.Frame(t2)
        r.grid(row=1, column=0, sticky="w", pady=6)
        ttk.Label(r, text="If there are no bookmarks, split every").pack(side="left")
        ttk.Spinbox(r, from_=1, to=100, textvariable=self.v_split, width=4).pack(side="left", padx=6)
        ttk.Label(r, text="pages").pack(side="left")

        ttk.Label(t3, text="Title and author are used only when one file is converted. Empty means the PDF's own.").grid(row=0, column=0, columnspan=2, sticky="w")
        ttk.Label(t3, text="Title").grid(row=1, column=0, sticky="w", pady=2)
        ttk.Entry(t3, textvariable=self.v_title, width=60).grid(row=1, column=1, sticky="w")
        ttk.Label(t3, text="Author").grid(row=2, column=0, sticky="w", pady=2)
        ttk.Entry(t3, textvariable=self.v_author, width=60).grid(row=2, column=1, sticky="w")
        ttk.Label(t3, text="Language").grid(row=3, column=0, sticky="w", pady=2)
        ttk.Combobox(t3, textvariable=self.v_lang, values=("auto", "en", "ar"), width=8, state="readonly").grid(row=3, column=1, sticky="w")

        ttk.Checkbutton(t4, text="Detect headings", variable=self.v_headings).grid(row=0, column=0, sticky="w")
        ttk.Checkbutton(t4, text="Join words split by a hyphen at the end of a line", variable=self.v_dehyph).grid(row=1, column=0, sticky="w")
        ttk.Checkbutton(t4, text="Remove page numbers", variable=self.v_numbers).grid(row=2, column=0, sticky="w")
        ttk.Checkbutton(t4, text="Cover from the first page", variable=self.v_cover).grid(row=3, column=0, sticky="w")

        out = ttk.Frame(self)
        out.pack(fill="x", **pad)
        ttk.Label(out, text="Save in:").pack(side="left")
        ttk.Entry(out, textvariable=self.v_outdir).pack(side="left", fill="x", expand=True, padx=6)
        ttk.Button(out, text="Choose folder", command=self.choose_out).pack(side="left")
        ttk.Button(out, text="Open folder", command=self.open_out).pack(side="left", padx=6)
        ttk.Label(self, text="Leave empty to save each book next to its PDF.", foreground="#666").pack(anchor="w", padx=10)

        act = ttk.Frame(self)
        act.pack(fill="x", **pad)
        self.btn_go = ttk.Button(act, text="Convert", command=self.start)
        self.btn_go.pack(side="left")
        self.btn_cancel = ttk.Button(act, text="Cancel", command=self.cancel, state="disabled")
        self.btn_cancel.pack(side="left", padx=6)
        self.bar = ttk.Progressbar(act, maximum=1000)
        self.bar.pack(side="left", fill="x", expand=True, padx=8)
        ttk.Label(self, textvariable=self.v_status).pack(anchor="w", padx=10)

        lf = ttk.LabelFrame(self, text="Log")
        lf.pack(fill="both", expand=True, **pad)
        self.log = tk.Text(lf, height=8, wrap="word", state="disabled")
        ls = ttk.Scrollbar(lf, orient="vertical", command=self.log.yview)
        self.log.configure(yscrollcommand=ls.set)
        self.log.pack(side="left", fill="both", expand=True)
        ls.pack(side="left", fill="y")
        bt = ttk.Frame(self)
        bt.pack(fill="x", padx=8, pady=(0, 6))
        ttk.Button(bt, text="Copy log", command=self.copy_log).pack(side="left")
        ttk.Button(bt, text="Save log to file", command=self.save_log).pack(side="left", padx=6)

    # ---------- files ----------
    def add_files(self):
        paths = filedialog.askopenfilenames(title="Choose PDF files", filetypes=[("PDF files", "*.pdf")])
        for p in paths:
            if not any(f["path"] == p for f in self.files):
                f = {"path": p, "status": "Waiting", "mode": None, "iid": None}
                f["iid"] = self.tree.insert("", "end", values=(p, "Waiting"))
                self.files.append(f)

    def remove_selected(self):
        if self.working:
            return
        sel = set(self.tree.selection())
        for f in [f for f in self.files if f["iid"] in sel]:
            self.tree.delete(f["iid"])
            self.files.remove(f)

    def clear(self):
        if self.working:
            return
        for f in self.files:
            self.tree.delete(f["iid"])
        self.files = []

    def set_status(self, f, text):
        f["status"] = text
        self.tree.item(f["iid"], values=(f["path"], text))

    def choose_out(self):
        d = filedialog.askdirectory(title="Save books in")
        if d:
            self.v_outdir.set(d)

    def open_out(self):
        d = self.v_outdir.get() or (os.path.dirname(self.files[0]["path"]) if self.files else "")
        if d and os.path.isdir(d):
            try:
                os.startfile(d)
            except AttributeError:
                subprocess.Popen(["xdg-open", d])

    # ---------- log ----------
    def add_log(self, s):
        self.log.configure(state="normal")
        self.log.insert("end", s + "\n")
        self.log.see("end")
        self.log.configure(state="disabled")

    def copy_log(self):
        self.clipboard_clear()
        self.clipboard_append(self.log.get("1.0", "end"))
        self.v_status.set("Log copied.")

    def save_log(self):
        p = filedialog.asksaveasfilename(defaultextension=".txt", initialfile="pdf-to-epub-log.txt", filetypes=[("Text", "*.txt")])
        if p:
            with open(p, "w", encoding="utf-8") as f:
                f.write(self.log.get("1.0", "end"))

    # ---------- converting ----------
    def options(self, f, single):
        mode = f["mode"] or self.v_mode.get()
        return C.Options(
            mode=mode,
            width=int(self.v_width.get()),
            quality=int(self.v_quality.get()),
            split_pages=int(self.v_split.get()),
            use_outline=self.v_outline.get(),
            headings=self.v_headings.get(),
            dehyph=self.v_dehyph.get(),
            drop_numbers=self.v_numbers.get(),
            cover=self.v_cover.get(),
            title=self.v_title.get() if single else "",
            author=self.v_author.get() if single else "",
            lang=self.v_lang.get(),
        )

    def start(self):
        if self.working:
            return
        todo = [f for f in self.files if f["status"] in ("Waiting", "Failed", "Cancelled")]
        if not todo:
            self.v_status.set("Nothing waiting. Add PDF files first.")
            return
        try:
            for f in todo:
                self.set_status(f, "Waiting")
            opts = [self.options(f, len(todo) == 1) for f in todo]
        except Exception:
            messagebox.showerror("PDF to EPUB", "Check the numbers in the options.")
            return
        self.save()
        self.working = True
        self.cancel_flag = False
        self.btn_go.configure(state="disabled")
        self.btn_cancel.configure(state="normal")
        threading.Thread(target=self.worker, args=(todo, opts), daemon=True).start()

    def cancel(self):
        self.cancel_flag = True
        self.v_status.set("Cancelling...")

    def worker(self, todo, opts):
        for f, o in zip(todo, opts):
            if self.cancel_flag:
                self.q.put(("status", f, "Cancelled"))
                continue
            out_dir = self.v_outdir.get().strip() or os.path.dirname(f["path"])
            self.q.put(("status", f, "Converting"))
            self.q.put(("log", "-" * 40))
            cq = mp.Queue()
            ev = mp.Event()
            proc = mp.Process(target=child_run, args=(f["path"], out_dir, o, cq, ev), daemon=True)
            proc.start()
            result = None
            while result is None:
                if self.cancel_flag:
                    ev.set()
                try:
                    m = cq.get(timeout=0.2)
                except queue.Empty:
                    if not proc.is_alive():
                        try:
                            m = cq.get(timeout=0.5)
                        except queue.Empty:
                            m = ("fail", "The converter stopped unexpectedly (maybe out of memory).", "")
                    else:
                        continue
                k = m[0]
                if k == "progress":
                    self.q.put(("progress", f, m[1], m[2]))
                elif k == "log":
                    self.q.put(("log", m[1]))
                else:
                    result = m
            proc.join(timeout=5)
            k = result[0]
            if k == "done":
                self.q.put(("status", f, "Done: " + os.path.basename(result[1])))
            elif k == "cancelled":
                self.q.put(("status", f, "Cancelled"))
            elif k == "notext":
                self.q.put(("log", "FAILED: %s" % result[1]))
                self.q.put(("status", f, "Failed"))
                self.q.put(("notext", f))
            else:
                self.q.put(("log", "FAILED: %s" % result[1]))
                if result[2]:
                    self.q.put(("log", result[2]))
                self.q.put(("status", f, "Failed"))
        self.q.put(("end",))

    def poll(self):
        try:
            while True:
                m = self.q.get_nowait()
                k = m[0]
                if k == "log":
                    self.add_log(m[1])
                elif k == "status":
                    self.set_status(m[1], m[2])
                elif k == "progress":
                    self.bar["value"] = int(m[2] * 1000)
                    self.v_status.set("%s: %s" % (os.path.basename(m[1]["path"]), m[3]))
                elif k == "notext":
                    self.ask_retry(m[1])
                elif k == "end":
                    self.working = False
                    self.btn_go.configure(state="normal")
                    self.btn_cancel.configure(state="disabled")
                    self.bar["value"] = 0
                    done = sum(1 for f in self.files if f["status"].startswith("Done"))
                    self.v_status.set("Finished. %d done." % done)
                    if self.retry_pending:
                        self.retry_pending = False
                        self.start()
        except queue.Empty:
            pass
        self.after(100, self.poll)

    def ask_retry(self, f):
        name = os.path.basename(f["path"])
        if messagebox.askyesno(
            "No readable text",
            "%s has no readable text. It is probably a scan.\n\nConvert it again using Page images instead?" % name,
        ):
            f["mode"] = "images"
            self.set_status(f, "Waiting")
            self.add_log("Retrying %s as Page images." % name)
            self.retry_pending = True

    def save(self):
        save_settings({
            "mode": self.v_mode.get(), "width": self.v_width.get(), "quality": self.v_quality.get(),
            "split": self.v_split.get(), "outline": self.v_outline.get(), "headings": self.v_headings.get(),
            "dehyph": self.v_dehyph.get(), "numbers": self.v_numbers.get(), "cover": self.v_cover.get(),
            "lang": self.v_lang.get(), "outdir": self.v_outdir.get(),
        })

    def on_close(self):
        try:
            self.save()
        except Exception:
            pass
        self.cancel_flag = True
        self.destroy()


def selftest(outdir):
    """Used by the build to check that the packed program can read and write books."""
    import pymupdf
    os.makedirs(outdir, exist_ok=True)
    try:
        d = pymupdf.open()
        pg = d.new_page()
        pg.insert_text((72, 90), "Hello", fontsize=28)
        pg.insert_textbox(pymupdf.Rect(72, 120, 520, 700), "Body text for the test. " * 60, fontsize=11)
        pdf = os.path.join(outdir, "t.pdf")
        d.save(pdf)
        C.convert(pdf, outdir, C.Options())
        C.convert(pdf, outdir, C.Options(mode="images", width=600))
        open(os.path.join(outdir, "selftest.ok"), "w").write("ok")
    except Exception:
        open(os.path.join(outdir, "selftest.fail"), "w").write(traceback.format_exc())


if __name__ == "__main__":
    mp.freeze_support()
    if len(sys.argv) > 2 and sys.argv[1] == "--selftest":
        selftest(sys.argv[2])
    else:
        App().mainloop()
