package com.chronos.ai.ui.school

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Text
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import com.chronos.ai.school.LearningLessonResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.chronos.ai.school.LessonAnswers
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.io.Reader

@Composable
fun ComputerWorksheet(
    result: LearningLessonResult, enabled: Boolean, current: LessonAnswers, apply: (LessonAnswers) -> Unit
) {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    var info by remember { mutableStateOf("") }
    val lesson = result.lesson
    val id = result.worksheetId
    var pending by rememberSaveable(id) { mutableStateOf<List<String>?>(null) }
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
                    requireNotNull(resolver.openInputStream(uri)).bufferedReader().use { readWorksheetAnswers(id, it) }
                }
                pending = listOf(answers.recall, answers.transfer)
                "请核对电脑答案，确定后再填入手机。"
            }.getOrDefault("请选择本次课堂导出的答案 JSON，两题均需作答，每题最多 4000 字。")
        }
    }
    TextButton({ export.launch("Chronos.html") }, enabled = enabled) { Text("导出电脑答题页（含题目原文）") }
    TextButton({ load.launch(arrayOf("*/*")) }, enabled = enabled) { Text("导入电脑答案") }
    if (info.isNotEmpty()) Text(info)
    pending?.let { values ->
        val incoming = LessonAnswers(values[0], values[1])
        val conflict = (current.recall.isNotEmpty() || current.transfer.isNotEmpty()) && incoming != current
        if (conflict) Text("手机已有不同的草稿。请先保留下方输入框中仍需要的内容。")
        SelectionContainer { Text("电脑 · 主动回忆\n" + incoming.recall + "\n\n电脑 · 迁移应用\n" + incoming.transfer) }
        TextButton(onClick = {
            apply(incoming)
            pending = null
            info = "已填入答案，确认后提交检验。"
        }, enabled = enabled) { Text(if (conflict) "用电脑答案替换两题草稿" else "填入两题答案") }
        TextButton(onClick = { pending = null; info = "手机草稿未改动。" }) { Text("保留手机草稿") }
    }
}

internal fun readWorksheetAnswers(id: String, reader: Reader): LessonAnswers {
    val buffer = CharArray(32_001)
    var used = 0
    while (used < buffer.size) {
        val count = reader.read(buffer, used, buffer.size - used)
        if (count < 0) break
        used += count
    }
    require(used < buffer.size)
    val data = Json.parseToJsonElement(String(buffer, 0, used).removePrefix("\uFEFF")).jsonObject
    fun field(name: String): String {
        val value = data[name]
        require(value is JsonPrimitive && value.isString && value.content.isNotBlank())
        return value.content
    }
    require(field("id") == id)
    return LessonAnswers(field("recall"), field("transfer"))
}

internal fun worksheet(id: String, first: String, second: String): String {
    fun escape(text: String) = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    require(id.matches(Regex("[a-zA-Z0-9_-]{1,128}")))
    return """<!doctype html>
        <html lang="zh-CN"><head><meta charset="utf-8">
        <meta name="viewport" content="width=device-width, initial-scale=1">
        <meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; form-action 'none'; base-uri 'none'">
        <title>Chronos · 离线课堂</title>
        <style>
        *{box-sizing:border-box}body{margin:0;background:#eef5f1;color:#153f3d;font:16px/1.7 system-ui,sans-serif}
        main{max-width:880px;margin:auto;padding:clamp(16px,5vw,52px) 16px}h1{margin:0;font-size:clamp(24px,5vw,36px)}
        h1 span{color:#147168}p{margin:5px 0 18px;color:#516b68}label{display:block;margin:14px 0;background:#fff;border:1px solid #d8e7e0;border-radius:20px;padding:clamp(12px,3vw,26px)}
        b{display:block;color:#147168}label span{display:block;white-space:pre-wrap;overflow-wrap:anywhere;margin:5px 0 14px;font-size:18px}
        textarea{width:100%;resize:vertical;background:#f7faf9;border:1px solid #adccc2;border-radius:12px;padding:14px;font:inherit;color:inherit}
        button{cursor:pointer;background:#125f55;color:white;border:0;padding:12px 21px;border-radius:30px;font:inherit;margin-bottom:8px}
        button:focus-visible,textarea:focus-visible{outline:3px solid #ce781a;outline-offset:3px}#clear{color:#17594f;background:#dbeae3}
        #status{min-height:1.7em}small{display:block;color:#486c65;text-align:right}
        </style></head><body><main>
        <h1><span>Chronos</span> · 离线课堂</h1><p>在这里答两道题，保存 JSON 后传回手机。评分由手机上的老师完成。</p>
        <form autocomplete="off"><label><b>01　主动回忆</b><span>${escape(first)}</span>
        <textarea required maxlength="4000" rows="5" id="a" spellcheck="false"></textarea><small id="countA"></small></label>
        <label><b>02　迁移应用</b><span>${escape(second)}</span>
        <textarea required maxlength="4000" rows="7" id="b" spellcheck="false"></textarea><small id="countB"></small></label>
        <p id="status" role="status">草稿保存在本机浏览器，公用电脑使用后请清除。</p>
        <button type="submit">保存答案 JSON</button> <button type="button" id="clear">清除本机草稿</button></form>
        <p>导出的 JSON 是明文。清除草稿不会删除已下载的文件。</p></main><script>
        const key = 'chronos-worksheet-$id';
        const a = document.getElementById('a'), b = document.getElementById('b');
        const statusLine = document.getElementById('status');
        function counts() {
          document.getElementById('countA').textContent = a.value.length + ' / 4000';
          document.getElementById('countB').textContent = b.value.length + ' / 4000';
        }
        try {
          const saved = JSON.parse(localStorage.getItem(key) || '{}');
          a.value = typeof saved.recall === 'string' ? saved.recall.slice(0,4000) : '';
          b.value = typeof saved.transfer === 'string' ? saved.transfer.slice(0,4000) : '';
          if (a.value || b.value) statusLine.textContent = '已恢复本机草稿，请检查后继续。';
        } catch (_) { statusLine.textContent = '无法恢复浏览器草稿，请及时保存 JSON。'; }
        counts();
        function saveDraft() {
          counts();
          try {
            localStorage.setItem(key, JSON.stringify({recall:a.value, transfer:b.value}));
            statusLine.textContent = '已保存到本机浏览器，尚未传回手机。';
          } catch (_) { statusLine.textContent = '本机无法保存草稿，离开前请保存 JSON。'; }
        }
        for (const answer of [a,b]) answer.addEventListener('input', () => { answer.setCustomValidity(''); saveDraft(); });
        document.getElementById('clear').onclick = () => {
          if (!window.confirm('清空这节课的两份草稿？已下载的文件会保留。')) return;
          try {
            localStorage.removeItem(key);
            statusLine.textContent = '本机草稿已清除。';
          } catch (_) { statusLine.textContent = '未能清除浏览器存储，请手动检查。'; }
          a.value = ''; b.value = ''; counts();
        };
        document.forms[0].onsubmit = event => {
          event.preventDefault();
          for (const answer of [a,b]) {
            if (!answer.value.trim()) { answer.setCustomValidity('请输入答案。'); answer.reportValidity(); return; }
          }
          const data = {id:'$id', recall:a.value, transfer:b.value};
          const link = document.createElement('a');
          link.href = URL.createObjectURL(new Blob([JSON.stringify(data)], {type:'application/json'}));
          link.download = 'Chronos.json';
          link.click();
          setTimeout(() => URL.revokeObjectURL(link.href), 30000);
          statusLine.textContent = '请检查下载文件，在手机本节课选择「导入电脑答案」。';
        };
        </script></body></html>""".trimIndent()
}
