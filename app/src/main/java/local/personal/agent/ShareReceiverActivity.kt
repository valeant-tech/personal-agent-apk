package local.personal.agent

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

class ShareReceiverActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val action = intent?.action
        val type = intent?.type ?: ""
        if (action == Intent.ACTION_SEND && type.startsWith("text/")) {
            val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim() ?: ""
            val sharedSubject = intent.getStringExtra(Intent.EXTRA_SUBJECT)?.trim() ?: ""
            val sourceApp = referrer?.host ?: ""

            if (sharedText.isEmpty() && sharedSubject.isEmpty()) {
                Toast.makeText(this, "Нечего сохранять в копилку", Toast.LENGTH_SHORT).show()
                finish()
                return
            }

            thread {
                val ok = sendToInbox(sharedSubject, sharedText, sourceApp)
                runOnUiThread {
                    val msg = if (ok) "Сохранено в копилку агента ✓" else "Агент не отвечает (запусти ./start.sh в Termux)"
                    Toast.makeText(applicationContext, msg, Toast.LENGTH_SHORT).show()
                    finish()
                }
            }
        } else {
            Toast.makeText(this, "Поддерживаются текст и ссылки", Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    private fun sendToInbox(title: String, text: String, sourceApp: String): Boolean {
        return try {
            val url = URL("http://127.0.0.1:8000/api/inbox")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 4000
                readTimeout = 5000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                val tok = AgentTokenStore.get(this@ShareReceiverActivity)
                if (tok.isNotEmpty()) setRequestProperty("X-Agent-Token", tok)
            }
            val payload = JSONObject().apply {
                put("title", title)
                put("text", text)
                put("source_app", sourceApp)
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(payload.toString()) }
            val code = conn.responseCode
            conn.disconnect()
            code in 200..299
        } catch (_: Exception) {
            false
        }
    }
}
