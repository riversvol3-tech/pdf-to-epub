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


Ln = namedtuple("Ln", "page text size new_para page_start")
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
                    lines.append(Ln(p, txt, size, new_para, first))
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


def chapter_xhtml(title, lang, blocks):
    parts = [head(lang, title), "<body>\n"]
    for b in blocks:
        if b.level == 0:
            parts.append("<p>%s</p>\n" % esc(b.text))
        else:
            parts.append("<h%d>%s</h%d>\n" % (b.level, esc(b.text), b.level))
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
        title = o.title.strip() or (meta.get("title") or "").strip() or base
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
            lines, bad = extract_lines(doc, progress, cancel)
            if bad:
                log("Pages that could not be read: %d" % bad)
            if sum(len(l.text) for l in lines) < 20:
                raise NoText("No readable text found. This PDF may be scanned.")
            lang = o.lang if o.lang in ("en", "ar") else detect_lang(lines)
            sizes = {}
            for l in lines:
                k = round(l.size * 2)
                sizes[k] = sizes.get(k, 0) + len(l.text)
            body = max(sizes, key=sizes.get) / 2.0
            log("Body text size: %.1f" % body)
            chaps = make_chaps(doc, o, title, n, lang)
            by_page = {}
            for l in lines:
                by_page.setdefault(l.page, []).append(l)
            built = []
            for c in chaps:
                ls = [l for p in range(c.start, c.end) for l in by_page.get(p, [])]
                bl = build_blocks(ls, body, o)
                if bl:
                    built.append((c, bl))
            if not built:
                raise NoText("No readable text found. This PDF may be scanned.")
            if o.cover:
                try:
                    cover = render_jpeg(doc, 0, 700, 85)[0]
                except Exception as e:
                    log("Cover skipped: %s" % e)
            for i, (c, bl) in enumerate(built, 1):
                if cancel():
                    raise Cancelled()
                href = "ch_%03d.xhtml" % i
                epub.add("OEBPS/" + href, chapter_xhtml(c.title, lang, bl))
                epub.items.append(("c%03d" % i, href, "application/xhtml+xml", ""))
                epub.spine.append("c%03d" % i)
                epub.toc.append((c.title, href))
                progress(0.62 + 0.33 * i / len(built), "Writing chapter %d of %d" % (i, len(built)))
            log("Chapters: %d, language: %s" % (len(built), lang))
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
