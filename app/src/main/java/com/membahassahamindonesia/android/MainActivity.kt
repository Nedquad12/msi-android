package com.membahassahamindonesia.android

import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.SystemClock
import android.util.Base64
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.view.WindowCompat
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Wrapper WebView resmi dan terbuka untuk Membahas Saham Indonesia (Android).
 *
 * Prinsip keamanan & transparansi:
 * - Hanya meminta 1 izin Android: INTERNET.
 * - Hanya memuat halaman HTTPS dari domain membahassahamindonesia.com dan subdomainnya.
 * - Tautan eksternal (Telegram, WhatsApp, dll.) dibuka di browser/aplikasi bawaan perangkat.
 * - Login Google menggunakan Chrome Custom Tabs + PKCE (msi-app://auth?code=...).
 * - Tidak ada pelacakan, tidak ada baca SMS/OTP, dan tidak ada kode tersembunyi.
 */
class MainActivity : AppCompatActivity() {

    companion object {
        private const val SITE_DOMAIN = "membahassahamindonesia.com"
        private const val APP_SCHEME = "msi-app"
        private const val VIP_HOME = "https://vip.membahassahamindonesia.com/login?app=1"
        private const val LOGIN_TIMEOUT_MS = 10 * 60 * 1000L
        private val EXTERNAL_SCHEMES = setOf("https", "http", "mailto", "tg")
    }

    private lateinit var swipeRefresh: SwipeRefreshLayout
    private lateinit var webView: WebView

    private var pendingVerifier: String? = null
    private var pendingOrigin: String? = null
    private var pendingStartedAt: Long = 0L

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        WindowCompat.setDecorFitsSystemWindows(window, true)
        window.statusBarColor = Color.parseColor("#0B111D")

        swipeRefresh = SwipeRefreshLayout(this).apply {
            setColorSchemeColors(Color.parseColor("#3B82F6"))
            setProgressBackgroundColorSchemeColor(Color.parseColor("#0F172A"))
        }

        webView = WebView(this).apply {
            setBackgroundColor(Color.parseColor("#0B111D"))
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                useWideViewPort = true
                loadWithOverviewMode = true
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                allowFileAccess = false
                allowContentAccess = false
                setSupportMultipleWindows(false)
                javaScriptCanOpenWindowsAutomatically = false
            }

            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)

            webChromeClient = WebChromeClient()
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView,
                    request: WebResourceRequest
                ): Boolean {
                    val uri = request.url ?: return false
                    return handleNavigation(uri)
                }

                override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                    swipeRefresh.isRefreshing = true
                }

                override fun onPageFinished(view: WebView, url: String?) {
                    swipeRefresh.isRefreshing = false
                    CookieManager.getInstance().flush()
                    view.evaluateJavascript("window.__MSI_ANDROID__ = true;", null)
                }
            }

            setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
                handleDownload(url, userAgent, contentDisposition, mimeType)
            }
        }

        // Hanya aktifkan pull-to-refresh saat posisi scroll paling atas agar tidak bentrok dengan drag chart
        swipeRefresh.setOnChildScrollUpCallback { _, _ -> webView.scrollY > 0 }
        swipeRefresh.setOnRefreshListener { webView.reload() }
        swipeRefresh.addView(webView)
        setContentView(swipeRefresh)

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
        } else if (!handleDeepLink(intent)) {
            webView.loadUrl(VIP_HOME)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleDeepLink(intent)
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
