package com.chronos.ai.ui.school

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.chronos.ai.school.LearningLessonResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.UUID

@Composable
fun ComputerWorksheet(result: LearningLessonResult, enabled: Boolean, recall: (String) -> Unit, transfer: (String) -> Unit) {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    var info by remember { mutableStateOf("") }
    val lesson = result.lesson
    val id = UUID.nameUUIDFromBytes(listOf(result.dayItemId, result.unit.attempts,
        lesson.recallQuestion, lesson.transferQuestion).joinToString("|").toByteArray()).toString()
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/html")) { uri ->
        if (uri != null) scope.launch {
            info = runCatching {
                withContext(Dispatchers.IO) {
                    val page = worksheet(id, lesson.recallQuestion, lesson.transferQuestion)
                    requireNotNull(resolver.openOutputStream(uri)).bufferedWriter().use { it.write(page) }
                }
                "将 HTML 文件传到电脑，在浏览器打开作答，保存 JSON 后传回手机。"
            }.getOrDefault("导出失败，请重新选择保存位置")
        }
    }
    val load = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            info = runCatching {
                val answers = withContext(Dispatchers.IO) {
                    val buffer = CharArray(32001)
                    val count = requireNotNull(resolver.openInputStream(uri)).bufferedReader().use { reader ->
                        var used = 0
                        while (used < buffer.size) {
                            val n = reader.read(buffer, used, buffer.size - used)
                            if (n < 0) break
                            used += n
                        }
                        used
                    }
                    require(count < buffer.size)
                    val data = JSONObject(String(buffer, 0, count))
                    require(data.getString("id") == id)
                    listOf("recall", "transfer").map { data.getString(it).also { value -> require(value.length in 1..4000) } }
                }
                recall(answers.first())
                transfer(answers.last())
                "已填入答案，确认后提交检验。"
            }.getOrDefault("请选择本次课堂导出的答案 JSON，每题最多 4000 字。")
        }
    }
    TextButton({ export.launch("Chronos.html") }, enabled = enabled) { Text("导出电脑答题页（含题目原文）") }
    TextButton({ load.launch(arrayOf("*/*")) }, enabled = enabled) { Text("导入电脑答案") }
    if (info.isNotEmpty()) Text(info)
}

internal fun worksheet(id: String, first: String, second: String): String {
    fun escape(text: String) = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    return """<!doctype html><meta charset="utf-8"><title>Chronos 课堂</title>
        <style>body{max-width:760px;margin:6vh auto;background:#eef6f2;color:#123d38;font:18px/1.7 system-ui}
        textarea{width:100%;border:1px solid #93afa4;border-radius:12px;padding:14px;font-size:17px}
        button{background:#145a50;color:white;border:0;padding:14px 28px;border-radius:24px}</style>
        <h1>Chronos · 课堂检验</h1><p>草稿只保存在这台电脑的浏览器里。</p><form><label>主动回忆 · ${escape(first)}
        <textarea required maxlength="4000" rows="6" id="a"></textarea></label>
        <label>迁移应用 · ${escape(second)}<textarea required maxlength="4000" rows="9" id="b"></textarea></label>
        <button>保存答案，传回手机</button> <button type="button" id="clear">清除本机草稿</button></form><script>
        const key = 'chronos-worksheet-$id';
        const firstAnswer = document.querySelector('#a');
        const secondAnswer = document.querySelector('#b');
        try {
          const saved = JSON.parse(localStorage.getItem(key) || '{}');
          firstAnswer.value = saved.recall || '';
          secondAnswer.value = saved.transfer || '';
        } catch (_) {}
        const saveDraft = () => {
          try { localStorage.setItem(key, JSON.stringify({recall:firstAnswer.value, transfer:secondAnswer.value})); } catch (_) {}
        };
        firstAnswer.addEventListener('input', saveDraft);
        secondAnswer.addEventListener('input', saveDraft);
        document.querySelector('#clear').onclick = () => {
          try { localStorage.removeItem(key); } catch (_) {}
          firstAnswer.value = ''; secondAnswer.value = '';
        };
        document.forms[0].onsubmit = event => {
          event.preventDefault();
          const data = {id:'$id', recall:document.querySelector('#a').value, transfer:document.querySelector('#b').value};
          const link = document.createElement('a');
          link.href = URL.createObjectURL(new Blob([JSON.stringify(data)], {type:'application/json'}));
          link.download = 'Chronos.json';
          link.click();
        };
        </script>""".trimIndent()
}
