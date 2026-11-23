package local.personal.agent

import android.content.Context
import androidx.work.Worker
import androidx.work.WorkerParameters
import org.json.JSONObject

class NightlyWorker(
    appContext: Context,
    params: WorkerParameters
) : Worker(appContext, params) {

    override fun doWork(): Result {
        // 1. Синхронизируем экранное время за 30 дней
        UsageCollector.collectAndPush(applicationContext, days = 30)

        // 2. Запускаем большой ночной скан памяти на зарядке (2000 файлов)
        val scanPayload = JSONObject().apply {
            put("batch_limit", 2000)
            put("run_ocr", true)
        }.toString()
        UsageCollector.postJson("http://127.0.0.1:8000/api/cleaner/scan", scanPayload)

        return Result.success()
    }
}
