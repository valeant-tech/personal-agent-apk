package local.personal.agent

import android.content.Context
import androidx.work.Worker
import androidx.work.WorkerParameters
import org.json.JSONObject
import java.util.Calendar

class NightlyWorker(
    appContext: Context,
    params: WorkerParameters
) : Worker(appContext, params) {

    override fun doWork(): Result {
        // 1. Всегда тихо синхронизируем UsageStats
        val synced = UsageCollector.collectAndPush(applicationContext, days = 30)

        // 2. Тяжёлый скан запускаем строго в ночное окно (23:00–07:00), чтобы не греть телефон днём от USB-модема
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val isNight = (hour >= 23 || hour < 7)
        if (!isNight) {
            return if (synced) Result.success() else Result.retry()
        }

        val scanPayload = JSONObject().apply {
            put("duration_minutes", 15)
            put("batch_limit", 25000)
            put("run_ocr", true)
        }.toString()
        UsageCollector.setToken(AgentTokenStore.get(applicationContext))
        val ok = UsageCollector.postJson("http://127.0.0.1:8000/api/cleaner/scan", scanPayload)

        return if (ok) Result.success() else Result.retry()
    }
}
