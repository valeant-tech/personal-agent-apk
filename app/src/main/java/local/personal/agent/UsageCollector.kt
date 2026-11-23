package local.personal.agent

import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.PackageManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

object UsageCollector {

    private const val SYNC_URL = "http://127.0.0.1:8000/api/apps/sync"

    fun collectAndPush(context: Context, days: Int = 30): Boolean {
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
            val obj = JSONObject().apply {
                put("package_name", key.first)
                put("app_label", value.first)
                put("date_str", key.second)
                put("foreground_ms", value.second)
                put("launch_count", if (value.second > 0) 1 else 0)
                put("last_used_ts", value.third)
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

    fun postJson(urlStr: String, jsonBody: String): Boolean {
        return try {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 4000
                readTimeout = 8000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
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
