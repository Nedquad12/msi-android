package com.membahassahamindonesia.android

import android.Manifest
import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.SystemClock
import android.util.Base64
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom
import kotlin.concurrent.thread

/**
 * Wrapper WebView resmi dan terbuka untuk Membahas Saham Indonesia (Android).
 *
 * Prinsip keamanan & transparansi:
 * - Hanya meminta izin Android: INTERNET dan POST_NOTIFICATIONS (opsional).
 * - Hanya memuat halaman HTTPS dari domain membahassahamindonesia.com dan subdomainnya.
 * - Tautan eksternal (Telegram, WhatsApp, dll.) dibuka di browser/aplikasi bawaan perangkat.
 * - Login Google menggunakan Chrome Custom Tabs + PKCE (msi-app://auth?code=...).
 * - Notifikasi real-time Signal AI (Entry/TP/CL) & Price Alert lewat FCM + bridge WebView.
 */
class MainActivity : AppCompatActivity() {

    companion object {
        private const val SITE_DOMAIN = "membahassahamindonesia.com"
        private const val APP_SCHEME = "msi-app"
        private const val VIP_HOME = "https://vip.membahassahamindonesia.com/login?app=1"
        private const val UPDATE_META_URL = "https://membahassahamindonesia.com/desktop/android-latest.json"
        private const val DEFAULT_APK_URL = "https://membahassahamindonesia.com/download/android"
        private const val LOGIN_TIMEOUT_MS = 10 * 60 * 1000L
        private val EXTERNAL_SCHEMES = setOf("https", "http", "mailto", "tg")
    }

    private lateinit var webView: WebView

    private var pendingVerifier: String? = null
    private var pendingOrigin: String? = null
    private var pendingStartedAt: Long = 0L

    private val notifPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            MarketAlertWorker.schedule(this)
            NotificationHelper.syncCurrentFcmToken(this)
        }
    }

    private inner class MsiAndroidBridge {
        @JavascriptInterface
        fun notify(title: String?, body: String?, url: String?, channelId: String?, tag: String?) {
            NotificationHelper.show(
                context = applicationContext,
                title = title.orEmpty(),
                body = body.orEmpty(),
                url = url.orEmpty().ifBlank { "/signal" },
                channelId = channelId.orEmpty().ifBlank { NotificationHelper.CHANNEL_SIGNALS },
                tag = tag.orEmpty()
            )
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        WindowCompat.setDecorFitsSystemWindows(window, true)
        window.statusBarColor = Color.parseColor("#0B111D")
        window.navigationBarColor = Color.parseColor("#0B111D")

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#0B111D"))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        // Jaga jarak aman dari status bar, navigation bar, dan keyboard (Android 14/15+)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime()
            )
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        webView = WebView(this).apply {
            setBackgroundColor(Color.parseColor("#0B111D"))
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                useWideViewPort = true
                loadWithOverviewMode = false
                textZoom = 100
                builtInZoomControls = false
                displayZoomControls = false
                mediaPlaybackRequiresUserGesture = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                allowFileAccess = false
                allowContentAccess = false
                setSupportMultipleWindows = false
                javaScriptCanOpenWindowsAutomatically = false
                // Samakan User-Agent dengan Chrome Mobile + penanda MSIAndroid agar tombol Download APK otomatis hilang di dalam aplikasi
                userAgentString = userAgentString.replace("; wv)", ")") + " MSIAndroid"
            }

            val cm = CookieManager.getInstance()
            cm.setAcceptCookie(true)
            cm.setAcceptThirdPartyCookies(this, true)

            addJavascriptInterface(MsiAndroidBridge(), "MSIAndroid")

            webChromeClient = WebChromeClient()
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView,
                    request: WebResourceRequest
                ): Boolean {
                    // Jangan ganggu iframe / sub-frame (mis. video kelas atau widget)
                    if (!request.isForMainFrame) return false
                    val uri = request.url ?: return false
                    return handleNavigation(uri)
                }

                override fun onPageFinished(view: WebView, url: String?) {
                    CookieManager.getInstance().flush()
                    view.evaluateJavascript(
                        "window.__MSI_ANDROID__ = true; try{sessionStorage.setItem('msiDesktopApp','1');}catch(e){} var b=document.getElementById('gxAndroidBtn'); if(b) b.hidden=true;",
                        null
                    )
                    if (url != null && url.startsWith("https://vip.$SITE_DOMAIN")) {
                        NotificationHelper.syncCurrentFcmToken(this@MainActivity)
                    }
                }
            }

            setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
                handleDownload(url, userAgent, contentDisposition, mimeType)
            }
        }

        root.addView(webView)
        setContentView(root)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) {
                    webView.goBack()
                } else {
                    finish()
                }
            }
        })

        if (savedInstanceState != null) {
            webView.restoreState(savedInstanceState)
        } else if (!handleIntentTarget(intent)) {
            webView.loadUrl(VIP_HOME)
        }

        checkForUpdate()
        setupNotifications()
    }

    private fun setupNotifications() {
        NotificationHelper.ensureChannels(this)
        MarketAlertWorker.ensureChannel(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (granted) {
                MarketAlertWorker.schedule(this)
                NotificationHelper.syncCurrentFcmToken(this)
            } else {
                notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        } else {
            MarketAlertWorker.schedule(this)
            NotificationHelper.syncCurrentFcmToken(this)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntentTarget(intent)
    }

    private fun handleIntentTarget(intent: Intent?): Boolean {
        if (handleDeepLink(intent)) return true
        val notifUrl = intent?.getStringExtra(NotificationHelper.EXTRA_OPEN_URL)
            ?: intent?.getStringExtra("url")
        if (!notifUrl.isNullOrBlank()) {
            val resolved = if (notifUrl.startsWith("/")) "https://vip.$SITE_DOMAIN$notifUrl" else notifUrl
            val uri = Uri.parse(resolved)
            if (isMsiUri(uri)) {
                webView.loadUrl(uri.toString())
                return true
            }
        }
        return false
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        webView.saveState(outState)
    }

    override fun onDestroy() {
        webView.destroy()
        super.onDestroy()
    }

    private fun isMsiUri(uri: Uri): Boolean {
        if (!"https".equals(uri.scheme, ignoreCase = true)) return false
        val host = uri.host?.lowercase() ?: return false
        return host == SITE_DOMAIN || host.endsWith(".$SITE_DOMAIN")
    }

    private fun isGoogleLogin(uri: Uri): Boolean {
        return isMsiUri(uri) &&
            uri.path == "/auth/google" &&
            uri.getQueryParameter("app") == null
    }

    private fun handleNavigation(uri: Uri): Boolean {
        if (isGoogleLogin(uri)) {
            startGoogleLogin(uri)
            return true
        }
        if (isMsiUri(uri)) {
            return false // Muat di dalam WebView
        }
        openOutside(uri)
        return true
    }

    private fun openOutside(uri: Uri) {
        val scheme = uri.scheme?.lowercase() ?: return
        if (scheme !in EXTERNAL_SCHEMES) return
        try {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
        } catch (_: Exception) {
            Toast.makeText(this, "Tidak ada aplikasi untuk membuka tautan.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun startGoogleLogin(uri: Uri) {
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        val verifier = Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
        val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.UTF_8))
        val challenge = Base64.encodeToString(digest, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)

        pendingVerifier = verifier
        pendingOrigin = "${uri.scheme}://${uri.authority}"
        pendingStartedAt = SystemClock.elapsedRealtime()

        val target = uri.buildUpon()
            .appendQueryParameter("app", "1")
            .appendQueryParameter("cc", challenge)
            .build()

        try {
            CustomTabsIntent.Builder().build().launchUrl(this, target)
        } catch (_: Exception) {
            openOutside(target)
        }
    }

    private fun handleDeepLink(intent: Intent?): Boolean {
        val uri = intent?.data ?: return false
        if (uri.scheme != APP_SCHEME || uri.host != "auth") return false
        val code = uri.getQueryParameter("code") ?: return false

        val verifier = pendingVerifier
        val origin = pendingOrigin
        val fresh = SystemClock.elapsedRealtime() - pendingStartedAt < LOGIN_TIMEOUT_MS
        pendingVerifier = null
        pendingOrigin = null

        val target = if (verifier != null && origin != null && fresh) {
            Uri.parse("$origin/auth/app").buildUpon()
                .appendQueryParameter("code", code)
                .appendQueryParameter("v", verifier)
                .build()
                .toString()
        } else {
            "https://vip.$SITE_DOMAIN/login?e=app_login"
        }

        webView.loadUrl(target)
        return true
    }

    /**
     * Cek versi terbaru aplikasi Android dari membahassahamindonesia.com/desktop/android-latest.json.
     * Jika tersedia versi lebih baru, tampilkan dialog konfirmasi agar user bisa langsung mengunduh APK baru.
     */
    private fun checkForUpdate() {
        thread(isDaemon = true) {
            try {
                Thread.sleep(3000)
                val conn = (URL(UPDATE_META_URL).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 8000
                    readTimeout = 8000
                    useCaches = false
                    setRequestProperty("Accept", "application/json")
                }
                if (conn.responseCode != 200) {
                    conn.disconnect()
                    return@thread
                }
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                conn.disconnect()

                val json = JSONObject(body)
                val remoteCode = json.optInt("versionCode", 0)
                val remoteVersion = json.optString("version", "").trim()
                val notes = json.optString("notes", "").trim()
                val rawUrl = json.optString("url", DEFAULT_APK_URL).trim()
                val downloadUri = Uri.parse(if (rawUrl.isNotEmpty()) rawUrl else DEFAULT_APK_URL)
                if (!isMsiUri(downloadUri)) return@thread

                if (remoteCode > BuildConfig.VERSION_CODE) {
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        val msg = buildString {
                            append("Versi baru aplikasi MSI")
                            if (remoteVersion.isNotEmpty()) append(" (v$remoteVersion)")
                            append(" sudah tersedia. Versi Anda: v${BuildConfig.VERSION_NAME}.")
                            if (notes.isNotEmpty()) {
                                append("\n\nPembaruan:\n")
                                append(notes)
                            }
                            append("\n\nUnduh dan pasang pembaruan sekarang?")
                        }
                        AlertDialog.Builder(this)
                            .setTitle("Update MSI Tersedia")
                            .setMessage(msg)
                            .setPositiveButton("Update Sekarang") { _, _ ->
                                openOutside(downloadUri)
                            }
                            .setNegativeButton("Nanti", null)
                            .show()
                    }
                }
            } catch (_: Exception) {
                // Abaikan jika offline atau metadata belum tersedia
            }
        }
    }

    private fun handleDownload(
        url: String,
        userAgent: String,
        contentDisposition: String,
        mimeType: String
    ) {
        val uri = Uri.parse(url)
        if (!isMsiUri(uri)) {
            openOutside(uri)
            return
        }
        try {
            val filename = URLUtil.guessFileName(url, contentDisposition, mimeType)
            val request = DownloadManager.Request(uri).apply {
                setMimeType(mimeType)
                addRequestHeader("User-Agent", userAgent)
                val cookies = CookieManager.getInstance().getCookie(url)
                if (!cookies.isNullOrBlank()) addRequestHeader("Cookie", cookies)
                setTitle(filename)
                setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, filename)
            }
            val dm = getSystemService(DOWNLOAD_SERVICE) as DownloadManager
            dm.enqueue(request)
            Toast.makeText(this, "Mengunduh $filename...", Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {
            Toast.makeText(this, "Gagal memulai unduhan.", Toast.LENGTH_SHORT).show()
        }
    }
}
