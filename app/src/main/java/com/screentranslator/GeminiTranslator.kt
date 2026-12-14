package com.screentranslator

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class TranslateResponse(
    val translations: Map<Int, String>?,
    val error: String?
)

object GeminiTranslator {
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    suspend fun translateBlocks(
        apiKey: String,
        model: String,
        targetLang: String,
        customPrompt: String,
        blocks: List<String>
    ): TranslateResponse = withContext(Dispatchers.IO) {
        try {
            val safeTargetLang = targetLang.ifBlank { "繁體中文（台灣）" }
            val inputJson = JSONObject()
            blocks.forEachIndexed { index, text ->
                inputJson.put(index.toString(), text)
            }

            val extraRule = if (customPrompt.isNotBlank()) "\n額外指示：$customPrompt" else ""
            val systemPrompt = "你是專業的手機螢幕即時翻譯器，務必將所有外文精準翻譯為「$safeTargetLang」，只回傳合法的 JSON 物件。"

            val userPrompt = """
                請將下方 JSON 物件中每一個 value 的文字內容翻譯成「$safeTargetLang」。
                規則：
                1. 嚴格保留原本的數字 key，只回傳純 JSON 物件，不要加任何說明文字。
                2. 所有英文、日文、韓文（包含按鈕、選單、標題與短詞）都必須翻譯，絕不可直接照抄英文原文。
                3. 只有純數字、純符號，或本來就已經是「$safeTargetLang」的內容才原樣保留。$extraRule

                範例輸入：{"0": "Settings", "1": "Start Game"}
                範例輸出：{"0": "設定", "1": "開始遊戲"}

                待翻譯 JSON：
                ${inputJson}
            """.trimIndent()

            val bodyJson = JSONObject().apply {
                put("systemInstruction", JSONObject().apply {
                    put("parts", JSONArray().put(JSONObject().put("text", systemPrompt)))
                })
                put("contents", JSONArray().put(JSONObject().apply {
                    put("role", "user")
                    put("parts", JSONArray().put(JSONObject().put("text", userPrompt)))
                }))
                put("generationConfig", JSONObject().apply {
                    put("responseMimeType", "application/json")
                    put("temperature", 0.2)
                })
            }

            val url = "https://generativelanguage.googleapis.com/v1beta/models/${model.trim()}:generateContent?key=${apiKey.trim()}"
            val request = Request.Builder()
                .url(url)
                .post(bodyJson.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            client.newCall(request).execute().use { response ->
                val respStr = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    return@withContext TranslateResponse(null, "API 錯誤 (${response.code}):$respStr")
                }

                val root = JSONObject(respStr)
                val rawText = root
                    .getJSONArray("candidates")
                    .getJSONObject(0)
                    .getJSONObject("content")
                    .getJSONArray("parts")
                    .getJSONObject(0)
                    .getString("text")
                    .trim()
                    .removePrefix("```json")
                    .removePrefix("```")
                    .removeSuffix("```")
                    .trim()

                val translatedJson = JSONObject(rawText)
                val resultMap = LinkedHashMap<Int, String>()
                val keys = translatedJson.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val idx = key.toIntOrNull()
                    if (idx != null) {
                        resultMap[idx] = translatedJson.optString(key, "")
                    }
                }
                TranslateResponse(resultMap, null)
            }
        } catch (e: Exception) {
            TranslateResponse(null, e.message ?: "未知錯誤")
        }
    }
}
