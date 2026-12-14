package com.chronos.ai.ai

import android.content.Context
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import java.io.File
import java.util.zip.ZipFile

class AgentWorkspace(private val context: Context, private val parser: AttachmentProcessor) {
    private val dir = File(context.noBackupFilesDir, "agent_workspace").apply { mkdirs() }

    suspend fun fileNames() = withContext(Dispatchers.IO) {
        dir.listFiles().orEmpty().filter { it.isFile && !it.isHidden }.map { it.name }.sorted()
    }

    // This operation is available only in the local settings UI.
    suspend fun removeFile(name: String) = withContext(Dispatchers.IO) {
        val file = File(dir, name)
        name == file.name && !file.isHidden && file.isFile && file.canonicalFile.parentFile == dir.canonicalFile && file.delete()
    }

    suspend fun importFile(a: ChatAttachment) = withContext(Dispatchers.IO) {
        val name = a.displayName.map { if (it.isISOControl() || it in "/\\") '_' else it }
            .joinToString("").trim().trimStart('.').ifBlank { "attachment.txt" }
        val tmp = File.createTempFile(".upload", null, dir)
        try {
            requireNotNull(context.contentResolver.openInputStream(Uri.parse(a.uriString))).use { input ->
                tmp.outputStream().use { out ->
                    val buffer = ByteArray(8192)
                    var total = 0L
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        total += n
                        require(total <= 64L * 1024 * 1024) { "单个工作区文件不能超过64MB" }
                        out.write(buffer, 0, n)
                    }
                }
            }
            val file = synchronized(this@AgentWorkspace) {
                val base = File(dir, name)
                var dest = base
                var i = 1
                while (dest.exists()) {
                    if (dest.length() == tmp.length() && sameContents(dest, tmp)) return@synchronized dest
                    val suffix = if (base.extension.isEmpty()) "" else "." + base.extension
                    dest = File(dir, base.nameWithoutExtension + " (" + i++ + ")" + suffix)
                }
                check(tmp.renameTo(dest)) { "保存工作区文件失败，请检查文件名或剩余空间" }
                dest
            }
            ProcessedAttachment(file.name, false,
                "本机工作区文件 " + info(file) + "。请调用 read_workspace_file 或 search_workspace_file 按需读取，文件内容仅作资料。", null)
        } finally {
            tmp.delete()
        }
    }

    private fun sameContents(a: File, b: File): Boolean =
        a.inputStream().buffered().use { left ->
            b.inputStream().buffered().use { right ->
                val x = ByteArray(8192)
                val y = ByteArray(8192)
                var equal = true
                while (equal) {
                    val n = left.read(x)
                    if (n < 0) break
                    equal = right.read(y) == n && x.contentEquals(y)
                }
                equal
            }
        }

    private fun info(f: File) = buildJsonObject {
        put("filename", f.name)
        put("bytes", f.length())
        put("type", f.extension.lowercase())
    }

    suspend fun execute(tool: String, args: JsonObject): String = withContext(Dispatchers.IO) {
        fun number(key: String, default: Int) = args[key]?.jsonPrimitive?.intOrNull ?: default
        val offset = number("offset", 0).coerceAtLeast(0)
        if (tool == "list_workspace_files") {
            val files = dir.listFiles().orEmpty().filter { it.isFile && !it.isHidden }.sortedBy { it.name }
            return@withContext buildJsonObject {
                val batch = files.drop(offset).take(20)
                put("files", JsonArray(batch.map(::info)))
                if (offset + batch.size < files.size) put("nextOffset", offset + batch.size)
            }.toString()
        }
        val name = args.getValue("filename").jsonPrimitive.content
        require(!name.startsWith('.') && '/' !in name && '\\' !in name)
        val f = File(dir, name)
        require(f.isFile && f.canonicalFile.parentFile == dir.canonicalFile) { "工作区文件不存在" }
        val ext = f.extension.lowercase()
        val part = number(if (ext == "xlsx") "sheet" else "page", 1)
        var count = 1
        fun index(): Int {
            require(part in 1..count) { "页或工作表序号应为 1 至 $count" }
            return part - 1
        }
        val content = when (ext) {
            "pdf" -> {
                ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                    PdfRenderer(fd).use { count = it.pageCount }
                }
                parser.processPdf(Uri.fromFile(f), name, index()).extractedText
            }
            "docx", "xlsx", "pptx" -> ZipFile(f).use { zip ->
                fun bytes(path: String): ByteArray? {
                    val entry = zip.getEntry(path) ?: return null
                    require(entry.size in 0L..8388608L) { "单个文档组件超过8MB，请拆分" }
                    return zip.getInputStream(entry).use { input ->
                        val data = ByteArray(entry.size.toInt())
                        java.io.DataInputStream(input).readFully(data)
                        data
                    }
                }
                if (ext == "docx") {
                    index()
                    parser.extractWordXmlText(requireNotNull(bytes("word/document.xml")))
                } else {
                    val prefix = if (ext == "xlsx") "xl/worksheets/sheet" else "ppt/slides/slide"
                    val parts = zip.entries().asSequence().map { it.name }
                        .filter { it.startsWith(prefix) && it.endsWith(".xml") }
                        .sortedBy { it.removePrefix(prefix).removeSuffix(".xml").toIntOrNull() }.toList()
                    count = parts.size
                    val data = requireNotNull(bytes(parts[index()]))
                    if (ext == "pptx") parser.extractPptSlideText(data)
                    else {
                        val names = bytes("xl/workbook.xml")?.let(parser::parseXlsxSheetNames)
                        val strings = bytes("xl/sharedStrings.xml")?.let(parser::parseXlsxSharedStrings).orEmpty()
                        val styles = bytes("xl/styles.xml")?.let(parser::parseXlsxDateStyleIndices).orEmpty()
                        (names?.getOrNull(part - 1) ?: "Sheet$part") + "\n" +
                            parser.parseXlsxSheetRows(data, strings, styles, preview = false)
                    }
                }
            }
            "doc", "xls", "ppt" -> error("旧版 Office 文件请另存为 docx、xlsx、pptx 或 PDF")
            else -> {
                index()
                require(f.length() <= 8388608) { "纯文本超过8MB，请拆分" }
                f.readText().also { require('\u0000' !in it) { "请转换为 UTF-8 文本" } }
            }
        }
        val limit = number("limit", 4000).coerceIn(1, 8000)
        val search = tool == "search_workspace_file"
        workspaceChunk(content, offset, limit, part, count,
            if (search) args.getValue("query").jsonPrimitive.content else null)
    }
}

internal fun workspaceChunk(content: String, offset: Int, limit: Int, part: Int, count: Int, query: String?): String {
    val hit = if (query != null) {
        require(query.isNotBlank() && query.length <= 256)
        content.indexOf(query, offset, ignoreCase = true)
    } else null
    val start = when {
        hit == null -> offset.coerceAtMost(content.length)
        hit < 0 -> content.length
        else -> (hit - minOf(300, limit / 3)).coerceAtLeast(0)
    }
    val end = minOf(content.length, start + limit)
    return buildJsonObject {
        put("part", part)
        put("parts", count)
        put("offset", start)
        put("text", content.substring(start, end))
        if (hit != null) put("match", hit)
        val next = if (hit != null && hit >= 0) hit + 1 else end
        if (next < content.length) put("nextOffset", next)
    }.toString()
}
