package com.chronos.ai.ui.school

import com.chronos.ai.school.ComputerLessonBridge
import com.chronos.ai.school.ComputerPairingLink
import com.chronos.ai.school.DraftConflict
import com.chronos.ai.school.LearningLessonResult
import com.chronos.ai.school.LessonAnswers
import java.io.IOException
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

data class ComputerClassStatus(
    val active: Boolean = false,
    val message: String = "",
    val conflict: DraftConflict? = null,
    val resolving: Boolean = false
)

/** One serial writer per classroom. Late replies cannot overwrite newer keystrokes. */
class ComputerClassController(
    private val scope: CoroutineScope,
    private val answers: () -> LessonAnswers,
    private val receive: (LessonAnswers) -> Unit
) {
    private var job: Job? = null
    private var choices = Channel<Boolean>(1)
    private val status = MutableStateFlow(ComputerClassStatus())
    val state = status.asStateFlow()

    fun disconnect() {
        job?.cancel()
        job = null
        choices.close()
        status.value = ComputerClassStatus()
    }

    fun choose(useComputer: Boolean) {
        val current = status.value
        if (current.conflict != null && !current.resolving && choices.trySend(useComputer).isSuccess) {
            status.value = current.copy(resolving = true)
        }
    }

    fun connect(link: ComputerPairingLink, lesson: LearningLessonResult) {
        disconnect()
        val decisions = Channel<Boolean>(1)
        choices = decisions
        job = scope.launch {
            status.value = ComputerClassStatus(true, "正在核对电脑身份…")
            var synced = answers()
            var revision = 0L
            try {
                val session = ComputerLessonBridge.pair(link, lesson, synced)
                try {
                    var failures = 0
                    var choice: Boolean? = null
                    status.value = ComputerClassStatus(true, "已连接 · 请在手机确认后提交检验")
                    while (isActive) {
                        val local = answers()
                        val edited = local != synced
                        val next = try {
                            when {
                                choice != null -> session.resolve(revision, choice)
                                edited -> session.push(revision, local)
                                else -> session.poll()
                            }
                        } catch (e: IOException) {
                            if (e is SSLException || ++failures > 3) throw e
                            status.value = status.value.copy(message = "连接中断，正在重连（$failures/3）…")
                            delay(1_000L * failures)
                            continue
                        }
                        ensureActive()
                        check(next.revision >= revision)
                        failures = 0
                        if (next.conflict != null) {
                            revision = next.revision
                            val both = next.conflict.copy(phone = answers())
                            status.value = ComputerClassStatus(true, "两端都改了答案，请选择要保留的版本。", both)
                            choice = decisions.receive()
                            continue
                        }
                        // A poll raced with a local edit. Keep the old revision so that the
                        // next write detects the competing edit instead of accepting it.
                        if (!edited && choice == null && local != answers() && next.draft != synced) continue
                        val keepLocal = choice == false || local != answers()
                        val fromComputer = !keepLocal && next.draft != local
                        if (fromComputer) receive(next.draft)
                        revision = next.revision
                        synced = next.draft
                        choice = null
                        status.value = ComputerClassStatus(true,
                            if (fromComputer) "已收到电脑草稿 · 请核对后提交检验" else "已连接 · 手机草稿自动同步，评分由手机提交")
                        delay(1_200)
                    }
                } finally {
                    withContext(NonCancellable) { withTimeoutOrNull(2_000) { runCatching { session.close() } } }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive()
                val message = when (e) {
                    is SSLException -> "电脑身份或证书时间不符，连接已终止。请核对时间并重新扫码。"
                    is IllegalStateException -> "会话已失效，请在电脑重新生成二维码。"
                    else -> "无法连接电脑。请确认两端在同一可信局域网，并检查电脑防火墙。"
                }
                status.value = ComputerClassStatus(message = message + " 手机草稿保留。")
            }
        }
    }
}
