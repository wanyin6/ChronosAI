package com.chronos.ai.ai.local

import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean

/** Native completion is blocking. Keep its lock until it really returns, even after UI cancellation. */
internal class InferenceGate(private val timeoutMs: Long = 120_000L) {
    private val native = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()

    suspend fun run(block: suspend (stillWanted: () -> Boolean) -> String): Result<String> {
        val caller = currentCoroutineContext()
        caller.ensureActive()
        val abandoned = AtomicBoolean(false)
        val worker = native.async {
            if (!lock.tryLock()) return@async Result.failure<String>(
                IllegalStateException("本地引擎仍被占用，请稍后再试。查询今明日安排仍可使用。"))
            try {
                val wanted = { caller.isActive && !abandoned.get() }
                check(wanted()) { "已停止等待" }
                Result.success(block(wanted))
            } catch (e: Exception) {
                Result.failure(e)
            } catch (e: LinkageError) {
                Result.failure(IllegalStateException("当前设备无法启动推理引擎，请检查设备兼容性。", e))
            } finally {
                lock.unlock()
            }
        }
        return try {
            withTimeoutOrNull(timeoutMs) { worker.await() }
                ?: Result.failure(IllegalStateException("等待超过 2 分钟，已忽略这次结果。可改用轻量模型或在今日直接制定目标。"))
        } finally {
            abandoned.set(true)
        }
    }

    suspend fun exclusive(action: () -> Unit) = withContext(Dispatchers.IO) { lock.withLock { action() } }
}
