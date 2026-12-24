package com.skypilot.agent.control

import java.io.ByteArrayInputStream
import java.util.zip.ZipException
import java.util.zip.ZipInputStream

/** Turns a picked file into words, on the phone, wherever that needs no model. */
object FileContents {
    const val MAX_BYTES = 12 * 1024 * 1024
    private const val MAX_TEXT = 9_000

    /** [text] is null when only a model can read it (a PDF, a picture). [lines] is the exact number of lines of a text file. */
    data class Contents(val text: String?, val lines: Int? = null, val note: String = "")

    private val textEndings = setOf("txt", "md", "csv", "tsv", "json", "xml", "html", "htm", "log", "ini", "yml", "yaml", "srt", "vcf", "ics", "kt", "py", "js", "java", "c", "sh", "properties")
    private val officeParts = mapOf("docx" to "word/document.xml", "odt" to "content.xml", "ods" to "content.xml", "odp" to "content.xml", "xlsx" to "xl/sharedStrings.xml")

    fun ending(name: String) = name.substringAfterLast('.', "").lowercase()

    /** [inside] names one file of an archive; without it an archive answers with the list of its files. */
    fun read(name: String, mime: String, bytes: ByteArray, inside: String = ""): Contents {
        val end = ending(name)
        officeParts[end]?.let { part ->
            val xml = entry(bytes) { it == part } ?: return Contents(null, note = "This document could not be opened.")
            return ofText(xml.second.toString(Charsets.UTF_8).replace(Regex("</(?:w:p|text:p|text:h|si|table:table-row)>"), "\n").replace(Regex("<[^>]+>"), "")
                .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'")).copy(lines = null)
        }
        if (end == "zip" || mime == "application/zip" || mime == "application/x-zip-compressed") {
            if (inside.isBlank()) {
                val names = names(bytes)
                return if (names.isEmpty()) Contents(null, note = "This archive could not be opened.")
                else Contents(names.joinToString("\n").take(MAX_TEXT), note = "An archive with ${names.size} files. To read one of them call read_file again with inside set to its name.")
            }
            val wanted = inside.trim().substringAfterLast('/')
            val (found, data) = entry(bytes) { it == inside.trim() } ?: entry(bytes) { it.substringAfterLast('/').equals(wanted, ignoreCase = true) }
                ?: return Contents(null, note = "There is no '$inside' in this archive. It holds: ${names(bytes).take(40).joinToString(", ")}")
            return read(found.substringAfterLast('/'), "", data)
        }
        if (end in textEndings || mime.startsWith("text/") || mime == "application/json") return ofText(bytes.toString(Charsets.UTF_8))
        return Contents(null)
    }

    private fun ofText(raw: String): Contents {
        val text = raw.removePrefix("\uFEFF").replace("\r\n", "\n")
        val lines = if (text.isEmpty()) 0 else text.removeSuffix("\n").count { it == '\n' } + 1
        return Contents(text.take(MAX_TEXT), lines, if (text.length > MAX_TEXT) "Only the first $MAX_TEXT of ${text.length} characters." else "")
    }

    private fun names(bytes: ByteArray): List<String> = walk(bytes) { zip -> generateSequence { zip.nextEntry }.filterNot { it.isDirectory }.map { it.name }.take(500).toList() } ?: emptyList()

    private fun entry(bytes: ByteArray, wanted: (String) -> Boolean): Pair<String, ByteArray>? = walk(bytes) { zip ->
        generateSequence { zip.nextEntry }.firstOrNull { !it.isDirectory && wanted(it.name) }?.let { e ->
            // Never more than a sane file: a small archive can unpack to gigabytes.
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            while (out.size() <= MAX_BYTES) { val n = zip.read(buffer); if (n < 0) break; out.write(buffer, 0, n) }
            if (out.size() > MAX_BYTES) null else e.name to out.toByteArray()
        }
    }

    private fun <T> walk(bytes: ByteArray, use: (ZipInputStream) -> T): T? = try {
        ZipInputStream(ByteArrayInputStream(bytes)).use(use)
    } catch (e: ZipException) {
        null
    } catch (e: java.io.IOException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    }
}
