package com.rivers.pdf2epub

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.Writer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import kotlin.math.roundToInt

class Cancelled : Exception()
class NoText : Exception()

fun openEpub(ctx: Context, uri: Uri) {
    val i = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/epub+zip")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        ctx.startActivity(i)
    } catch (e: Exception) {
        android.widget.Toast.makeText(ctx, "No EPUB reader app found", android.widget.Toast.LENGTH_LONG).show()
    }
}

fun shareEpub(ctx: Context, uri: Uri) {
    val i = Intent(Intent.ACTION_SEND).setType("application/epub+zip")
        .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    ctx.startActivity(Intent.createChooser(i, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

object Converter {
    private var inited = false

    class Result(val uri: Uri, val name: String, val pages: Int, val chapters: Int)
    private class Ln(val page: Int, val text: String, val size: Float, val newPara: Boolean, val pageStart: Boolean)
    private class Block(val level: Int, val text: String)
    private class Chap(val title: String, val from: Int, val to: Int)
    private class Img(val bytes: ByteArray, val w: Int, val h: Int)

    /** Reads the text of one page at a time, line by line, with the average font size of each line. */
    private class Collector : PDFTextStripper() {
        val lines = ArrayList<Ln>()
        private var page = 0
        private var firstOnPage = true
        private var nextPara = true
        private val cur = StringBuilder()
        private var sizeSum = 0f
        private var sizeN = 0

        init {
            sortByPosition = true
        }

        fun begin(p: Int) {
            page = p
            firstOnPage = true
            nextPara = true
            cur.setLength(0)
            sizeSum = 0f
            sizeN = 0
        }

        private fun flush() {
            val t = cur.toString().trim()
            if (t.isNotEmpty()) {
                val size = if (sizeN > 0) sizeSum / sizeN else 10f
                lines.add(Ln(page, t, size, nextPara, firstOnPage))
                nextPara = false
                firstOnPage = false
            }
            cur.setLength(0)
            sizeSum = 0f
            sizeN = 0
        }

        override fun writeString(text: String, textPositions: List<TextPosition>) {
            if (text.isBlank()) return
            if (cur.isNotEmpty()) cur.append(' ')
            cur.append(text.trim())
            for (tp in textPositions) {
                sizeSum += tp.fontSizeInPt
                sizeN++
            }
        }

        override fun writeLineSeparator() {
            super.writeLineSeparator()
            flush()
        }

        override fun writeParagraphEnd() {
            super.writeParagraphEnd()
            flush()
            nextPara = true
        }

        override fun writePageEnd() {
            super.writePageEnd()
            flush()
        }
    }

    private val nullWriter = object : Writer() {
        override fun write(cbuf: CharArray, off: Int, len: Int) {}
        override fun flush() {}
        override fun close() {}
    }

    private val PAGE_NUM = Regex("^[-–—\\s]*\\d{1,4}[-–—\\s]*$|^\\s*(?:page|p\\.)\\s*\\d+(?:\\s*(?:of|/)\\s*\\d+)?\\s*$", RegexOption.IGNORE_CASE)

    fun convert(ctx: Context, j: ConvJob, o: Opts): Result {
        if (!inited) {
            PDFBoxResourceLoader.init(ctx.applicationContext)
            inited = true
        }
        val stamp = System.nanoTime()
        val inF = File(ctx.cacheDir, "in_$stamp.pdf")
        val outF = File(ctx.cacheDir, "out_$stamp.epub")
        var doc: PDDocument? = null
        var pfd: ParcelFileDescriptor? = null
        var renderer: PdfRenderer? = null
        try {
            j.stage = "Reading"
            j.progress = 0.02f
            val input = ctx.contentResolver.openInputStream(j.uri) ?: throw IOException("Cannot open the file")
            input.use { i -> inF.outputStream().use { out -> i.copyTo(out) } }
            if (j.cancelled) throw Cancelled()
            val base = j.name.replace(Regex("(?i)\\.pdf$"), "")

            try {
                doc = PDDocument.load(inF, MemoryUsageSetting.setupTempFileOnly())
            } catch (e: Exception) {
                if (o.mode == "text" || e is InvalidPasswordException) throw e
            }
            try {
                val fd: ParcelFileDescriptor = ParcelFileDescriptor.open(inF, ParcelFileDescriptor.MODE_READ_ONLY)
                pfd = fd
                renderer = PdfRenderer(fd)
            } catch (e: Exception) {
                if (o.mode == "images") throw e
            }

            val n = doc?.numberOfPages ?: renderer?.pageCount ?: 0
            if (n <= 0) throw IOException("The PDF has no pages")
            j.pageTotal = n
            val info = try { doc?.documentInformation } catch (e: Exception) { null }
            val title = o.title.trim().ifEmpty { info?.title?.trim() ?: "" }.ifEmpty { base }
            val author = o.author.trim().ifEmpty { info?.author?.trim() ?: "" }

            val items = ArrayList<Item>()
            val spine = ArrayList<String>()
            val toc = ArrayList<Pair<String, String>>()
            val lang: String
            val fixed = o.mode == "images"
            var chapterCount = 0
            var cover: Img? = null

            if (!fixed) {
                val d = doc ?: throw IOException("Cannot read the PDF")
                val col = Collector()
                var bad = 0
                for (p in 0 until n) {
                    if (j.cancelled) throw Cancelled()
                    try {
                        col.begin(p)
                        col.startPage = p + 1
                        col.endPage = p + 1
                        col.writeText(d, nullWriter)
                    } catch (e: Exception) {
                        bad++
                    }
                    j.pageNow = p + 1
                    j.progress = 0.02f + 0.6f * (p + 1) / n
                }
                val all = col.lines
                if (all.sumOf { it.text.length } < 20) throw NoText()
                lang = if (o.lang == "en" || o.lang == "ar") o.lang else detectLang(all)

                val w = HashMap<Int, Int>()
                for (l in all) {
                    val k = (l.size * 2).roundToInt()
                    w[k] = (w[k] ?: 0) + l.text.length
                }
                val body = (w.maxByOrNull { it.value }?.key ?: 20) / 2f

                val chaps = makeChaps(d, o, title, n, lang)
                val byPage = all.groupBy { it.page }
                val built = ArrayList<Pair<Chap, List<Block>>>()
                for (c in chaps) {
                    val ls = (c.from until c.to).flatMap { byPage[it] ?: emptyList() }
                    val bl = buildBlocks(ls, body, o)
                    if (bl.isNotEmpty()) built.add(c to bl)
                }
                if (built.isEmpty()) throw NoText()

                j.stage = "Writing book"
                if (o.cover && renderer != null) cover = try { renderJpeg(renderer, 0, 700, 85) } catch (e: Throwable) { null }
                val ew = EpubWriter(FileOutputStream(outF))
                try {
                    ew.add("META-INF/container.xml", EpubText.CONTAINER)
                    ew.add("OEBPS/style.css", EpubText.CSS)
                    items.add(Item("css", "style.css", "text/css"))
                    built.forEachIndexed { i, pair ->
                        val c = pair.first
                        val id = num("c", i + 1, 3)
                        val href = num("ch_", i + 1, 3) + ".xhtml"
                        ew.add("OEBPS/$href", chapterXhtml(c.title, lang, pair.second))
                        items.add(Item(id, href, "application/xhtml+xml"))
                        spine.add(id)
                        toc.add(c.title to href)
                        j.progress = 0.62f + 0.33f * (i + 1) / built.size
                    }
                    chapterCount = built.size
                    finishBook(ew, items, spine, toc, cover, title, author, lang, false)
                } finally {
                    ew.close()
                }
            } else {
                val r = renderer ?: throw IOException("Cannot read the PDF")
                lang = if (o.lang == "ar") "ar" else "en"
                val chaps = makeChaps(doc, o, title, n, lang)
                j.stage = "Writing book"
                val ew = EpubWriter(FileOutputStream(outF))
                try {
                    ew.add("META-INF/container.xml", EpubText.CONTAINER)
                    ew.add("OEBPS/style.css", EpubText.CSS)
                    items.add(Item("css", "style.css", "text/css"))
                    for (p in 0 until n) {
                        if (j.cancelled) throw Cancelled()
                        val img = renderJpeg(r, p, o.width, o.quality)
                        val imgHref = "images/" + num("p_", p + 1, 4) + ".jpg"
                        ew.add("OEBPS/$imgHref", img.bytes)
                        items.add(Item(num("i", p + 1, 4), imgHref, "image/jpeg"))
                        val pageHref = num("page_", p + 1, 4) + ".xhtml"
                        ew.add("OEBPS/$pageHref", pageXhtml(p + 1, imgHref, img.w, img.h, lang))
                        val pid = num("p", p + 1, 4)
                        items.add(Item(pid, pageHref, "application/xhtml+xml"))
                        spine.add(pid)
                        j.pageNow = p + 1
                        j.progress = 0.02f + 0.93f * (p + 1) / n
                    }
                    for (c in chaps) toc.add(c.title to (num("page_", c.from + 1, 4) + ".xhtml"))
                    chapterCount = chaps.size
                    if (o.cover) cover = try { renderJpeg(r, 0, 700, 85) } catch (e: Throwable) { null }
                    finishBook(ew, items, spine, toc, cover, title, author, lang, true)
                } finally {
                    ew.close()
                }
            }

            j.stage = "Saving"
            j.progress = 0.97f
            val saved = saveOut(ctx, outF, safeName(base) + ".epub")
            return Result(saved.first, saved.second, n, chapterCount)
        } finally {
            try { renderer?.close() } catch (e: Exception) {}
            try { pfd?.close() } catch (e: Exception) {}
            try { doc?.close() } catch (e: Exception) {}
            inF.delete()
            outF.delete()
        }
    }

    private fun num(prefix: String, i: Int, width: Int) = prefix + i.toString().padStart(width, '0')

    private fun safeName(s: String): String {
        val t = s.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().trim('.')
        return t.ifEmpty { "book" }
    }

    private fun isRtl(lang: String) = lang == "ar" || lang == "he" || lang == "fa"

    private fun detectLang(lines: List<Ln>): String {
        var ar = 0
        var letters = 0
        var n = 0
        for (l in lines) {
            for (c in l.text) {
                if (c.isLetter()) {
                    letters++
                    if (c.code in 0x0600..0x06FF || c.code in 0x0750..0x077F || c.code in 0xFB50..0xFEFF) ar++
                }
            }
            n += l.text.length
            if (n > 8000) break
        }
        return if (letters > 0 && ar * 10 > letters * 3) "ar" else "en"
    }

    private fun outlineMarks(doc: PDDocument, title: String, n: Int): List<Pair<String, Int>> {
        val res = ArrayList<Pair<String, Int>>()
        try {
            val outline = doc.documentCatalog.documentOutline ?: return emptyList()
            var item = outline.firstChild
            var guard = 0
            while (item != null && guard < 3000) {
                guard++
                val t = item.title?.trim() ?: ""
                val page = try {
                    val pg = item.findDestinationPage(doc)
                    if (pg == null) -1 else doc.pages.indexOf(pg)
                } catch (e: Exception) {
                    -1
                }
                if (page in 0 until n && t.isNotEmpty()) res.add(t to page)
                item = item.nextSibling
            }
        } catch (e: Exception) {
            return emptyList()
        }
        val m = res.sortedBy { it.second }.distinctBy { it.second }.toMutableList()
        if (m.isNotEmpty() && m[0].second > 0) m.add(0, title to 0)
        return m
    }

    private fun makeChaps(doc: PDDocument?, o: Opts, title: String, n: Int, lang: String): List<Chap> {
        var marks: List<Pair<String, Int>> = if (o.useOutline && doc != null) outlineMarks(doc, title, n) else emptyList()
        if (marks.size < 2) {
            val word = if (lang == "ar") "الجزء" else "Part"
            val sz = o.splitPages.coerceAtLeast(1)
            marks = (0 until n step sz).mapIndexed { i, s -> "$word ${i + 1}" to s }
        }
        return marks.mapIndexed { i, m -> Chap(m.first, m.second, if (i + 1 < marks.size) marks[i + 1].second else n) }
    }

    private fun endsTerminal(sb: StringBuilder): Boolean {
        if (sb.isEmpty()) return true
        return sb[sb.length - 1] in ".!?:;…»”\"')؟"
    }

    private fun buildBlocks(lines: List<Ln>, body: Float, o: Opts): List<Block> {
        val out = ArrayList<Block>()
        val cur = StringBuilder()
        fun flush() {
            if (cur.isNotEmpty()) {
                out.add(Block(0, cur.toString()))
                cur.setLength(0)
            }
        }
        for (l in lines) {
            val txt = l.text
            if (o.dropNumbers && l.size <= body * 1.1f && PAGE_NUM.matches(txt)) continue
            val lvl = if (o.headings && l.size >= body * 1.25f && txt.length <= 140) {
                if (l.size >= body * 1.7f) 1 else if (l.size >= body * 1.4f) 2 else 3
            } else 0
            if (lvl > 0) {
                flush()
                val last = out.lastOrNull()
                if (last != null && last.level == lvl) out[out.lastIndex] = Block(lvl, last.text + " " + txt)
                else out.add(Block(lvl, txt))
                continue
            }
            val startNew = cur.isEmpty() || (l.newPara && !(l.pageStart && !endsTerminal(cur)))
            if (startNew) {
                flush()
                cur.append(txt)
            } else if (o.dehyph && cur.length > 1 && cur[cur.length - 1] == '-' && cur[cur.length - 2].isLetter() &&
                txt[0].isLowerCase()
            ) {
                cur.setLength(cur.length - 1)
                cur.append(txt)
            } else {
                cur.append(' ').append(txt)
            }
        }
        flush()
        return out
    }

    private fun renderJpeg(r: PdfRenderer, i: Int, width: Int, q: Int): Img {
        val page = r.openPage(i)
        try {
            val scale = width.toFloat() / page.width
            var w = width
            var h = (page.height * scale).roundToInt().coerceAtLeast(1)
            if (h > 4000) {
                val k = 4000f / h
                h = 4000
                w = (w * k).roundToInt().coerceAtLeast(1)
            }
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            try {
                bmp.eraseColor(android.graphics.Color.WHITE)
                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                val bo = ByteArrayOutputStream()
                bmp.compress(Bitmap.CompressFormat.JPEG, q, bo)
                return Img(bo.toByteArray(), w, h)
            } finally {
                bmp.recycle()
            }
        } finally {
            page.close()
        }
    }

    // ---------- EPUB pieces ----------

    private class Item(val id: String, val href: String, val type: String, val props: String = "")

    private fun esc(s: String): String {
        val sb = StringBuilder(s.length + 16)
        for (ch in s) {
            when {
                ch == '&' -> sb.append("&amp;")
                ch == '<' -> sb.append("&lt;")
                ch == '>' -> sb.append("&gt;")
                ch == '"' -> sb.append("&quot;")
                ch.code < 0x20 && ch != '\t' && ch != '\n' && ch != '\r' -> {}
                ch.code == 0xFFFE || ch.code == 0xFFFF -> {}
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun head(lang: String, title: String, extra: String = ""): String =
        "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<!DOCTYPE html>\n" +
            "<html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\" lang=\"$lang\" xml:lang=\"$lang\"" +
            (if (isRtl(lang)) " dir=\"rtl\"" else "") + ">\n<head>\n<meta charset=\"utf-8\"/>\n<title>" + esc(title) + "</title>\n" +
            extra + "<link rel=\"stylesheet\" type=\"text/css\" href=\"style.css\"/>\n</head>\n"

    private fun chapterXhtml(title: String, lang: String, blocks: List<Block>): String {
        val sb = StringBuilder(head(lang, title))
        sb.append("<body>\n")
        for (b in blocks) {
            if (b.level == 0) sb.append("<p>").append(esc(b.text)).append("</p>\n")
            else sb.append("<h").append(b.level).append('>').append(esc(b.text)).append("</h").append(b.level).append(">\n")
        }
        sb.append("</body>\n</html>\n")
        return sb.toString()
    }

    private fun pageXhtml(n: Int, imgHref: String, w: Int, h: Int, lang: String): String =
        head(lang, "Page $n", "<meta name=\"viewport\" content=\"width=$w, height=$h\"/>\n") +
            "<body style=\"margin:0;padding:0\">\n<img src=\"$imgHref\" alt=\"Page $n\" style=\"width:100%;height:100%\"/>\n</body>\n</html>\n"

    private fun finishBook(
        ew: EpubWriter, items: ArrayList<Item>, spine: List<String>, toc: List<Pair<String, String>>,
        cover: Img?, title: String, author: String, lang: String, fixed: Boolean,
    ) {
        val uid = "urn:uuid:" + UUID.randomUUID()
        if (cover != null) {
            ew.add("OEBPS/images/cover.jpg", cover.bytes)
            items.add(Item("cover-img", "images/cover.jpg", "image/jpeg", "cover-image"))
        }
        // contents page (EPUB 3) and the older NCX contents
        val nav = StringBuilder(head(lang, title))
        nav.append("<body>\n<nav epub:type=\"toc\" id=\"toc\">\n<h1>Contents</h1>\n<ol>\n")
        for (t in toc) nav.append("<li><a href=\"").append(t.second).append("\">").append(esc(t.first)).append("</a></li>\n")
        nav.append("</ol>\n</nav>\n</body>\n</html>\n")
        ew.add("OEBPS/nav.xhtml", nav.toString())
        items.add(Item("nav", "nav.xhtml", "application/xhtml+xml", "nav"))

        val ncx = StringBuilder()
        ncx.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<ncx xmlns=\"http://www.daisy.org/z3986/2005/ncx/\" version=\"2005-1\">\n<head>\n")
        ncx.append("<meta name=\"dtb:uid\" content=\"$uid\"/>\n<meta name=\"dtb:depth\" content=\"1\"/>\n")
        ncx.append("<meta name=\"dtb:totalPageCount\" content=\"0\"/>\n<meta name=\"dtb:maxPageNumber\" content=\"0\"/>\n</head>\n")
        ncx.append("<docTitle><text>").append(esc(title)).append("</text></docTitle>\n<navMap>\n")
        toc.forEachIndexed { i, t ->
            ncx.append("<navPoint id=\"n").append(i + 1).append("\" playOrder=\"").append(i + 1).append("\"><navLabel><text>")
                .append(esc(t.first)).append("</text></navLabel><content src=\"").append(t.second).append("\"/></navPoint>\n")
        }
        ncx.append("</navMap>\n</ncx>\n")
        ew.add("OEBPS/toc.ncx", ncx.toString())
        items.add(Item("ncx", "toc.ncx", "application/x-dtbncx+xml"))

        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
        fmt.timeZone = TimeZone.getTimeZone("UTC")
        val opf = StringBuilder()
        opf.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        opf.append("<package xmlns=\"http://www.idpf.org/2007/opf\" version=\"3.0\" unique-identifier=\"bid\" xml:lang=\"$lang\">\n")
        opf.append("<metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\">\n")
        opf.append("<dc:identifier id=\"bid\">$uid</dc:identifier>\n")
        opf.append("<dc:title>").append(esc(title)).append("</dc:title>\n")
        opf.append("<dc:language>$lang</dc:language>\n")
        if (author.isNotEmpty()) opf.append("<dc:creator>").append(esc(author)).append("</dc:creator>\n")
        opf.append("<meta property=\"dcterms:modified\">").append(fmt.format(Date())).append("</meta>\n")
        if (cover != null) opf.append("<meta name=\"cover\" content=\"cover-img\"/>\n")
        if (fixed) {
            opf.append("<meta property=\"rendition:layout\">pre-paginated</meta>\n")
            opf.append("<meta property=\"rendition:spread\">none</meta>\n")
            opf.append("<meta property=\"rendition:orientation\">auto</meta>\n")
        }
        opf.append("</metadata>\n<manifest>\n")
        for (it in items) {
            opf.append("<item id=\"").append(it.id).append("\" href=\"").append(it.href).append("\" media-type=\"").append(it.type).append('"')
            if (it.props.isNotEmpty()) opf.append(" properties=\"").append(it.props).append('"')
            opf.append("/>\n")
        }
        opf.append("</manifest>\n<spine toc=\"ncx\"")
        if (isRtl(lang)) opf.append(" page-progression-direction=\"rtl\"")
        opf.append(">\n")
        for (s in spine) opf.append("<itemref idref=\"").append(s).append("\"/>\n")
        opf.append("</spine>\n</package>\n")
        ew.add("OEBPS/content.opf", opf.toString())
    }

    /** Saves into Downloads/PDF to EPUB. A name that already exists gets a number added, never overwritten. */
    private fun saveOut(ctx: Context, file: File, displayName: String): Pair<Uri, String> {
        if (Build.VERSION.SDK_INT >= 29) {
            val res = ctx.contentResolver
            val cv = ContentValues()
            cv.put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            cv.put(MediaStore.MediaColumns.MIME_TYPE, "application/epub+zip")
            cv.put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/PDF to EPUB")
            cv.put(MediaStore.MediaColumns.IS_PENDING, 1)
            val uri = res.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv) ?: throw IOException("Cannot create the file in Downloads")
            val os = res.openOutputStream(uri) ?: throw IOException("Cannot write to Downloads")
            os.use { o -> file.inputStream().use { it.copyTo(o) } }
            val done = ContentValues()
            done.put(MediaStore.MediaColumns.IS_PENDING, 0)
            res.update(uri, done, null, null)
            var finalName = displayName
            res.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) finalName = it.getString(0) ?: displayName
            }
            return uri to finalName
        }
        val dir = File(ctx.getExternalFilesDir(null), "PDF to EPUB")
        dir.mkdirs()
        var f = File(dir, displayName)
        var k = 2
        val stem = displayName.removeSuffix(".epub")
        while (f.exists()) {
            f = File(dir, "$stem ($k).epub")
            k++
        }
        file.copyTo(f)
        return FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f) to f.name
    }
}
