package local.personal.agent

import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

object UsageCollector {

    private const val SYNC_URL = "http://127.0.0.1:8000/api/apps/sync"
    @Volatile private var cachedToken: String = ""
    fun setToken(t: String) { if (t.isNotEmpty()) cachedToken = t }

    fun collectAndPush(context: Context, days: Int = 30): Boolean {
        cachedToken = AgentTokenStore.get(context)
        val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
            ?: return false

        val pm = context.packageManager
        val cal = Calendar.getInstance()
        val endTime = cal.timeInMillis
        cal.add(Calendar.DAY_OF_YEAR, -days)
        val startTime = cal.timeInMillis

        val stats = usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, startTime, endTime)
        if (stats.isNullOrEmpty()) return false

        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val aggregated = mutableMapOf<Pair<String, String>, Triple<String, Long, Long>>()
        val sentIcons = mutableSetOf<String>()

        for (item in stats) {
            val pkg = item.packageName ?: continue
            val fgMs = item.totalTimeInForeground
            if (fgMs <= 0L && item.lastTimeUsed <= 0L) continue

            val dateStr = fmt.format(Date(item.firstTimeStamp))
            val label = resolveLabel(pm, pkg)
            val key = pkg to dateStr
            val prev = aggregated[key]
            if (prev == null) {
                aggregated[key] = Triple(label, fgMs, item.lastTimeUsed)
            } else {
                aggregated[key] = Triple(label, prev.second + fgMs, maxOf(prev.third, item.lastTimeUsed))
            }
        }

        val arr = JSONArray()
        for ((key, value) in aggregated) {
            val pkg = key.first
            val iconB64 = if (sentIcons.add(pkg)) resolveIconBase64(pm, pkg) else ""
            val obj = JSONObject().apply {
                put("package_name", pkg)
                put("app_label", value.first)
                put("date_str", key.second)
                put("foreground_ms", value.second)
                put("launch_count", if (value.second > 0) 1 else 0)
                put("last_used_ts", value.third)
                put("icon_b64", iconB64)
            }
            arr.put(obj)
        }

        val payload = JSONObject().put("entries", arr).toString()
        return postJson(SYNC_URL, payload)
    }

    private fun resolveLabel(pm: PackageManager, pkg: String): String {
        return try {
            val ai = pm.getApplicationInfo(pkg, 0)
            pm.getApplicationLabel(ai).toString()
        } catch (_: Exception) {
            pkg
        }
    }

    private fun resolveIconBase64(pm: PackageManager, pkg: String): String {
        return try {
            val drawable = pm.getApplicationIcon(pkg)
            val size = 48
            val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            drawable.setBounds(0, 0, size, size)
            drawable.draw(canvas)
            val out = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.PNG, 85, out)
            "data:image/png;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        } catch (_: Exception) {
            ""
        }
    }

    fun postJson(urlStr: String, jsonBody: String): Boolean {
        return try {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 4000
                readTimeout = 10000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                if (cachedToken.isNotEmpty()) setRequestProperty("X-Agent-Token", cachedToken)
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(jsonBody) }
            val ok = conn.responseCode in 200..299
            conn.disconnect()
            ok
        } catch (_: Exception) {
            false
        }
    }
}
