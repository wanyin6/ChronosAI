package com.chronos.ai.ai.local

import java.io.File
import java.nio.ByteBuffer
import java.nio.CharBuffer

private object NativeLlama {
    init { System.loadLibrary("chronos") }
    external fun load(path: ByteArray, events: InferenceEvents): Long
    external fun generate(handle: Long, input: ByteArray, limit: Int, threads: Int, events: InferenceEvents): Int
    external fun free(handle: Long)
}

/** Keep incomplete UTF-8 sequences for the next token, including split emoji. */
internal class InferenceEvents(
    private val wanted: () -> Boolean,
    private val stage: (String) -> Unit,
    private val output: (String) -> Unit
) {
    private val decoder = Charsets.UTF_8.newDecoder()
    private val text = StringBuilder()
    private var tail = byteArrayOf()
    private var last = ""

    fun progress(phase: Int, value: Int): Boolean {
        if (!wanted()) return false
        val label = when (phase) {
            0 -> "加载模型 · $value%"
            1 -> "处理输入 · $value%"
            else -> "正在生成回复"
        }
        if (label != last) {
            last = label
            stage(label)
        }
        return true
    }

    fun piece(data: ByteArray): Boolean {
        if (!wanted()) return false
        val bytes = ByteBuffer.wrap(tail + data)
        val chars = CharBuffer.allocate(bytes.remaining())
        val result = decoder.decode(bytes, chars, false)
        if (result.isError) result.throwException()
        tail = ByteArray(bytes.remaining()).also { bytes.get(it) }
        chars.flip()
        if (chars.hasRemaining()) {
            text.append(chars)
            output(text.toString())
        }
        return wanted()
    }

    fun finish(): String {
        check(tail.isEmpty()) { "回复中断，请重试" }
        return text.toString().trim()
    }
}

class LocalLlmEngine {
    private val gate = InferenceGate()
    private var handle = 0L
    private var loadedPath: String? = null

    suspend fun generate(
        modelFile: File, systemPrompt: String, userPrompt: String, maxTokens: Int = 768,
        onStage: (String) -> Unit = {}, onOutput: (String) -> Unit = {}
    ): Result<String> = gate.run { wanted ->
        check(modelFile.isFile) { "找不到模型，请重新下载" }
        val events = InferenceEvents(wanted, onStage, onOutput)
        if (handle == 0L || loadedPath != modelFile.absolutePath) {
            unload()
            events.progress(0, 0)
            handle = NativeLlama.load(modelFile.absolutePath.toByteArray(), events)
            check(handle != 0L) { "加载失败，请检查模型文件和可用内存" }
            loadedPath = modelFile.absolutePath
            events.progress(0, 100)
        } else onStage("模型已就绪")
        check(events.progress(1, 0)) { "已停止" }
        val prompt = chatPrompt(systemPrompt, userPrompt, modelFile.name.startsWith("qwen3", true))
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
        when (NativeLlama.generate(handle, prompt.toByteArray(), maxTokens, threads, events)) {
            0 -> events.finish()
            1 -> error("内容过长，请缩短输入或拆分附件")
            3 -> error("已停止")
            4 -> error("回复超出长度限制，请拆成更小的问题。未执行本次排期。")
            else -> error("推理失败，请释放内存或尝试更小的模型")
        }
    }

    private fun unload() {
        if (handle != 0L) NativeLlama.free(handle)
        handle = 0L
        loadedPath = null
    }
    suspend fun release() = gate.exclusive { unload() }
}

internal fun chatPrompt(system: String, user: String, qwen3: Boolean): String {
    fun clean(text: String) = text.replace("<|", "< |")
    val prefix = if (qwen3) "<think>\n\n</think>\n\n" else ""
    return "<|im_start|>system\n${clean(system)}<|im_end|>\n" +
        "<|im_start|>user\n${clean(user)}<|im_end|>\n<|im_start|>assistant\n$prefix"
}
