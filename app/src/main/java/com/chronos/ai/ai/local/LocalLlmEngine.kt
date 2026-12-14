package com.chronos.ai.ai.local

import dev.ffmpegkit.llama.Llama
import dev.ffmpegkit.llama.LlamaConfig
import dev.ffmpegkit.llama.LlamaModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 端侧 llama.cpp 推理引擎封装（基于 dev.ffmpegkit-maintained:llama-android）
 * 使用 Mutex 保证单实例线程安全，支持模型懒加载与内存释放。
 */
class LocalLlmEngine {

    private val mutex = Mutex()
    private var loadedModel: LlamaModel? = null
    private var loadedModelPath: String? = null

    suspend fun generate(
        modelFile: File,
        systemPrompt: String,
        userPrompt: String,
        maxTokens: Int = 768
    ): Result<String> = withContext(Dispatchers.IO) {
        mutex.withLock {
            runCatching {
                if (!modelFile.exists()) {
                    throw IllegalStateException("本地模型文件不存在：${modelFile.name}")
                }
                val targetPath = modelFile.absolutePath
                if (loadedModel == null || loadedModelPath != targetPath) {
                    loadedModel?.let { runCatching { Llama.releaseModel(it) } }
                    loadedModel = null
                    loadedModelPath = null

                    val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 6)
                    val config = LlamaConfig(
                        contextSize = 4096,
                        threads = threads,
                        gpuLayers = 0,
                        temperature = 0.2f
                    )
                    loadedModel = Llama.loadModel(modelPath = targetPath, config = config)
                    loadedModelPath = targetPath
                }

                val model = loadedModel ?: throw IllegalStateException("模型加载失败")
                val result = Llama.complete(
                    model = model,
                    prompt = userPrompt,
                    systemPrompt = systemPrompt,
                    maxTokens = maxTokens
                )
                result.text.trim()
            }
        }
    }

    suspend fun release() = withContext(Dispatchers.IO) {
        mutex.withLock {
            loadedModel?.let { runCatching { Llama.releaseModel(it) } }
            loadedModel = null
            loadedModelPath = null
        }
    }
}
