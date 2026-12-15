"""PDF to EPUB core. No window code in here, so it can be tested without a screen."""
import datetime
import os
import re
import uuid
import zipfile
from collections import namedtuple
from dataclasses import dataclass

import pymupdf


class Cancelled(Exception):
    pass


class NoText(Exception):
    pass


@dataclass
class Options:
    mode: str = "text"          # "text" or "images"
    width: int = 1400           # page image width in pixels
    quality: int = 80           # JPEG quality
    split_pages: int = 10       # pages per part when there are no bookmarks
    use_outline: bool = True
    headings: bool = True
    dehyph: bool = True
    drop_numbers: bool = True
    cover: bool = True
    title: str = ""
    author: str = ""
    lang: str = "auto"          # "auto", "en" or "ar"


Ln = namedtuple("Ln", "page text size new_para page_start y")
Block = namedtuple("Block", "level text")
Chap = namedtuple("Chap", "title start end")  # end is exclusive

PAGE_NUM = re.compile(
    r"^[-–—\s]*\d{1,4}[-–—\s]*$|^\s*(?:page|p\.)\s*\d+(?:\s*(?:of|/)\s*\d+)?\s*$",
    re.I,
)
TERMINAL = ".!?:;…»”\"')؟"

CONTAINER = (
    '<?xml version="1.0" encoding="UTF-8"?>\n'
    '<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">\n'
    '<rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles>\n'
    "</container>\n"
)
CSS = (
    "body{margin:0 4%;line-height:1.55}\n"
    "p{margin:0 0 .8em 0}\n"
    "h1,h2,h3{line-height:1.25;margin:1.4em 0 .6em 0;page-break-after:avoid}\n"
    "h1{font-size:1.6em}h2{font-size:1.35em}h3{font-size:1.15em}\n"
    "img{max-width:100%}\n"
    ".plate{text-align:center;text-indent:0}\n.plate img{max-width:100%;height:auto}\n"
    "p.note{font-size:.85em;margin:.3em 0}\nh2.notes{font-size:1.1em}\n"
    "a.nr{font-size:.75em;vertical-align:super;text-decoration:none}\n"
)


def esc(s):
    s = re.sub("[\x00-\x08\x0b\x0c\x0e-\x1f￾￿]", "", s)
    return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace('"', "&quot;")


def is_rtl(lang):
    return lang in ("ar", "he", "fa")


def detect_lang(lines):
    ar = letters = n = 0
    for l in lines:
        for c in l.text:
            if c.isalpha():
                letters += 1
                o = ord(c)
                if 0x0600 <= o <= 0x06FF or 0x0750 <= o <= 0x077F or 0xFB50 <= o <= 0xFEFF:
                    ar += 1
        n += len(l.text)
        if n > 8000:
            break
    return "ar" if letters and ar * 10 > letters * 3 else "en"


def safe_name(s):
    t = re.sub(r'[\\/:*?"<>|]', "_", s).strip().strip(".")
    return t or "book"


def unique_path(folder, name, ext):
    p = os.path.join(folder, name + ext)
    k = 2
    while os.path.exists(p):
        p = os.path.join(folder, "%s (%d)%s" % (name, k, ext))
        k += 1
    return p


def extract_lines(doc, progress, cancel):
    lines = []
    n = doc.page_count
    bad = 0
    for p in range(n):
        if cancel():
            raise Cancelled()
        try:
            d = doc[p].get_text("dict", sort=True)
            first = True
            for b in d.get("blocks", []):
                if b.get("type") != 0:
                    continue
                new_para = True
                for ln in b.get("lines", []):
                    spans = ln.get("spans", [])
                    txt = "".join(s.get("text", "") for s in spans).strip()
                    if not txt:
                        continue
                    tot = sum(len(s.get("text", "")) for s in spans) or 1
                    size = sum(s.get("size", 10.0) * len(s.get("text", "")) for s in spans) / tot
                    lines.append(Ln(p, txt, size, new_para, first, ln.get("bbox", (0, 0, 0, 0))[1]))
                    new_para = False
                    first = False
        except Exception:
            bad += 1
        progress(0.02 + 0.6 * (p + 1) / n, "Reading page %d of %d" % (p + 1, n))
    return lines, bad


def ends_terminal(s):
    return not s or s[-1] in TERMINAL


def build_blocks(lines, body, o):
    out = []
    cur = ""

    def flush():
        nonlocal cur
        if cur:
            out.append(Block(0, cur))
            cur = ""

    for l in lines:
        txt = l.text
        if o.drop_numbers and l.size <= body * 1.1 and PAGE_NUM.match(txt):
            continue
        lvl = 0
        if o.headings and l.size >= body * 1.25 and len(txt) <= 140:
            lvl = 1 if l.size >= body * 1.7 else (2 if l.size >= body * 1.4 else 3)
        if lvl:
            flush()
            if out and out[-1].level == lvl:
                out[-1] = Block(lvl, out[-1].text + " " + txt)
            else:
                out.append(Block(lvl, txt))
            continue
        start_new = (not cur) or (l.new_para and not (l.page_start and not ends_terminal(cur)))
        if start_new:
            flush()
            cur = txt
        elif o.dehyph and len(cur) > 1 and cur[-1] == "-" and cur[-2].isalpha() and txt[0].islower():
            cur = cur[:-1] + txt
        else:
            cur = cur + " " + txt
    flush()
    return out



# ---------------- scan-book engine ----------------
WORDLIKE = re.compile(r"[^\W\d_]{3,}")
CH_RE = re.compile(r"^(?:CHAPTER|Chapter|CHAPITRE|Chapitre|PART|Part|BOOK|Book|SECTION|Section)\s+(?:[IVXLCDM]+|\d+|[A-Z][a-z]+)\.?$")
SPECIAL_RE = re.compile(
    r"^(?:Preface|PREFACE|Foreword|FOREWORD|Introduction|INTRODUCTION|Conclusion|CONCLUSION|Epilogue|EPILOGUE|"
    r"Prologue|PROLOGUE|Appendix|APPENDIX|Bibliography|BIBLIOGRAPHY|Acknowledg\w+|ACKNOWLEDG\w+)\b.{0,60}$"
)
NOTE_START = re.compile(r"^(\d{1,3})(?:[.)]?\s+)(\S.*)$")
MARK_OPEN = ""
MARK_CLOSE = ""
Page = namedtuple("Page", "idx lines kind")          # kind: text, plate, blank
Note = namedtuple("Note", "page num text matched")  # matched: whether a reference was found in the body


def page_kind(doc, idx, lines):
    toks = " ".join(l.text for l in lines).split()
    ratio = (sum(1 for t in toks if WORDLIKE.search(t)) / len(toks)) if toks else 0.0
    mean_len = (sum(len(l.text) for l in lines) / len(lines)) if lines else 0
    if toks and ratio >= 0.5 and not (len(lines) >= 10 and mean_len < 32):
        return "text"
    return "plate" if has_ink(doc, idx) else "blank"


def has_ink(doc, idx):
    """True when the page shows anything dark, so blank pages are not kept as pictures."""
    try:
        page = doc[idx]
        s = 120.0 / page.rect.width
        pix = page.get_pixmap(matrix=pymupdf.Matrix(s, s), colorspace=pymupdf.csGRAY, alpha=False)
        data = pix.samples
        dark = sum(1 for b in data if b < 200)
        return dark > 0.015 * len(data)
    except Exception:
        return True


def norm_line(t):
    return re.sub(r"\d+", "#", t.lower()).strip()


def split_multi(num, text):
    """One note line can hold several notes, e.g. '44 P. Arque, p. 69. 45 In Baetica ...'."""
    out = []
    cur = [num, text]
    while cur[0] is not None:
        m = re.search(r"(?<=[.;)\]’”]) (%d) (?=[A-Z(‘“'\"])" % (cur[0] + 1), cur[1])
        if not m:
            break
        out.append([cur[0], cur[1][:m.start()]])
        cur = [cur[0] + 1, cur[1][m.end():]]
    out.append(cur)
    return out


def split_page(lines, body):
    """Separates the page text from the footnotes printed at the bottom (a bit smaller, after a gap)."""
    if len(lines) < 4:
        return lines, []
    gaps = sorted(lines[i + 1].y - lines[i].y for i in range(len(lines) - 1) if lines[i + 1].y - lines[i].y > 0)
    med = gaps[len(gaps) // 2] if gaps else 12.0
    start = None
    for i in range(1, len(lines)):
        tail = lines[i:]
        mean = sum(l.size for l in tail) / len(tail)
        if mean > body * 0.96 or len(tail) > 0.85 * len(lines):
            continue
        if lines[i].y - lines[i - 1].y >= 1.4 * med:
            start = i
            break
    if start is None:
        for i in range(1, len(lines)):
            tail = lines[i:]
            if NOTE_START.match(lines[i].text) and sum(l.size for l in tail) / len(tail) <= body * 0.94 and len(tail) <= 0.85 * len(lines):
                start = i
                break
    if start is None:
        return lines, []
    notes = []
    for l in lines[start:]:
        m = NOTE_START.match(l.text)
        if m:
            notes.append([int(m.group(1)), m.group(2)])
        elif notes:
            t = notes[-1][1]
            notes[-1][1] = (t[:-1] + l.text) if (t.endswith("-") and l.text[:1].islower()) else (t + " " + l.text)
        else:
            notes.append([None, l.text])
    final = []
    for num, text in notes:
        final.extend(split_multi(num, text))
    return lines[:start], final


def mark_refs(texts, nums, page):
    """Puts a marker where each footnote number appears in the page text, in order."""
    res = list(texts)
    ids = {}
    li, col = 0, 0
    for n in nums:
        pat = re.compile(r"(?:(?<=[^\W\d_])|(?<=[.,;:!?)\]’”'\"]))(?<!\d)%d(?!\d)" % n)
        i, c = li, col
        while i < len(res):
            m = pat.search(res[i], c)
            if m:
                nid = "n%d_%d" % (page, n)
                mk = MARK_OPEN + nid + "|" + str(n) + MARK_CLOSE
                res[i] = res[i][:m.start()] + mk + res[i][m.end():]
                ids[n] = nid
                li, col = i, m.start() + len(mk)
                break
            i += 1
            c = 0
    return res, ids


def analyze(doc, o, progress, cancel, log):
    n = doc.page_count
    raw, bad = extract_lines(doc, progress, cancel)
    if bad:
        log("Pages that could not be read: %d" % bad)
    by_page = {}
    for l in raw:
        by_page.setdefault(l.page, []).append(l)
    pages = []
    for p in range(n):
        lines = by_page.get(p, [])
        pages.append(Page(p, lines, page_kind(doc, p, lines)))
    if sum(len(l.text) for pg in pages if pg.kind == "text" for l in pg.lines) < 20:
        raise NoText("No readable text found. This PDF may be scanned.")
    sizes = {}
    for pg in pages:
        if pg.kind == "text":
            for l in pg.lines:
                k = round(l.size * 2)
                sizes[k] = sizes.get(k, 0) + len(l.text)
    body = max(sizes, key=sizes.get) / 2.0
    # running headers and page numbers: the same line (digits ignored) at the top or bottom of several pages
    cnt = {}
    for pg in pages:
        if pg.kind != "text":
            continue
        seen = set(norm_line(l.text) for l in pg.lines[:2] + pg.lines[-2:])
        for k in seen:
            cnt[k] = cnt.get(k, 0) + 1
    repeated = set(k for k, v in cnt.items() if v >= 3 and len(k) <= 90)
    out = []
    for pg in pages:
        if pg.kind != "text":
            out.append(pg)
            continue
        keep = []
        last = len(pg.lines) - 1
        for i, l in enumerate(pg.lines):
            edge = i < 2 or i > last - 2
            if edge and (norm_line(l.text) in repeated or (o.drop_numbers and l.size <= body * 1.1 and PAGE_NUM.match(l.text))):
                continue
            keep.append(l)
        out.append(Page(pg.idx, keep, "text"))
    log("Body text size %.1f; pages: %d text, %d picture, %d blank" % (
        body, sum(1 for p in out if p.kind == "text"), sum(1 for p in out if p.kind == "plate"),
        sum(1 for p in out if p.kind == "blank")))
    return out, body


def clean_title(parts):
    parts = [re.sub(r"(?<=[^\W\d_])\d{1,3}$", "", re.sub(r"\s+\d{1,4}$", "", p.strip())) for p in parts]
    return parts[0] if len(parts) == 1 else parts[0] + " \u2014 " + " ".join(parts[1:])


def detect_chapters(pages, body, title):
    marks = []
    for pg in pages:
        if pg.kind != "text":
            continue
        top = pg.lines[:5]
        for i, l in enumerate(top):
            t = l.text.strip()
            if CH_RE.match(t) and len(t) < 40:
                parts = [t]
                for nx in top[i + 1:i + 4]:
                    if nx.size > body * 1.1 and len(nx.text) < 100:
                        parts.append(nx.text.strip())
                    else:
                        break
                marks.append([clean_title(parts), pg.idx])
                break
            if SPECIAL_RE.match(t) and l.size >= body * 1.15 and i < 3:
                marks.append([clean_title([t]), pg.idx])
                break
    # a contents page lists the same titles again: keep only the last time a title appears
    last_seen = {}
    for i, (t, p) in enumerate(marks):
        last_seen[norm_line(t)] = i
    marks = [m for i, m in enumerate(marks) if last_seen[norm_line(m[0])] == i]
    res = []
    used = set()
    for t, p in sorted(marks, key=lambda m: m[1]):
        if p not in used:
            used.add(p)
            res.append((t, p))
    if res and res[0][1] > 0:
        res.insert(0, ("Front matter", 0))
    return res


def build_chapter(pages, c, body, o, plate_href):
    """Blocks for one chapter: paragraphs, headings, pictures, and the notes at the end."""
    blocks = []
    cur = ""
    notes = []

    def flush():
        nonlocal cur
        if cur:
            blocks.append(Block(0, cur))
            cur = ""

    for p in range(c.start, c.end):
        pg = pages[p]
        if pg.kind == "plate":
            flush()
            blocks.append(Block(9, plate_href(p)))
            continue
        if pg.kind != "text":
            continue
        main, pnotes = split_page(pg.lines, body)
        ids = {}
        if pnotes:
            nums = [x[0] for x in pnotes if x[0] is not None]
            texts, ids = mark_refs([l.text for l in main], nums, p)
            main = [l._replace(text=t) for l, t in zip(main, texts)]
        for num, text in pnotes:
            if num is None and notes:
                last = notes[-1]
                notes[-1] = last._replace(text=last.text + " " + text)
            else:
                notes.append(Note(p, num, text, num in ids))
        for l in main:
            txt = l.text
            if len(txt) <= 25 and not WORDLIKE.search(txt):
                continue  # stray marks from the scan
            lvl = 0
            if o.headings and l.size >= body * 1.25 and len(txt) <= 140:
                lvl = 1 if l.size >= body * 1.7 else (2 if l.size >= body * 1.4 else 3)
            if lvl:
                flush()
                if blocks and blocks[-1].level == lvl:
                    blocks[-1] = Block(lvl, blocks[-1].text + " " + txt)
                else:
                    blocks.append(Block(lvl, txt))
                continue
            start_new = (not cur) or (l.new_para and not (l.page_start and not ends_terminal(cur)))
            if start_new:
                flush()
                cur = txt
            elif o.dehyph and len(cur) > 1 and cur[-1] == "-" and cur[-2].isalpha() and txt[0].islower():
                cur = cur[:-1] + txt
            else:
                cur = cur + " " + txt
    flush()
    for nt in notes:
        blocks.append(Block(8, "%s|%s|%d|%s" % (("n%d_%d" % (nt.page, nt.num)) if nt.num is not None else "x%d" % nt.page,
                                                 nt.num if nt.num is not None else "", 1 if nt.matched else 0, nt.text)))
    return blocks


def outline_marks(doc, title, n):
    res = []
    try:
        for lvl, t, page in doc.get_toc(simple=True):
            t = (t or "").strip()
            if lvl == 1 and t and 1 <= page <= n:
                res.append((t, page - 1))
    except Exception:
        return []
    seen = set()
    marks = []
    for t, p in sorted(res, key=lambda x: x[1]):
        if p not in seen:
            seen.add(p)
            marks.append((t, p))
    if marks and marks[0][1] > 0:
        marks.insert(0, (title, 0))
    return marks


def make_chaps(doc, o, title, n, lang):
    marks = outline_marks(doc, title, n) if o.use_outline else []
    if len(marks) < 2:
        word = "الجزء" if lang == "ar" else "Part"
        sz = max(1, o.split_pages)
        marks = [("%s %d" % (word, i + 1), s) for i, s in enumerate(range(0, n, sz))]
    return [Chap(m[0], m[1], marks[i + 1][1] if i + 1 < len(marks) else n) for i, m in enumerate(marks)]


def render_jpeg(doc, i, width, quality):
    page = doc[i]
    scale = width / page.rect.width
    h = max(1, round(page.rect.height * scale))
    if h > 4000:
        scale *= 4000.0 / h
    pix = page.get_pixmap(matrix=pymupdf.Matrix(scale, scale), alpha=False)
    return pix.tobytes("jpeg", jpg_quality=quality), pix.width, pix.height


def head(lang, title, extra=""):
    return (
        '<?xml version="1.0" encoding="utf-8"?>\n<!DOCTYPE html>\n'
        '<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops" '
        'lang="%s" xml:lang="%s"%s>\n<head>\n<meta charset="utf-8"/>\n<title>%s</title>\n%s'
        '<link rel="stylesheet" type="text/css" href="style.css"/>\n</head>\n'
        % (lang, lang, ' dir="rtl"' if is_rtl(lang) else "", esc(title), extra)
    )


def _marked(text):
    t = esc(text)

    def rep(m):
        nid, num = m.group(1).split("|")
        return '<a epub:type="noteref" class="nr" id="r%s" href="#fn%s">%s</a>' % (nid, nid, num)

    return re.sub(MARK_OPEN + "(.*?)" + MARK_CLOSE, rep, t)


def chapter_xhtml(title, lang, blocks):
    parts = [head(lang, title), "<body>\n"]
    notes = [b for b in blocks if b.level == 8]
    for b in blocks:
        if b.level == 0:
            parts.append("<p>%s</p>\n" % _marked(b.text))
        elif b.level == 9:
            parts.append('<p class="plate"><img src="%s" alt="Page"/></p>\n' % b.text)
        elif b.level in (1, 2, 3):
            parts.append("<h%d>%s</h%d>\n" % (b.level, esc(b.text), b.level))
    if notes:
        parts.append('<h2 class="notes">Notes</h2>\n')
        for b in notes:
            nid, num, matched, text = b.text.split("|", 3)
            back = ('<a href="#r%s">%s</a> ' % (nid, num)) if num else ""
            if num and matched != "1":
                back = "%s " % num
            parts.append('<aside epub:type="footnote" id="fn%s"><p class="note">%s%s</p></aside>\n' % (nid, back, esc(text)))
    parts.append("</body>\n</html>\n")
    return "".join(parts)


def page_xhtml(n, img_href, w, h, lang):
    return (
        head(lang, "Page %d" % n, '<meta name="viewport" content="width=%d, height=%d"/>\n' % (w, h))
        + '<body style="margin:0;padding:0">\n<img src="%s" alt="Page %d" style="width:100%%;height:100%%"/>\n</body>\n</html>\n'
        % (img_href, n)
    )


class Epub:
    def __init__(self, path):
        self.zf = zipfile.ZipFile(path, "w")
        info = zipfile.ZipInfo("mimetype")
        info.compress_type = zipfile.ZIP_STORED
        self.zf.writestr(info, b"application/epub+zip")
        self.items = []   # (id, href, type, props)
        self.spine = []
        self.toc = []     # (title, href)

    def add(self, name, data):
        if isinstance(data, str):
            data = data.encode("utf-8", "replace")
        self.zf.writestr(name, data, compress_type=zipfile.ZIP_DEFLATED)

    def finish(self, title, author, lang, fixed, cover):
        uid = "urn:uuid:" + str(uuid.uuid4())
        if cover:
            self.add("OEBPS/images/cover.jpg", cover)
            self.items.append(("cover-img", "images/cover.jpg", "image/jpeg", "cover-image"))
        nav = [head(lang, title), '<body>\n<nav epub:type="toc" id="toc">\n<h1>Contents</h1>\n<ol>\n']
        for t, h in self.toc:
            nav.append('<li><a href="%s">%s</a></li>\n' % (h, esc(t)))
        nav.append("</ol>\n</nav>\n</body>\n</html>\n")
        self.add("OEBPS/nav.xhtml", "".join(nav))
        self.items.append(("nav", "nav.xhtml", "application/xhtml+xml", "nav"))

        ncx = [
            '<?xml version="1.0" encoding="UTF-8"?>\n<ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1">\n<head>\n',
            '<meta name="dtb:uid" content="%s"/>\n<meta name="dtb:depth" content="1"/>\n' % uid,
            '<meta name="dtb:totalPageCount" content="0"/>\n<meta name="dtb:maxPageNumber" content="0"/>\n</head>\n',
            "<docTitle><text>%s</text></docTitle>\n<navMap>\n" % esc(title),
        ]
        for i, (t, h) in enumerate(self.toc, 1):
            ncx.append(
                '<navPoint id="n%d" playOrder="%d"><navLabel><text>%s</text></navLabel><content src="%s"/></navPoint>\n'
                % (i, i, esc(t), h)
            )
        ncx.append("</navMap>\n</ncx>\n")
        self.add("OEBPS/toc.ncx", "".join(ncx))
        self.items.append(("ncx", "toc.ncx", "application/x-dtbncx+xml", ""))

        now = datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
        o = [
            '<?xml version="1.0" encoding="UTF-8"?>\n',
            '<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="bid" xml:lang="%s">\n' % lang,
            '<metadata xmlns:dc="http://purl.org/dc/elements/1.1/">\n',
            '<dc:identifier id="bid">%s</dc:identifier>\n<dc:title>%s</dc:title>\n<dc:language>%s</dc:language>\n'
            % (uid, esc(title), lang),
        ]
        if author:
            o.append("<dc:creator>%s</dc:creator>\n" % esc(author))
        o.append('<meta property="dcterms:modified">%s</meta>\n' % now)
        if cover:
            o.append('<meta name="cover" content="cover-img"/>\n')
        if fixed:
            o.append('<meta property="rendition:layout">pre-paginated</meta>\n')
            o.append('<meta property="rendition:spread">none</meta>\n')
            o.append('<meta property="rendition:orientation">auto</meta>\n')
        o.append("</metadata>\n<manifest>\n")
        for i, h, t, p in self.items:
            o.append('<item id="%s" href="%s" media-type="%s"%s/>\n' % (i, h, t, (' properties="%s"' % p) if p else ""))
        o.append('</manifest>\n<spine toc="ncx"%s>\n' % (' page-progression-direction="rtl"' if is_rtl(lang) else ""))
        for s in self.spine:
            o.append('<itemref idref="%s"/>\n' % s)
        o.append("</spine>\n</package>\n")
        self.add("OEBPS/content.opf", "".join(o))
        self.zf.close()

    def abort(self):
        try:
            self.zf.close()
        except Exception:
            pass


def convert(pdf_path, out_dir, o, progress=lambda f, m: None, cancel=lambda: False, log=lambda s: None):
    """Converts one PDF. Returns the path of the EPUB. Raises NoText, Cancelled or another error."""
    base = re.sub(r"(?i)\.pdf$", "", os.path.basename(pdf_path))
    log("File: %s" % pdf_path)
    log("Mode: %s" % o.mode)
    doc = pymupdf.open(pdf_path)
    tmp = None
    epub = None
    try:
        if doc.needs_pass:
            raise RuntimeError("This PDF is password protected.")
        n = doc.page_count
        if n <= 0:
            raise RuntimeError("The PDF has no pages")
        log("Pages: %d" % n)
        meta = doc.metadata or {}
        title = o.title.strip() or (meta.get("title") or "").strip() or base.replace("_", " ").strip()
        author = o.author.strip() or (meta.get("author") or "").strip()
        os.makedirs(out_dir, exist_ok=True)
        out_path = unique_path(out_dir, safe_name(base), ".epub")
        tmp = out_path + ".part"
        fixed = o.mode == "images"
        epub = Epub(tmp)
        epub.add("META-INF/container.xml", CONTAINER)
        epub.add("OEBPS/style.css", CSS)
        epub.items.append(("css", "style.css", "text/css", ""))
        cover = None

        if not fixed:
            pages, body = analyze(doc, o, progress, cancel, log)
            all_lines = [l for pg in pages if pg.kind == "text" for l in pg.lines]
            lang = o.lang if o.lang in ("en", "ar") else detect_lang(all_lines)
            marks = outline_marks(doc, title, n) if o.use_outline else []
            how = "bookmarks"
            if len(marks) < 2:
                marks = detect_chapters(pages, body, title)
                how = "chapter headings"
            if len(marks) < 2:
                chaps = make_chaps(doc, o, title, n, lang)
                how = "page split"
            else:
                chaps = [Chap(m[0], m[1], marks[i + 1][1] if i + 1 < len(marks) else n) for i, m in enumerate(marks)]
            log("Chapters by %s: %d" % (how, len(chaps)))
            plates = {}

            def plate_href(p):
                href = "images/plate_%04d.jpg" % (p + 1)
                plates[p] = href
                return href

            if o.cover:
                try:
                    cover = render_jpeg(doc, 0, 700, 85)[0]
                except Exception as e:
                    log("Cover skipped: %s" % e)
            built = 0
            note_total = note_linked = 0
            for i, c in enumerate(chaps, 1):
                if cancel():
                    raise Cancelled()
                bl = build_chapter(pages, c, body, o, plate_href)
                if not bl:
                    continue
                built += 1
                for b in bl:
                    if b.level == 8:
                        note_total += 1
                        if b.text.split("|", 3)[2] == "1":
                            note_linked += 1
                    if b.level == 9:
                        p = int(b.text.split("_")[-1].split(".")[0]) - 1
                        if ("OEBPS/" + b.text) not in epub.zf.namelist():
                            data, _, _ = render_jpeg(doc, p, 1000, 75)
                            epub.add("OEBPS/" + b.text, data)
                            epub.items.append(("pl%04d" % (p + 1), b.text, "image/jpeg", ""))
                href = "ch_%03d.xhtml" % built
                epub.add("OEBPS/" + href, chapter_xhtml(c.title, lang, bl))
                epub.items.append(("c%03d" % built, href, "application/xhtml+xml", ""))
                epub.spine.append("c%03d" % built)
                epub.toc.append((c.title, href))
                progress(0.62 + 0.33 * i / len(chaps), "Writing chapter %d of %d" % (i, len(chaps)))
            if not built:
                raise NoText("No readable text found. This PDF may be scanned.")
            log("Written: %d chapters, %d picture pages, %d notes (%d with links), language %s" % (
                built, len(plates), note_total, note_linked, lang))
        else:
            lang = "ar" if o.lang == "ar" else "en"
            chaps = make_chaps(doc, o, title, n, lang)
            for p in range(n):
                if cancel():
                    raise Cancelled()
                data, w, h = render_jpeg(doc, p, o.width, o.quality)
                img_href = "images/p_%04d.jpg" % (p + 1)
                epub.add("OEBPS/" + img_href, data)
                epub.items.append(("i%04d" % (p + 1), img_href, "image/jpeg", ""))
                href = "page_%04d.xhtml" % (p + 1)
                epub.add("OEBPS/" + href, page_xhtml(p + 1, img_href, w, h, lang))
                epub.items.append(("p%04d" % (p + 1), href, "application/xhtml+xml", ""))
                epub.spine.append("p%04d" % (p + 1))
                progress(0.02 + 0.93 * (p + 1) / n, "Page %d of %d" % (p + 1, n))
            for c in chaps:
                epub.toc.append((c.title, "page_%04d.xhtml" % (c.start + 1)))
            if o.cover:
                try:
                    cover = render_jpeg(doc, 0, 700, 85)[0]
                except Exception as e:
                    log("Cover skipped: %s" % e)
            log("Parts: %d" % len(chaps))

        epub.finish(title, author, lang, fixed, cover)
        os.replace(tmp, out_path)
        tmp = None
        progress(1.0, "Done")
        log("Saved: %s" % out_path)
        return out_path
    finally:
        doc.close()
        if epub is not None and tmp:
            epub.abort()
        if tmp and os.path.exists(tmp):
            try:
                os.remove(tmp)
            except OSError:
                pass
