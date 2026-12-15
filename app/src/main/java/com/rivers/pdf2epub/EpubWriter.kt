package com.rivers.pdf2epub

import java.io.BufferedOutputStream
import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

object EpubText {
    const val CONTAINER = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
        "<container version=\"1.0\" xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\">\n" +
        "<rootfiles><rootfile full-path=\"OEBPS/content.opf\" media-type=\"application/oebps-package+xml\"/></rootfiles>\n" +
        "</container>\n"

    const val CSS = "body{margin:0 4%;line-height:1.55}\n" +
        "p{margin:0 0 .8em 0}\n" +
        "h1,h2,h3{line-height:1.25;margin:1.4em 0 .6em 0;page-break-after:avoid}\n" +
        "h1{font-size:1.6em}h2{font-size:1.35em}h3{font-size:1.15em}\n" +
        "img{max-width:100%}\n" +
        ".plate{text-align:center;text-indent:0}\n.plate img{max-width:100%;height:auto}\n" +
        "p.note{font-size:.85em;margin:.3em 0}\nh2.notes{font-size:1.1em}\n" +
        "a.nr{font-size:.75em;vertical-align:super;text-decoration:none}\n"
}

/** Writes an EPUB zip. The first entry must be "mimetype", stored without compression. */
class EpubWriter(out: OutputStream) {
    private val zip = ZipOutputStream(BufferedOutputStream(out))

    init {
        val data = "application/epub+zip".toByteArray(Charsets.US_ASCII)
        val e = ZipEntry("mimetype")
        e.method = ZipEntry.STORED
        e.size = data.size.toLong()
        e.compressedSize = e.size
        val crc = CRC32()
        crc.update(data)
        e.crc = crc.value
        zip.putNextEntry(e)
        zip.write(data)
        zip.closeEntry()
    }

    fun add(name: String, data: ByteArray) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(data)
        zip.closeEntry()
    }

    fun add(name: String, text: String) = add(name, text.toByteArray(Charsets.UTF_8))

    fun close() {
        zip.close()
    }
}
