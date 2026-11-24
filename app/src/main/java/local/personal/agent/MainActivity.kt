package local.personal.agent

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Color
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var lockOverlay: LinearLayout
    private var isUnlocked = false
    private val agentUrl = "http://127.0.0.1:8000"

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = FrameLayout(this).apply {
            setBackgroundColor(0xFF0B0D10.toInt())
        }

        webView = WebView(this).apply {
            setBackgroundColor(0xFF0B0D10.toInt())
            visibility = View.INVISIBLE
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            webChromeClient = WebChromeClient()
            webViewClient = object : WebViewClient() {
                override fun onReceivedError(
                    view: WebView,
                    request: WebResourceRequest,
                    error: WebResourceError
                ) {
                    if (request.isForMainFrame) {
                        view.loadDataWithBaseURL(
                            null,
                            offlineFallbackHtml(),
                            "text/html",
                            "UTF-8",
                            null
                        )
                    }
                }
            }
            addJavascriptInterface(AndroidBridge(), "AndroidBridge")
        }

        lockOverlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(0xFF0B0D10.toInt())
            setPadding(64, 64, 64, 64)

            addView(TextView(this@MainActivity).apply {
                text = "Personal Agent"
                setTextColor(0xFFF3F5F8.toInt())
                textSize = 22f
                gravity = Gravity.CENTER
            })
            addView(TextView(this@MainActivity).apply {
                text = "Вход защищён биометрией"
                setTextColor(0xFF8F99A8.toInt())
                textSize = 14f
                gravity = Gravity.CENTER
                setPadding(0, 16, 0, 48)
            })
            addView(Button(this@MainActivity).apply {
                text = "Разблокировать отпечатком"
                setBackgroundColor(0xFF3B82F6.toInt())
                setTextColor(Color.WHITE)
                setPadding(40, 28, 40, 28)
                setOnClickListener { promptBiometric() }
            })
        }

        root.addView(webView)
        root.addView(lockOverlay)
        setContentView(root)

        scheduleNightlyWorker()
        promptBiometric()
    }

    private fun promptBiometric() {
        val authenticators = BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL
        val bm = BiometricManager.from(this)
        if (bm.canAuthenticate(authenticators) != BiometricManager.BIOMETRIC_SUCCESS) {
            unlockApp()
            return
        }

        val executor = ContextCompat.getMainExecutor(this)
        val prompt = BiometricPrompt(this, executor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                super.onAuthenticationSucceeded(result)
                unlockApp()
            }
        })

        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle("Personal Agent")
            .setSubtitle("Подтвердите вход отпечатком пальца")
            .setAllowedAuthenticators(authenticators)
            .build()

        prompt.authenticate(info)
    }

    private fun unlockApp() {
        if (isUnlocked) return
        isUnlocked = true
        lockOverlay.visibility = View.GONE
        webView.visibility = View.VISIBLE
        syncUsageInBackground()
        webView.loadUrl(agentUrl)
    }

    private fun scheduleNightlyWorker() {
        val constraints = Constraints.Builder()
            .setRequiresCharging(true)
            .build()

        val request = PeriodicWorkRequestBuilder<NightlyWorker>(12, TimeUnit.HOURS)
            .setConstraints(constraints)
            .build()

        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            "personal_agent_nightly",
            ExistingPeriodicWorkPolicy.KEEP,
            request
        )
    }

    private fun syncUsageInBackground() {
        thread {
            UsageCollector.collectAndPush(applicationContext, days = 30)
        }
    }

    private fun offlineFallbackHtml(): String = """
        <!DOCTYPE html>
        <html lang="ru">
        <head>
          <meta name="viewport" content="width=device-width, initial-scale=1.0">
          <style>
            body { background:#0B0D10; color:#F3F5F8; font-family:sans-serif; padding:32px 20px; text-align:center; }
            .card { background:#151921; border:1px solid rgba(255,255,255,0.08); border-radius:20px; padding:24px; margin-top:40px; }
            button { background:#3B82F6; color:#fff; border:none; border-radius:14px; padding:14px 20px; font-size:15px; font-weight:600; width:100%; margin-top:16px; }
            .muted { color:#8F99A8; font-size:14px; line-height:1.5; }
          </style>
        </head>
        <body>
          <div class="card">
            <h2>Сервер в Termux не запущен</h2>
            <p class="muted">Открой Termux и выполни <code>cd ~/personal-agent && ./start.sh</code>, затем нажми кнопку ниже.</p>
            <button onclick="location.href='http://127.0.0.1:8000'">Повторить подключение</button>
          </div>
        </body>
        </html>
    """.trimIndent()

    inner class AndroidBridge {
        @JavascriptInterface
        fun uninstallApp(packageName: String) {
            runOnUiThread {
                val intent = Intent(Intent.ACTION_DELETE).apply {
                    data = Uri.parse("package:$packageName")
                }
                startActivity(intent)
            }
        }

        @JavascriptInterface
        fun openUsageAccessSettings() {
            runOnUiThread {
                startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            }
        }

        @JavascriptInterface
        fun openNotificationListenerSettings() {
            runOnUiThread {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }
        }

        @JavascriptInterface
        fun openChannelSettings(packageName: String, channelId: String) {
            runOnUiThread {
                val intent = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).apply {
                    putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                    putExtra(Settings.EXTRA_CHANNEL_ID, channelId)
                }
                startActivity(intent)
            }
        }

        @JavascriptInterface
        fun scanMedia(path: String) {
            MediaScannerConnection.scanFile(applicationContext, arrayOf(path), null, null)
        }

        @JavascriptInterface
        fun syncNow() {
            syncUsageInBackground()
        }
    }
}
