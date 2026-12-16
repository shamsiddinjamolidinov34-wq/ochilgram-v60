package uz.ochilgram.app.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import uz.ochilgram.app.tdlib.ChatMessageItem
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

data class GeminiQaTurn(
    val isUser: Boolean,
    val text: String
)

object GeminiAnalyzer {
    suspend fun askAboutChat(
        apiKey: String,
        chatTitle: String,
        messages: List<ChatMessageItem>,
        history: List<GeminiQaTurn>,
        question: String? = null
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanKey = apiKey.trim()
            if (cleanKey.isBlank()) {
                error("Gemini API kaliti kiritilmagan")
            }
            val recent = messages.takeLast(60)
            val transcript = if (recent.isEmpty()) {
                "Chatda hali xabarlar yuklanmagan."
            } else {
                recent.joinToString("\n") { m ->
                    val media = m.mediaTypeLabel?.let { "[$it] " } ?: ""
                    val reply = m.replyToSenderName?.let { "(Javob: $it) " } ?: ""
                    val body = m.text.ifBlank { if (media.isNotBlank()) "Media" else "" }
                    "[${m.timeText}] ${m.senderName}: $reply$media$body".trim()
                }
            }

            val systemPrompt = buildString {
                append("Sen ko‘zi ojiz foydalanuvchilar uchun mo‘ljallangan Ochilgram ilovasining Gemini yordamchisisan. ")
                append("Javoblaringni o‘zbek tilida (lotin yozuvida), aniq, tushunarli va TalkBack o‘qishiga qulay qilib, ")
                append("ortiqcha yulduzcha (**) yoki murakkab markdown belgilarisiz yoz.")
                appendLine()
                appendLine()
                append("Quyida '$chatTitle' chatidagi oxirgi xabarlar ro‘yxati berilgan:")
                appendLine()
                append(transcript)
            }

            val contents = JSONArray()
            contents.put(
                JSONObject().apply {
                    put("role", "user")
                    put("parts", JSONArray().put(JSONObject().put("text", systemPrompt + "\n\nUshbu chatdagi xabarlarni batafsil tahlil qilib ber: asosiy mavzular, muhim fikrlar, savollar va qisqa xulosa.")))
                }
            )

            history.forEach { turn ->
                contents.put(
                    JSONObject().apply {
                        put("role", if (turn.isUser) "user" else "model")
                        put("parts", JSONArray().put(JSONObject().put("text", turn.text)))
                    }
                )
            }

            if (!question.isNullOrBlank()) {
                contents.put(
                    JSONObject().apply {
                        put("role", "user")
                        put("parts", JSONArray().put(JSONObject().put("text", question.trim())))
                    }
                )
            }

            val payload = JSONObject().apply {
                put("contents", contents)
            }

            val url = URL("https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=$cleanKey")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 20_000
                readTimeout = 45_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            }

            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(payload.toString())
                writer.flush()
            }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val rawResponse = stream?.let { s ->
                BufferedReader(InputStreamReader(s, Charsets.UTF_8)).use { it.readText() }
            }.orEmpty()
            conn.disconnect()

            if (code !in 200..299) {
                val errMsg = runCatching {
                    JSONObject(rawResponse).optJSONObject("error")?.optString("message")
                }.getOrNull()?.takeIf { it.isNotBlank() } ?: "HTTP $code xatoligi"
                error("Gemini xatoligi: $errMsg")
            }

            val json = JSONObject(rawResponse)
            val candidates = json.optJSONArray("candidates")
            val first = candidates?.optJSONObject(0)
            val contentObj = first?.optJSONObject("content")
            val parts = contentObj?.optJSONArray("parts")
            val answer = buildString {
                if (parts != null) {
                    for (i in 0 until parts.length()) {
                        val t = parts.optJSONObject(i)?.optString("text").orEmpty()
                        if (t.isNotBlank()) {
                            if (isNotEmpty()) appendLine()
                            append(t)
                        }
                    }
                }
            }.trim()

            if (answer.isBlank()) {
                error("Gemini bo‘sh javob qaytardi")
            }
            answer
        }
    }
}
