package local.personal.agent

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Color
import android.media.MediaRecorder
import android.media.MediaScannerConnection
import android.webkit.ValueCallback
import java.io.DataOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.speech.RecognizerIntent
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import org.json.JSONObject
import android.view.Gravity
import android.view.View
import android.webkit.JavascriptInterface
import android.Manifest
import android.content.pm.PackageManager
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import androidx.core.app.ActivityCompat
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var lockOverlay: LinearLayout
    private lateinit var lockSubtext: TextView
    private var isUnlocked = false
    private var backgroundedAtMs: Long = 0L
    private val agentUrl = "http://127.0.0.1:8000"
    private val relockTimeoutMs = 120_000L // 2 минуты в фоне -> повторная проверка

    private val pkgRegex = Regex("^[a-zA-Z0-9_.]+$")
    private var nativeRecorder: MediaRecorder? = null
    private var nativeRecFile: File? = null
    private var fileUploadCallback: ValueCallback<Array<Uri>>? = null

    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val cb = fileUploadCallback
        fileUploadCallback = null
        if (cb == null) return@registerForActivityResult
        if (result.resultCode == RESULT_OK) {
            val uri = result.data?.data
            cb.onReceiveValue(if (uri != null) arrayOf(uri) else null)
        } else {
            cb.onReceiveValue(null)
        }
    }

    private val voiceLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            val matches = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            val spoken = matches?.firstOrNull()?.trim() ?: ""
            if (spoken.isNotEmpty()) {
                val jsArg = JSONObject.quote(spoken)
                webView.post {
                    webView.evaluateJavascript("window.onNativeVoiceResult && window.onNativeVoiceResult($jsArg);", null)
                }
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = FrameLayout(this).apply {
            setBackgroundColor(0xFF0B0D10.toInt())
        }

        // Корректная обработка системных панелей и клавиатуры (Android 15 edge-to-edge)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        webView = WebView(this).apply {
            setBackgroundColor(0xFF0B0D10.toInt())
            visibility = View.INVISIBLE
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            webChromeClient = object : WebChromeClient() {
                override fun onPermissionRequest(request: PermissionRequest) {
                    val isLocal = request.origin?.host == "127.0.0.1" || request.origin?.host == "localhost"
                    if (!isLocal) {
                        request.deny()
                        return
                    }
                    runOnUiThread {
                        if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                            ActivityCompat.requestPermissions(this@MainActivity, arrayOf(Manifest.permission.RECORD_AUDIO), 1001)
                        }
                        request.grant(request.resources)
                    }
                }

                override fun onShowFileChooser(
                    webView: WebView,
                    filePathCallback: ValueCallback<Array<Uri>>,
                    fileChooserParams: FileChooserParams
                ): Boolean {
                    fileUploadCallback?.onReceiveValue(null)
                    fileUploadCallback = filePathCallback
                    return try {
                        val intent = fileChooserParams.createIntent()
                        fileChooserLauncher.launch(intent)
                        true
                    } catch (_: Exception) {
                        fileUploadCallback = null
                        false
                    }
                }
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView,
                    request: WebResourceRequest
                ): Boolean {
                    val uri = request.url
                    // Разрешаем внутри WebView строго локальный сервер 127.0.0.1:8000
                    val isLocal = uri.scheme == "http" && uri.host == "127.0.0.1" && uri.port == 8000
                    if (isLocal) return false
                    // Любые внешние ссылки уходят в системный браузер без доступа к AndroidBridge
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, uri))
                    } catch (_: Exception) { }
                    return true
                }

                override fun onReceivedError(
                    view: WebView,
                    request: WebResourceRequest,
                    error: WebResourceError
                ) {
                    if (request.isForMainFrame) {
                        view.loadDataWithBaseURL(
                            agentUrl,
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

        lockSubtext = TextView(this).apply {
            text = "Вход защищён биометрией или PIN"
            setTextColor(0xFF8E99AB.toInt())
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(0, 16, 0, 48)
        }

        lockOverlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(0xFF0B0D10.toInt())
            setPadding(64, 64, 64, 64)

            addView(TextView(this@MainActivity).apply {
                text = "Personal Agent"
                setTextColor(0xFFF3F5F8.toInt())
                textSize = 24f
                gravity = Gravity.CENTER
            })
            addView(lockSubtext)
            addView(Button(this@MainActivity).apply {
                text = "Подтвердить вход"
                setBackgroundColor(0xFF3B82F6.toInt())
                setTextColor(Color.WHITE)
                setPadding(44, 30, 44, 30)
                setOnClickListener { promptBiometric() }
            })
        }

        root.addView(webView)
        root.addView(lockOverlay)
        setContentView(root)

        // Системная кнопка Back: сначала закрывает открытые модалки/инспектор в UI
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (!isUnlocked) {
                    finish()
                    return
                }
                webView.evaluateJavascript(
                    "(function(){var m=document.querySelector('.lightbox.open, .modal-backdrop.open'); if(m){m.classList.remove('open'); return 'closed';} return 'none';})()"
                ) { res ->
                    if (res != "\"closed\"") {
                        if (webView.canGoBack()) {
                            webView.goBack()
                        } else {
                            isEnabled = false
                            onBackPressedDispatcher.onBackPressed()
                        }
                    }
                }
            }
        })

        scheduleNightlyWorker()
        promptBiometric()
    }

    override fun onStop() {
        super.onStop()
        if (isUnlocked) {
            backgroundedAtMs = System.currentTimeMillis()
        }
    }

    override fun onStart() {
        super.onStart()
        if (isUnlocked && backgroundedAtMs > 0L && (System.currentTimeMillis() - backgroundedAtMs) > relockTimeoutMs) {
            isUnlocked = false
            webView.visibility = View.INVISIBLE
            lockOverlay.visibility = View.VISIBLE
            promptBiometric()
        }
    }

    private fun promptBiometric() {
        val authenticators = BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL
        val bm = BiometricManager.from(this)
        if (bm.canAuthenticate(authenticators) != BiometricManager.BIOMETRIC_SUCCESS) {
            // Fail-closed: не открываем доступ, если на устройстве не настроена защита экрана
            lockSubtext.text = "Настройте блокировку экрана (отпечаток или PIN) в Android для входа"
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
            .setSubtitle("Подтвердите вход")
            .setAllowedAuthenticators(authenticators)
            .build()

        prompt.authenticate(info)
    }

    private fun unlockApp() {
        val firstLoad = webView.url == null
        isUnlocked = true
        backgroundedAtMs = 0L
        lockOverlay.visibility = View.GONE
        webView.visibility = View.VISIBLE
        syncUsageInBackground()
        if (firstLoad) {
            webView.loadUrl(agentUrl)
        }
    }

    private fun scheduleNightlyWorker() {
        val constraints = Constraints.Builder()
            .setRequiresCharging(true)
            .build()

        val request = PeriodicWorkRequestBuilder<NightlyWorker>(6, TimeUnit.HOURS)
            .setConstraints(constraints)
            .build()

        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            "personal_agent_nightly",
            ExistingPeriodicWorkPolicy.UPDATE,
            request
        )
    }

    private fun syncUsageInBackground() {
        thread {
            UsageCollector.collectAndPush(applicationContext, days = 30)
        }
    }

    private fun uploadMultipartAudio(endpoint: String, audioFile: File, title: String, durationSec: Int): String {
        val boundary = "----AgentVoiceBoundary" + System.currentTimeMillis()
        return try {
            val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 10000
                readTimeout = 180000
                doOutput = true
                setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            }
            DataOutputStream(conn.outputStream).use { out ->
                if (title.isNotEmpty()) {
                    out.writeBytes("--$boundary\r\nContent-Disposition: form-data; name=\"title\"\r\n\r\n")
                    out.write(title.toByteArray(Charsets.UTF_8))
                    out.writeBytes("\r\n")
                }
                if (durationSec > 0) {
                    out.writeBytes("--$boundary\r\nContent-Disposition: form-data; name=\"duration_sec\"\r\n\r\n$durationSec\r\n")
                }
                out.writeBytes("--$boundary\r\nContent-Disposition: form-data; name=\"audio\"; filename=\"voice.m4a\"\r\nContent-Type: audio/mp4\r\n\r\n")
                out.write(audioFile.readBytes())
                out.writeBytes("\r\n--$boundary--\r\n")
                out.flush()
            }
            val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader()?.readText() ?: "{\"ok\":false,\"error\":\"Пустой ответ сервера\"}"
            conn.disconnect()
            body
        } catch (e: Exception) {
            JSONObject().put("ok", false).put("error", "Ошибка отправки аудио: ${e.message}").toString()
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
            button { background:#3B82F6; color:#fff; border:none; border-radius:14px; padding:14px 20px; font-size:15px; font-weight:600; width:100%; margin-top:16px; min-height:44px; }
            .muted { color:#8E99AB; font-size:14px; line-height:1.5; }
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
            if (!pkgRegex.matches(packageName)) return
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
            if (!pkgRegex.matches(packageName)) return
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
            if (!path.startsWith("/storage/emulated/0/") && !path.startsWith("/sdcard/")) return
            MediaScannerConnection.scanFile(applicationContext, arrayOf(path), null, null)
        }

        @JavascriptInterface
        fun syncNow() {
            syncUsageInBackground()
        }

        @JavascriptInterface
        fun startNativeAudioRec(contextName: String): Boolean {
            if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                runOnUiThread {
                    ActivityCompat.requestPermissions(this@MainActivity, arrayOf(Manifest.permission.RECORD_AUDIO), 1001)
                }
                return false
            }
            return try {
                val outFile = File(cacheDir, "agent_voice_rec.m4a")
                if (outFile.exists()) outFile.delete()
                val rec = MediaRecorder(this@MainActivity).apply {
                    setAudioSource(MediaRecorder.AudioSource.MIC)
                    setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                    setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                    setAudioSamplingRate(16000)
                    setAudioEncodingBitRate(64000)
                    setOutputFile(outFile.absolutePath)
                    prepare()
                    start()
                }
                nativeRecorder = rec
                nativeRecFile = outFile
                true
            } catch (_: Exception) {
                false
            }
        }

        @JavascriptInterface
        fun stopNativeAudioRec(contextName: String, send: Boolean, title: String, durationSec: Int) {
            val rec = nativeRecorder
            val file = nativeRecFile
            nativeRecorder = null
            nativeRecFile = null
            try {
                rec?.stop()
            } catch (_: Exception) {
            } finally {
                try { rec?.release() } catch (_: Exception) {}
            }
            if (!send || file == null || !file.exists()) {
                file?.delete()
                return
            }
            thread {
                val endpoint = if (contextName == "meeting") "$agentUrl/api/meetings" else "$agentUrl/api/voice/transcribe"
                val respJson = uploadMultipartAudio(endpoint, file, title, durationSec)
                file.delete()
                val jsArg = JSONObject.quote(respJson)
                val ctxArg = JSONObject.quote(contextName)
                webView.post {
                    webView.evaluateJavascript("window.onNativeAudioDone && window.onNativeAudioDone($ctxArg, $jsArg);", null)
                }
            }
        }

        @JavascriptInterface
        fun startVoiceInput() {
            runOnUiThread {
                try {
                    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU")
                        putExtra(RecognizerIntent.EXTRA_PROMPT, "Говори Джарвису...")
                    }
                    voiceLauncher.launch(intent)
                } catch (_: Exception) {
                    Toast.makeText(applicationContext, "Голосовой ввод не установлен на устройстве", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}
