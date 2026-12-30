package com.chronos.ai.ui.school

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.chronos.ai.school.ComputerLessonBridge
import com.chronos.ai.school.ComputerPairingLink
import com.chronos.ai.school.LearningLessonResult
import com.chronos.ai.school.LessonAnswers
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions

@Composable
internal fun ComputerClassPanel(
    result: LearningLessonResult, enabled: Boolean, controller: ComputerClassController, state: ComputerClassStatus
) {
    // Never put an unused pairing token in saved state, logs, or a classroom draft.
    var link by remember(result.worksheetId) { mutableStateOf<ComputerPairingLink?>(null) }
    var input by remember { mutableStateOf("") }
    var showInput by remember { mutableStateOf(false) }
    var warning by remember { mutableStateOf("") }
    fun preview(code: String) {
        val parsed = runCatching { ComputerLessonBridge.validatePairingLink(code) }.getOrNull()
        if (parsed == null) {
            warning = "无法识别。请使用 Chronos 电脑课堂生成的新二维码或完整链接。"
        } else {
            input = ""
            warning = ""
            showInput = false
            link = parsed
        }
    }
    val scanner = rememberLauncherForActivityResult(ScanContract()) { resultCode ->
        val code = resultCode.contents
        if (code == null) warning = "扫码已取消。没有相机权限时可以粘贴配对链接。" else preview(code)
    }
    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("电脑课堂", style = MaterialTheme.typography.titleSmall)
            if (state.message.isNotBlank()) Text(state.message, style = MaterialTheme.typography.bodySmall)
            if (state.active) {
                TextButton(onClick = controller::disconnect) { Text("断开电脑") }
            } else {
                Text("在同一可信网络打开电脑端，生成一次性二维码。", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(enabled = enabled, onClick = {
                        warning = ""
                        runCatching {
                            scanner.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                                .setBeepEnabled(false).setOrientationLocked(false)
                                .setPrompt("对准自己电脑上的 Chronos 课堂二维码").setBarcodeImageEnabled(false))
                        }.onFailure { warning = "相机不可用，请粘贴配对链接。" }
                    }) { Text("扫码连接") }
                    TextButton(enabled = enabled, onClick = { showInput = !showInput; input = "" }) {
                        Text(if (showInput) "收起" else "粘贴链接")
                    }
                }
                if (showInput) {
                    OutlinedTextField(input, { if (it.length <= 1024) input = it }, Modifier.fillMaxWidth(),
                        label = { Text("一次性配对链接") }, singleLine = true, visualTransformation = PasswordVisualTransformation())
                    TextButton({ preview(input) }, enabled = input.isNotBlank() && enabled) { Text("核对电脑地址") }
                }
                if (warning.isNotBlank()) Text(warning, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
    link?.let { pairing ->
        AlertDialog(onDismissRequest = { link = null }, title = { Text("连接这台电脑？") }, text = {
            val shared = if (result.lesson.closedBook) "本次复习题目和草稿" else "这节课的讲义、题目和草稿"
            Text("请核对电脑地址 ${pairing.endpoint.host}:${pairing.endpoint.port}。\n\n只会把${shared}发给这台电脑。配对期间，手机编辑的答案会自动同步。离开课堂会断开连接。")
        }, confirmButton = {
            Button({ link = null; controller.connect(pairing, result) }, enabled = enabled) { Text("确认连接") }
        }, dismissButton = { TextButton({ link = null }) { Text("取消") } })
    }
    state.conflict?.let { both ->
        AlertDialog(onDismissRequest = {}, title = { Text("选择保留哪份答案") }, text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("两端都修改了同一份草稿。可以长按复制，再选择要保留的版本。")
                DraftPreview("手机", both.phone)
                DraftPreview("电脑", both.computer)
                Text(state.message, style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = controller::disconnect) { Text("断开并保留手机草稿") }
            }
        }, confirmButton = {
            Button({ controller.choose(true) }, enabled = !state.resolving) { Text("用电脑稿") }
        }, dismissButton = { TextButton({ controller.choose(false) }, enabled = !state.resolving) { Text("用手机稿") } })
    }
}

@Composable
private fun DraftPreview(label: String, answers: LessonAnswers) {
    Text(label, style = MaterialTheme.typography.titleSmall)
    SelectionContainer { Text("回忆 · ${answers.recall}\n迁移 · ${answers.transfer}") }
}
