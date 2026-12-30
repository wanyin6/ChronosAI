package com.chronos.ai.ai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.util.Base64
import android.util.Xml
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.util.zip.ZipInputStream
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class ChatAttachment(
    val uriString: String,
    val displayName: String,
    val mimeType: String,
    val isImage: Boolean
)

data class ProcessedAttachment(
    val displayName: String,
    val isImage: Boolean,
    val extractedText: String,
    val imageBase64DataUrl: String?
)

/**
 * 附件处理器：
 * - 图片：等比压缩为 JPEG Base64（供云端 Vision 模型看图）+ ML Kit 端侧离线中文 OCR（供本地/纯文本模型读取）
 * - PDF：渲染前 6 页为图片并离线 OCR 提取文字
 * - Office 文档（.docx / .xlsx / .pptx）：零依赖原生 ZIP + XmlPullParser 提取完整段落、表格与日期单元格
 * - 文本类文件（TXT/MD/CSV/JSON/ICS 等）：直接读取 UTF-8 文本
 */
class AttachmentProcessor(private val context: Context) {

    val workspace by lazy { AgentWorkspace(context, this) }

    companion object {
        private const val MAX_EXTRACTED_CHARS = 18_000
        private const val MAX_ZIP_ENTRY_BYTES = 8 * 1024 * 1024
        private val EXCEL_EPOCH = LocalDate.of(1899, 12, 30)
        private val BUILTIN_DATE_FMT_IDS = setOf(
            14, 15, 16, 17, 18, 19, 20, 21, 22, 27, 30, 31, 32, 33,
            45, 46, 47, 50, 51, 52, 53, 55, 56, 57, 58
        )
    }

    private val textRecognizer by lazy {
        TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    }

    suspend fun process(attachment: ChatAttachment): ProcessedAttachment = processWithLimits(
        attachment = attachment,
        maxChars = MAX_EXTRACTED_CHARS,
        maxPdfPages = 6,
        includeImagePayload = true
    )

    /** Deep, bounded extraction for the private learning workspace. */
    suspend fun processForLearning(
        attachment: ChatAttachment,
        maxChars: Int = 300_000,
        maxPdfPages: Int = 120
    ): ProcessedAttachment = processWithLimits(
        attachment = attachment,
        maxChars = maxChars.coerceIn(MAX_EXTRACTED_CHARS, 500_000),
        maxPdfPages = maxPdfPages.coerceIn(6, 200),
        includeImagePayload = false
    )

    private suspend fun processWithLimits(
        attachment: ChatAttachment,
        maxChars: Int,
        maxPdfPages: Int,
        includeImagePayload: Boolean
    ): ProcessedAttachment = withContext(Dispatchers.IO) {
        val uri = Uri.parse(attachment.uriString)
        val lowerName = attachment.displayName.lowercase()
        val lowerMime = attachment.mimeType.lowercase()
        when {
            attachment.isImage -> processImage(uri, attachment.displayName, includeImagePayload)
            lowerMime.contains("pdf") || lowerName.endsWith(".pdf") -> {
                processPdf(uri, attachment.displayName, maxPages = maxPdfPages, maxChars = maxChars)
            }
            lowerName.endsWith(".docx") || lowerMime.contains("wordprocessingml") -> {
                processDocx(uri, attachment.displayName, maxChars)
            }
            lowerName.endsWith(".xlsx") || lowerMime.contains("spreadsheetml") -> {
                processXlsx(uri, attachment.displayName, maxChars)
            }
            lowerName.endsWith(".pptx") || lowerMime.contains("presentationml") -> {
                processPptx(uri, attachment.displayName, maxChars)
            }
            lowerName.endsWith(".doc") || lowerName.endsWith(".xls") || lowerName.endsWith(".ppt") -> {
                ProcessedAttachment(
                    displayName = attachment.displayName,
                    isImage = false,
                    extractedText = "[暂不支持旧版二进制 Office 格式（.doc/.xls/.ppt），请另存为 .docx/.xlsx/.pdf 或截图后上传]",
                    imageBase64DataUrl = null
                )
            }
            else -> processPlainText(uri, attachment.displayName, maxChars)
        }
    }

    private suspend fun processImage(uri: Uri, name: String, includeImagePayload: Boolean): ProcessedAttachment {
        val bitmap = decodeScaledBitmap(uri, maxDimension = 1280)
            ?: return ProcessedAttachment(name, true, "[图片读取失败]", null)

        val base64Url = if (includeImagePayload) bitmapToDataUrl(bitmap) else null
        val ocrText = runCatching {
            val image = InputImage.fromBitmap(bitmap, 0)
            textRecognizer.process(image).awaitResult().text.trim()
        }.getOrDefault("")

        bitmap.recycle()
        return ProcessedAttachment(
            displayName = name,
            isImage = true,
            extractedText = ocrText,
            imageBase64DataUrl = base64Url
        )
    }

    internal suspend fun processPdf(
        uri: Uri,
        name: String,
        pageIndex: Int? = null,
        maxPages: Int = 6,
        maxChars: Int = MAX_EXTRACTED_CHARS
    ): ProcessedAttachment {
        val sb = StringBuilder()
        runCatching {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    val pageLimit = renderer.pageCount.coerceAtMost(maxPages)
                    for (i in (pageIndex?.let { it..it } ?: (0 until pageLimit))) {
                        if (sb.length >= maxChars) break
                        renderer.openPage(i).use { page ->
                            val bmp = Bitmap.createBitmap(
                                (page.width * 1.5f).toInt().coerceAtMost(1400),
                                (page.height * 1.5f).toInt().coerceAtMost(2000),
                                Bitmap.Config.ARGB_8888
                            )
                            Canvas(bmp).drawColor(Color.WHITE)
                            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            val pageText = runCatching {
                                textRecognizer.process(InputImage.fromBitmap(bmp, 0)).awaitResult().text.trim()
                            }.getOrDefault("")
                            if (pageText.isNotBlank()) {
                                sb.append("--- 第 ${i + 1} 页 ---\n").append(pageText).append("\n")
                            }
                            bmp.recycle()
                        }
                    }
                }
            }
        }
        val text = sb.toString().trim().ifBlank { "[PDF 未识别出文字]" }
        return ProcessedAttachment(name, false, text.take(maxChars), null)
    }

    /**
     * 解析 Word (.docx) 文档：提取正文段落与表格内容
     */
    private fun processDocx(uri: Uri, name: String, maxChars: Int): ProcessedAttachment {
        val extracted = runCatching {
            val xmlEntries = readZipXmlEntries(uri) { entryName ->
                entryName == "word/document.xml" ||
                    entryName.startsWith("word/header") ||
                    entryName.startsWith("word/footer")
            }
            val docBytes = xmlEntries["word/document.xml"]
                ?: return@runCatching "[Word 文档中未找到正文内容]"
            extractWordXmlText(docBytes)
        }.getOrElse { err ->
            "[Word 文档解析失败：${err.message}]"
        }
        val clean = extracted.trim().ifBlank { "[Word 文档内容为空]" }
        return ProcessedAttachment(name, false, clean.take(maxChars), null)
    }

    internal fun extractWordXmlText(xmlBytes: ByteArray): String {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(ByteArrayInputStream(xmlBytes), "UTF-8")

        val out = StringBuilder()
        var inTableCell = false
        val cellBuffer = StringBuilder()
        val rowCells = mutableListOf<String>()

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            val tag = parser.name?.substringAfter(':')
            when (event) {
                XmlPullParser.START_TAG -> when (tag) {
                    "tr" -> rowCells.clear()
                    "tc" -> {
                        inTableCell = true
                        cellBuffer.clear()
                    }
                    "t" -> {
                        val txt = runCatching { parser.nextText() }.getOrDefault("")
                        if (inTableCell) cellBuffer.append(txt) else out.append(txt)
                    }
                    "tab" -> {
                        if (inTableCell) cellBuffer.append(" ") else out.append("\t")
                    }
                    "br", "cr" -> {
                        if (inTableCell) cellBuffer.append(" ") else out.append("\n")
                    }
                }
                XmlPullParser.END_TAG -> when (tag) {
                    "p" -> {
                        if (inTableCell) {
                            if (cellBuffer.isNotEmpty() && !cellBuffer.endsWith(" ")) {
                                cellBuffer.append(" ")
                            }
                        } else if (out.isNotEmpty() && !out.endsWith("\n")) {
                            out.append("\n")
                        }
                    }
                    "tc" -> {
                        rowCells.add(cellBuffer.toString().trim().replace(Regex("\\s+"), " "))
                        inTableCell = false
                        cellBuffer.clear()
                    }
                    "tr" -> {
                        if (rowCells.any { it.isNotBlank() }) {
                            out.append(rowCells.joinToString(" | ")).append("\n")
                        }
                        rowCells.clear()
                    }
                }
            }
            event = parser.next()
        }
        return out.toString().replace(Regex("\n{3,}"), "\n\n")
    }

    /**
     * 解析 Excel (.xlsx) 工作簿：解析 sharedStrings、styles（日期格式）与所有工作表单元格
     */
    private fun processXlsx(uri: Uri, name: String, maxChars: Int): ProcessedAttachment {
        val extracted = runCatching {
            val xmlEntries = readZipXmlEntries(uri) { entryName ->
                entryName == "xl/sharedStrings.xml" ||
                    entryName == "xl/workbook.xml" ||
                    entryName == "xl/styles.xml" ||
                    (entryName.startsWith("xl/worksheets/sheet") && entryName.endsWith(".xml"))
            }

            val sharedStrings = xmlEntries["xl/sharedStrings.xml"]
                ?.let { parseXlsxSharedStrings(it) }
                .orEmpty()
            val dateStyleIndices = xmlEntries["xl/styles.xml"]
                ?.let { parseXlsxDateStyleIndices(it) }
                .orEmpty()
            val sheetNames = xmlEntries["xl/workbook.xml"]
                ?.let { parseXlsxSheetNames(it) }
                .orEmpty()

            val sheetEntries = xmlEntries.entries
                .filter { it.key.startsWith("xl/worksheets/sheet") && it.key.endsWith(".xml") }
                .sortedBy { extractTrailingNumber(it.key) }

            if (sheetEntries.isEmpty()) {
                return@runCatching "[Excel 文件中未找到工作表]"
            }

            val sb = StringBuilder()
            sheetEntries.forEachIndexed { idx, (_, sheetBytes) ->
                val sheetTitle = sheetNames.getOrNull(idx) ?: "Sheet${idx + 1}"
                val rowsText = parseXlsxSheetRows(sheetBytes, sharedStrings, dateStyleIndices)
                if (rowsText.isNotBlank()) {
                    sb.append("=== 工作表：").append(sheetTitle).append(" ===\n")
                    sb.append(rowsText).append("\n")
                }
            }
            sb.toString()
        }.getOrElse { err ->
            "[Excel 表格解析失败：${err.message}]"
        }

        val clean = extracted.trim().ifBlank { "[Excel 表格内容为空]" }
        return ProcessedAttachment(name, false, clean.take(maxChars), null)
    }

    internal fun parseXlsxSharedStrings(xmlBytes: ByteArray): List<String> {
        val result = mutableListOf<String>()
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(ByteArrayInputStream(xmlBytes), "UTF-8")

        var inSi = false
        val current = StringBuilder()
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            val tag = parser.name?.substringAfter(':')
            when (event) {
                XmlPullParser.START_TAG -> when (tag) {
                    "si" -> {
                        inSi = true
                        current.clear()
                    }
                    "t" -> if (inSi) {
                        current.append(runCatching { parser.nextText() }.getOrDefault(""))
                    }
                }
                XmlPullParser.END_TAG -> if (tag == "si") {
                    result.add(current.toString())
                    inSi = false
                }
            }
            event = parser.next()
        }
        return result
    }

    internal fun parseXlsxDateStyleIndices(xmlBytes: ByteArray): Set<Int> {
        val customDateFmtIds = mutableSetOf<Int>()
        val dateStyleIndices = mutableSetOf<Int>()
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(ByteArrayInputStream(xmlBytes), "UTF-8")

        var inCellXfs = false
        var xfIndex = 0
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            val tag = parser.name?.substringAfter(':')
            when (event) {
                XmlPullParser.START_TAG -> when (tag) {
                    "numFmt" -> {
                        val fmtId = parser.getAttributeValue(null, "numFmtId")?.toIntOrNull()
                        val code = parser.getAttributeValue(null, "formatCode").orEmpty().lowercase()
                        if (fmtId != null && (
                                code.contains("yy") ||
                                    code.contains("mm") ||
                                    code.contains("dd") ||
                                    code.contains("月") ||
                                    code.contains("日")
                                )
                        ) {
                            customDateFmtIds.add(fmtId)
                        }
                    }
                    "cellXfs" -> {
                        inCellXfs = true
                        xfIndex = 0
                    }
                    "xf" -> if (inCellXfs) {
                        val fmtId = parser.getAttributeValue(null, "numFmtId")?.toIntOrNull()
                        if (fmtId != null && (fmtId in BUILTIN_DATE_FMT_IDS || fmtId in customDateFmtIds)) {
                            dateStyleIndices.add(xfIndex)
                        }
                        xfIndex++
                    }
                }
                XmlPullParser.END_TAG -> if (tag == "cellXfs") {
                    inCellXfs = false
                }
            }
            event = parser.next()
        }
        return dateStyleIndices
    }

    internal fun parseXlsxSheetNames(xmlBytes: ByteArray): List<String> {
        val names = mutableListOf<String>()
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(ByteArrayInputStream(xmlBytes), "UTF-8")
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG && parser.name?.substringAfter(':') == "sheet") {
                val sheetName = parser.getAttributeValue(null, "name")
                if (!sheetName.isNullOrBlank()) names.add(sheetName)
            }
            event = parser.next()
        }
        return names
    }

    internal fun parseXlsxSheetRows(
        xmlBytes: ByteArray,
        sharedStrings: List<String>,
        dateStyleIndices: Set<Int>,
        preview: Boolean = true,
        onRow: ((List<String>) -> Unit)? = null
    ): String {
        val sb = StringBuilder()
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(ByteArrayInputStream(xmlBytes), "UTF-8")

        val rowMap = sortedMapOf<Int, String>()
        var currentColIdx = 0
        var cellType: String? = null
        var cellStyleIdx: Int? = null
        var inInlineStr = false
        val inlineBuf = StringBuilder()
        var rowCount = 0

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            val tag = parser.name?.substringAfter(':')
            when (event) {
                XmlPullParser.START_TAG -> when (tag) {
                    "row" -> {
                        rowMap.clear()
                        currentColIdx = 0
                    }
                    "c" -> {
                        val ref = parser.getAttributeValue(null, "r")
                        currentColIdx = if (!ref.isNullOrBlank()) excelColToIndex(ref) else currentColIdx
                        cellType = parser.getAttributeValue(null, "t")
                        cellStyleIdx = parser.getAttributeValue(null, "s")?.toIntOrNull()
                        inInlineStr = false
                        inlineBuf.clear()
                    }
                    "is" -> inInlineStr = true
                    "t" -> if (inInlineStr) {
                        inlineBuf.append(runCatching { parser.nextText() }.getOrDefault(""))
                    }
                    "v" -> {
                        val raw = runCatching { parser.nextText() }.getOrDefault("").trim()
                        val value = when (cellType) {
                            "s" -> raw.toIntOrNull()?.let { sharedStrings.getOrNull(it) }.orEmpty()
                            "b" -> if (raw == "1") "TRUE" else "FALSE"
                            "str", "e" -> raw
                            else -> formatExcelNumericOrDate(raw, cellStyleIdx in dateStyleIndices)
                        }.replace(Regex("\\s+"), " ").trim()
                        if (value.isNotEmpty()) {
                            rowMap[currentColIdx] = value
                        }
                    }
                }
                XmlPullParser.END_TAG -> when (tag) {
                    "is" -> {
                        val text = inlineBuf.toString().replace(Regex("\\s+"), " ").trim()
                        if (text.isNotEmpty()) {
                            rowMap[currentColIdx] = text
                        }
                        inInlineStr = false
                    }
                    "c" -> currentColIdx++
                    "row" -> {
                        if (rowMap.isNotEmpty()) {
                            val maxCol = rowMap.lastKey().coerceIn(0, if (preview) 30 else 16383)
                            if (onRow != null) {
                                require(maxCol < 256 && rowCount++ < 5000) { "请仅保留课表工作区" }
                                onRow((0..maxCol).map { rowMap[it].orEmpty() })
                            }
                            val line = (0..maxCol).joinToString(" | ") { col ->
                                rowMap[col].orEmpty()
                            }.trimEnd(' ', '|')
                            if (line.isNotBlank()) {
                                sb.append(line).append("\n")
                                rowCount++
                                if (!preview) require(sb.length <= 8000000) { "工作表过大，请拆分" }
                                if (preview && (rowCount >= 400 || sb.length >= MAX_EXTRACTED_CHARS)) {
                                    sb.append("...(表格内容较长，后续行已截断)\n")
                                    return sb.toString()
                                }
                            }
                        }
                    }
                }
            }
            event = parser.next()
        }
        return sb.toString()
    }

    private fun formatExcelNumericOrDate(raw: String, isDateStyle: Boolean): String {
        val num = raw.toDoubleOrNull() ?: return raw
        if (isDateStyle && num >= 20_000.0 && num <= 70_000.0) {
            val days = num.toLong()
            val date = EXCEL_EPOCH.plusDays(days)
            val frac = num - days
            return if (frac > 0.001) {
                val totalMinutes = Math.round(frac * 24 * 60).toInt()
                val hh = (totalMinutes / 60).coerceIn(0, 23)
                val mm = (totalMinutes % 60).coerceIn(0, 59)
                String.format(java.util.Locale.ROOT, "%s %02d:%02d", date.toString(), hh, mm)
            } else {
                date.toString()
            }
        }
        return if (num % 1.0 == 0.0 && num >= Long.MIN_VALUE && num <= Long.MAX_VALUE) {
            num.toLong().toString()
        } else {
            raw
        }
    }

    private fun excelColToIndex(cellRef: String): Int {
        var col = 0
        for (ch in cellRef) {
            if (ch in 'A'..'Z') {
                col = col * 26 + (ch - 'A' + 1)
            } else if (ch in 'a'..'z') {
                col = col * 26 + (ch - 'a' + 1)
            } else {
                break
            }
        }
        return (col - 1).coerceAtLeast(0)
    }

    /**
     * 解析 PowerPoint (.pptx) 幻灯片文本
     */
    private fun processPptx(uri: Uri, name: String, maxChars: Int): ProcessedAttachment {
        val extracted = runCatching {
            val xmlEntries = readZipXmlEntries(uri) { entryName ->
                entryName.startsWith("ppt/slides/slide") && entryName.endsWith(".xml")
            }
            val slides = xmlEntries.entries.sortedBy { extractTrailingNumber(it.key) }
            val sb = StringBuilder()
            slides.forEachIndexed { idx, (_, bytes) ->
                val slideText = extractPptSlideText(bytes)
                if (slideText.isNotBlank()) {
                    sb.append("--- 第 ${idx + 1} 页 ---\n").append(slideText).append("\n")
                }
            }
            sb.toString()
        }.getOrElse { err ->
            "[PPT 解析失败：${err.message}]"
        }
        val clean = extracted.trim().ifBlank { "[PPT 中未提取到文字]" }
        return ProcessedAttachment(name, false, clean.take(maxChars), null)
    }

    internal fun extractPptSlideText(xmlBytes: ByteArray): String {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(ByteArrayInputStream(xmlBytes), "UTF-8")
        val sb = StringBuilder()
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            val tag = parser.name?.substringAfter(':')
            when (event) {
                XmlPullParser.START_TAG -> if (tag == "t") {
                    sb.append(runCatching { parser.nextText() }.getOrDefault(""))
                }
                XmlPullParser.END_TAG -> if (tag == "p" && sb.isNotEmpty() && !sb.endsWith("\n")) {
                    sb.append("\n")
                }
            }
            event = parser.next()
        }
        return sb.toString().trim()
    }

    private fun readZipXmlEntries(
        uri: Uri,
        predicate: (String) -> Boolean
    ): Map<String, ByteArray> {
        val result = linkedMapOf<String, ByteArray>()
        context.contentResolver.openInputStream(uri)?.use { input ->
            ZipInputStream(input).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory && predicate(entry.name)) {
                        val baos = ByteArrayOutputStream()
                        val buf = ByteArray(8192)
                        var total = 0
                        while (true) {
                            val read = zis.read(buf)
                            if (read <= 0) break
                            total += read
                            if (total > MAX_ZIP_ENTRY_BYTES) break
                            baos.write(buf, 0, read)
                        }
                        result[entry.name] = baos.toByteArray()
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
        }
        return result
    }

    private fun extractTrailingNumber(path: String): Int {
        val match = Regex("(\\d+)\\.xml$").find(path)
        return match?.groupValues?.getOrNull(1)?.toIntOrNull() ?: Int.MAX_VALUE
    }

    private fun processPlainText(uri: Uri, name: String, maxChars: Int): ProcessedAttachment {
        val rawBytes = runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val baos = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                var total = 0
                while (total < 256 * 1024) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    baos.write(buf, 0, read)
                    total += read
                }
                baos.toByteArray()
            }
        }.getOrNull()

        if (rawBytes == null || rawBytes.isEmpty()) {
            return ProcessedAttachment(name, false, "[文件内容为空或读取失败]", null)
        }

        // 检测二进制文件，避免将乱码喂给模型
        val sampleLen = rawBytes.size.coerceAtMost(512)
        var nullCount = 0
        for (i in 0 until sampleLen) {
            if (rawBytes[i] == 0.toByte()) nullCount++
        }
        if (nullCount > 2) {
            return ProcessedAttachment(
                displayName = name,
                isImage = false,
                extractedText = "[该二进制文件格式暂不支持直接读取，目前支持图片、PDF、Word(.docx)、Excel(.xlsx)、PPT(.pptx) 及纯文本文件]",
                imageBase64DataUrl = null
            )
        }

        val text = String(rawBytes, Charsets.UTF_8).trim().ifBlank { "[文件内容为空]" }
        return ProcessedAttachment(name, false, text.take(maxChars), null)
    }

    private fun decodeScaledBitmap(uri: Uri, maxDimension: Int): Bitmap? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, options)
        }
        var sampleSize = 1
        val maxSide = maxOf(options.outWidth, options.outHeight)
        while (maxSide / sampleSize > maxDimension * 2) {
            sampleSize *= 2
        }
        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val raw = context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, decodeOpts)
        } ?: return null

        val scale = maxDimension.toFloat() / maxOf(raw.width, raw.height).coerceAtLeast(1)
        return if (scale < 1f) {
            val scaled = Bitmap.createScaledBitmap(
                raw,
                (raw.width * scale).toInt().coerceAtLeast(1),
                (raw.height * scale).toInt().coerceAtLeast(1),
                true
            )
            if (scaled != raw) raw.recycle()
            scaled
        } else {
            raw
        }
    }

    private fun bitmapToDataUrl(bitmap: Bitmap): String {
        val baos = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 80, baos)
        val b64 = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
        return "data:image/jpeg;base64,$b64"
    }

    private suspend fun <T> Task<T>.awaitResult(): T = suspendCancellableCoroutine { cont ->
        addOnSuccessListener { res -> cont.resume(res) }
        addOnFailureListener { err -> cont.resumeWithException(err) }
    }
}
