package local.personal.agent

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import org.json.JSONObject
import kotlin.concurrent.thread

class AgentNotificationListener : NotificationListenerService() {

    private val ingestUrl = "http://127.0.0.1:8000/api/notifications/ingest"

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val pkg = sbn.packageName ?: return
        if (pkg == applicationContext.packageName) return

        val extras = sbn.notification.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: ""
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: ""
        val channelId = sbn.notification.channelId ?: ""

        val payload = JSONObject().apply {
            put("package_name", pkg)
            put("channel_id", channelId)
            put("title", title.take(180))
            put("text", text.take(300))
            put("post_time", sbn.postTime)
        }.toString()

        thread {
            UsageCollector.setToken(AgentTokenStore.get(applicationContext)); UsageCollector.postJson(ingestUrl, payload)
        }
    }
}
