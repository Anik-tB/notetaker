package com.anik.notetaker.data

import java.io.File
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets

data class PdfBookmark(
    val title: String,
    val pageIndex: Int,
    val level: Int = 0,
)

object PdfOutlineParser {

    fun parse(file: File, pageTexts: List<String> = emptyList()): List<PdfBookmark> {
        val native = runCatching { parseNativeOutline(file) }.getOrNull()
        if (!native.isNullOrEmpty()) return native

        // Fallback: smart heading / chapter detection from page text
        return generateOutlineFromText(pageTexts)
    }

    private fun parseNativeOutline(file: File): List<PdfBookmark> {
        RandomAccessFile(file, "r").use { raf ->
            val len = raf.length()
            if (len < 64) return emptyList()

            // 1. Scan for page object IDs in order: "(\d+) 0 obj ... /Type /Page\b"
            // Read in chunks to find object offsets and page objects
            val pageObjNums = ArrayList<Int>()
            val objOffsets = HashMap<Int, Long>()

            val chunkSize = 65536
            val buf = ByteArray(chunkSize + 1024)
            var filePos = 0L

            while (filePos < len) {
                raf.seek(filePos)
                val bytesRead = raf.read(buf, 0, chunkSize + 1024)
                if (bytesRead <= 0) break
                val str = String(buf, 0, bytesRead, StandardCharsets.ISO_8859_1)

                val objRegex = Regex("""(\d+)\s+0\s+obj""")
                for (m in objRegex.findAll(str)) {
                    val id = m.groupValues[1].toIntOrNull() ?: continue
                    if (id !in objOffsets) {
                        objOffsets[id] = filePos + m.range.first
                    }
                }

                val pageRegex = Regex("""(\d+)\s+0\s+obj[\s\S]*?/Type\s*/Page\b""")
                for (m in pageRegex.findAll(str)) {
                    val id = m.groupValues[1].toIntOrNull() ?: continue
                    if (id !in pageObjNums) pageObjNums.add(id)
                }

                filePos += chunkSize
            }

            // 2. Find Catalog / Root and Outlines
            // Search trailer / catalog from end of file
            val tailSize = minOf(len, 65536L).toInt()
            val tailBuf = ByteArray(tailSize)
            raf.seek(len - tailSize)
            raf.readFully(tailBuf)
            val tailStr = String(tailBuf, StandardCharsets.ISO_8859_1)

            var rootObjId = Regex("""/Root\s+(\d+)\s+0\s+R""").find(tailStr)?.groupValues?.get(1)?.toIntOrNull()
            if (rootObjId == null) {
                // Try scanning anywhere for /Type /Catalog
                rootObjId = objOffsets.keys.firstOrNull { objId ->
                    val offset = objOffsets[objId] ?: return@firstOrNull false
                    readObjString(raf, offset).contains("/Catalog")
                }
            }
            if (rootObjId == null) return emptyList()

            val catalogStr = readObjString(raf, objOffsets[rootObjId] ?: return emptyList())
            val outlinesObjId = Regex("""/Outlines\s+(\d+)\s+0\s+R""").find(catalogStr)?.groupValues?.get(1)?.toIntOrNull()
                ?: return emptyList()

            val outlinesStr = readObjString(raf, objOffsets[outlinesObjId] ?: return emptyList())
            val firstItemId = Regex("""/First\s+(\d+)\s+0\s+R""").find(outlinesStr)?.groupValues?.get(1)?.toIntOrNull()
                ?: return emptyList()

            val results = ArrayList<PdfBookmark>()
            val visited = HashSet<Int>()

            fun traverse(itemId: Int, level: Int) {
                if (!visited.add(itemId) || visited.size > 2000) return
                val itemStr = readObjString(raf, objOffsets[itemId] ?: return)

                val title = extractTitle(itemStr)
                val targetPageObj = extractDestPageObj(itemStr, raf, objOffsets)
                val pageIndex = if (targetPageObj != null) pageObjNums.indexOf(targetPageObj) else -1

                if (title.isNotBlank()) {
                    results += PdfBookmark(
                        title = title,
                        pageIndex = if (pageIndex >= 0) pageIndex else 0,
                        level = level
                    )
                }

                // Child outlines
                Regex("""/First\s+(\d+)\s+0\s+R""").find(itemStr)?.groupValues?.get(1)?.toIntOrNull()?.let {
                    traverse(it, level + 1)
                }

                // Sibling outlines
                Regex("""/Next\s+(\d+)\s+0\s+R""").find(itemStr)?.groupValues?.get(1)?.toIntOrNull()?.let {
                    traverse(it, level)
                }
            }

            traverse(firstItemId, 0)
            return results
        }
    }

    private fun readObjString(raf: RandomAccessFile, offset: Long): String {
        raf.seek(offset)
        val bytes = ByteArray(4096)
        val read = raf.read(bytes)
        if (read <= 0) return ""
        val s = String(bytes, 0, read, StandardCharsets.ISO_8859_1)
        val end = s.indexOf("endobj")
        return if (end != -1) s.substring(0, end) else s
    }

    private fun extractTitle(itemStr: String): String {
        // Hex string: /Title <FEFF00480065006C006C006F>
        val hexMatch = Regex("""/Title\s*<([0-9a-fA-F]+)>""").find(itemStr)
        if (hexMatch != null) {
            val hex = hexMatch.groupValues[1]
            return decodeHexString(hex)
        }

        // Literal string: /Title (My Chapter)
        val litMatch = Regex("""/Title\s*\(([^)]+)\)""").find(itemStr)
        if (litMatch != null) {
            return decodeLiteralString(litMatch.groupValues[1])
        }

        return ""
    }

    private fun decodeHexString(hex: String): String {
        val clean = if (hex.length % 2 != 0) hex + "0" else hex
        val bytes = ByteArray(clean.length / 2)
        for (i in bytes.indices) {
            bytes[i] = clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            return String(bytes, 2, bytes.size - 2, StandardCharsets.UTF_16BE)
        }
        return String(bytes, StandardCharsets.ISO_8859_1)
    }

    private fun decodeLiteralString(raw: String): String {
        return raw.replace("\\n", "\n")
            .replace("\\r", "\r")
            .replace("\\t", "\t")
            .replace("\\(", "(")
            .replace("\\)", ")")
            .replace("\\\\", "\\")
            .trim()
    }

    private fun extractDestPageObj(itemStr: String, raf: RandomAccessFile, objOffsets: Map<Int, Long>): Int? {
        // Direct dest: /Dest [ 5 0 R ... ] or /D [ 5 0 R ... ]
        Regex("""/(?:Dest|D)\s*\[\s*(\d+)\s+0\s+R""").find(itemStr)?.groupValues?.get(1)?.toIntOrNull()?.let {
            return it
        }

        // Action dest: /A << ... /D [ 5 0 R ... ] >>
        Regex("""/A\s*<<[\s\S]*?/D\s*\[\s*(\d+)\s+0\s+R""").find(itemStr)?.groupValues?.get(1)?.toIntOrNull()?.let {
            return it
        }

        // Named dest reference: /Dest (\d+ 0 R) or /A (\d+ 0 R)
        val indirectRef = Regex("""/(?:Dest|A)\s+(\d+)\s+0\s+R""").find(itemStr)?.groupValues?.get(1)?.toIntOrNull()
        if (indirectRef != null && indirectRef in objOffsets) {
            val destObjStr = readObjString(raf, objOffsets[indirectRef] ?: return null)
            return Regex("""\[\s*(\d+)\s+0\s+R""").find(destObjStr)?.groupValues?.get(1)?.toIntOrNull()
        }

        return null
    }

    private fun generateOutlineFromText(pageTexts: List<String>): List<PdfBookmark> {
        val list = ArrayList<PdfBookmark>()
        val headingPatterns = listOf(
            Regex("""^(?:chapter|lecture|section|part|unit|week|topic)\s+\d+[:\s\.\-].*""", RegexOption.IGNORE_CASE),
            Regex("""^\d+\.\d+\s+[A-Z].*"""),
            Regex("""^[A-Z][A-Z0-9\s,\-:]{4,40}$""")
        )

        pageTexts.forEachIndexed { pageIndex, text ->
            if (text.isBlank()) return@forEachIndexed
            val lines = text.lines().map { it.trim() }.filter { it.length in 3..60 }
            for (line in lines.take(6)) {
                if (headingPatterns.any { it.matches(line) }) {
                    list += PdfBookmark(title = line, pageIndex = pageIndex, level = 0)
                    break // 1 prominent heading per page max
                }
            }
        }
        return list
    }
}
