package com.chronos.ai.school

import android.content.Context
import android.net.Uri
import com.chronos.ai.ai.AttachmentProcessor
import com.chronos.ai.ai.ChatAttachment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/**
 * Private, app-owned source store for AI School.
 * Room receives only metadata. Extracted text is read on demand and never becomes chat history.
 */
class LearningMaterialWorkspace(
    context: Context,
    private val processor: AttachmentProcessor
) {
    private val context = context.applicationContext
    private val root = File(context.noBackupFilesDir, "learning_workspace").apply { mkdirs() }

    suspend fun importMaterial(goalId: String, attachment: ChatAttachment): ImportedLearningMaterial = withContext(Dispatchers.IO) {
        val safeGoal = goalId.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.ifBlank { "unassigned" }
        val dir = File(root, safeGoal).apply { mkdirs() }
        val sourceId = sha256(attachment.uriString + ":" + attachment.displayName + ":" + System.nanoTime()).take(24)
        val safeName = attachment.displayName.map { if (it.isISOControl() || it == '/' || it == '\\') '_' else it }
            .joinToString("").trim().trimStart('.').ifBlank { "material" }
        val source = File(dir, "$sourceId-$safeName")
        val extracted = File(dir, "$sourceId.txt")
        val tmp = File.createTempFile(".learning-upload-", ".tmp", dir)
        try {
            copyBounded(attachment.uriString, tmp)
            val parsed = processor.processForLearning(
                attachment.copy(uriString = Uri.fromFile(tmp).toString())
            )
            check(tmp.renameTo(source)) { "保存学习资料失败，请检查可用空间" }
            extracted.writeText(parsed.extractedText, Charsets.UTF_8)
            val chunks = LearningRetrieval.split(parsed.extractedText)
            return@withContext ImportedLearningMaterial(
                workspacePath = source.relativeTo(root).path.replace(File.separatorChar, '/'),
                extractedPath = extracted.relativeTo(root).path.replace(File.separatorChar, '/'),
                title = attachment.displayName,
                mimeType = attachment.mimeType,
                contentHash = source.inputStream().use { input ->
                    val digest = MessageDigest.getInstance("SHA-256")
                    val buffer = ByteArray(16384)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        digest.update(buffer, 0, n)
                    }
                    digest.digest().joinToString("") { "%02x".format(it) }
                },
                characterCount = parsed.extractedText.length,
                chunkCount = chunks.size,
                isImage = parsed.isImage
            )
        } catch (error: Throwable) {
            source.delete()
            extracted.delete()
            throw error
        } finally {
            tmp.delete()
        }
    }

    suspend fun readExtracted(relativePath: String): String = withContext(Dispatchers.IO) {
        val file = safeFile(relativePath)
        require(file.isFile) { "学习资料不存在" }
        file.readText(Charsets.UTF_8)
    }

    suspend fun restoreExtracted(materialId: String, text: String): String = withContext(Dispatchers.IO) {
        require(materialId.isNotBlank() && materialId.all { it.isLetterOrDigit() || it == '-' || it == '_' })
        require(text.length <= 2_000_000) { "单份学习资料提取文本超过备份安全上限" }
        val directory = File(root, "restored").apply { mkdirs() }
        val destination = File(directory, "$materialId-${sha256(text).take(16)}.txt")
        val temporary = File.createTempFile(".restore-", ".tmp", directory)
        try {
            temporary.writeText(text, Charsets.UTF_8)
            check(temporary.renameTo(destination)) { "无法恢复学习资料文本" }
        } finally {
            temporary.delete()
        }
        destination.relativeTo(root).path.replace(File.separatorChar, '/')
    }

    suspend fun deleteMaterial(relativePath: String, extractedPath: String): Boolean = withContext(Dispatchers.IO) {
        val source = safeFile(relativePath)
        val text = safeFile(extractedPath)
        val deletedSource = !source.exists() || source.delete()
        val deletedText = !text.exists() || text.delete()
        deletedSource && deletedText
    }

    suspend fun storePublicSnapshot(goalId: String, materialId: String, title: String, url: String, host: String, text: String): ImportedPublicSnapshot = withContext(Dispatchers.IO) {
        val safeGoal = goalId.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.ifBlank { "unassigned" }
        val dir = File(root, safeGoal).apply { mkdirs() }
        val safeId = materialId.filter { it.isLetterOrDigit() || it == '-' || it == '_' }
        require(safeId.isNotBlank()) { "非法资料编号" }
        val content = text.trim().take(250_000)
        val dest = File(dir, "$safeId.txt")
        dest.writeText(content, Charsets.UTF_8)
        return@withContext ImportedPublicSnapshot(
            extractedPath = dest.relativeTo(root).path.replace(File.separatorChar, '/'),
            title = title.take(240), url = url.take(2_000), host = host.take(255),
            contentHash = sha256(content), characterCount = content.length,
            chunkCount = LearningRetrieval.split(content).size
        )
    }

    private fun safeFile(relativePath: String): File {
        require(relativePath.isNotBlank() && !relativePath.startsWith('/') && ".." !in relativePath.split('/'))
        val file = File(root, relativePath)
        require(file.canonicalPath.startsWith(root.canonicalPath + File.separator)) { "非法学习资料路径" }
        return file
    }

    private fun copyBounded(uriString: String, destination: File) {
        val uri = Uri.parse(uriString)
        // The original bytes are kept only in the app-owned noBackup workspace, never in Room.
        // The 64 MiB cap matches the existing attachment safety boundary.
        context.contentResolver.openInputStream(uri)?.use { input -> destination.outputStream().use { out ->
            val buffer = ByteArray(8192)
            var total = 0L
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                total += n
                require(total <= 64L * 1024 * 1024) { "单个学习资料不能超过 64MB" }
                out.write(buffer, 0, n)
            }
        } } ?: error("无法读取上传资料")
    }

    private fun sha256(value: String): String = sha256(value.toByteArray(Charsets.UTF_8))
    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}

data class ImportedLearningMaterial(
    val workspacePath: String,
    val extractedPath: String,
    val title: String,
    val mimeType: String,
    val contentHash: String,
    val characterCount: Int,
    val chunkCount: Int,
    val isImage: Boolean
)

data class ImportedPublicSnapshot(
    val extractedPath: String,
    val title: String,
    val url: String,
    val host: String,
    val contentHash: String,
    val characterCount: Int,
    val chunkCount: Int
)
