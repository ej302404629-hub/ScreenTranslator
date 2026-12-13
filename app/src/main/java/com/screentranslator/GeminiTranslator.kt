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
            val inputJson = JSONObject()
            blocks.forEachIndexed { index, text ->
                inputJson.put(index.toString(), text)
            }

            val extraRule = if (customPrompt.isNotBlank()) "\n額外指示：$customPrompt" else ""
            val systemPrompt = """
                你是專業的螢幕畫面即時翻譯引擎。
                請將使用者提供的 JSON 物件中每個 value 翻譯成「$targetLang」。
                規則：
                1. 必須回傳純 JSON 物件，且保留完全相同的數字 key。
                2. 譯文需精簡自然，適合直接覆蓋在原本的 UI 或對話框上。
                3. 若內容已經是目標語言、純數字或無意義符號，請原樣保留。$extraRule
            """.trimIndent()

            val bodyJson = JSONObject().apply {
                put("system_instruction", JSONObject().apply {
                    put("parts", JSONArray().put(JSONObject().put("text", systemPrompt)))
                })
                put("contents", JSONArray().put(JSONObject().apply {
                    put("role", "user")
                    put("parts", JSONArray().put(JSONObject().put("text", inputJson.toString())))
                }))
                put("generationConfig", JSONObject().apply {
                    put("responseMimeType", "application/json")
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
