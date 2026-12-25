package com.technoplus.store

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Message
import android.provider.Settings
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import android.view.WindowManager
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.google.firebase.messaging.FirebaseMessaging
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var swipeRefresh: SwipeRefreshLayout
    private var pendingInstallFile: File? = null

    companion object {
        const val CHANNEL_DOWNLOADS = "techno_downloads"
        const val CHANNEL_UPDATES = "techno_updates"
        private const val REQ_NOTIF = 1001
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        applyImmersiveFullscreen()

        createNotificationChannels()
        requestNotificationPermission()
        scheduleUpdateChecks()
        try {
            FirebaseMessaging.getInstance().subscribeToTopic("all_users")
        } catch (_: Exception) {
        }

        swipeRefresh = findViewById(R.id.swipeRefresh)
        webView = findViewById(R.id.webView)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            cacheMode = WebSettings.LOAD_DEFAULT
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            setSupportMultipleWindows(true)
            javaScriptCanOpenWindowsAutomatically = true
            userAgentString = "$userAgentString TechnoPlusAPK/${BuildConfig.VERSION_NAME}"
        }

        webView.addJavascriptInterface(TechnoBridge(), "TechnoStore")

        webView.webChromeClient = object : WebChromeClient() {
            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message?
            ): Boolean {
                val hit = view?.hitTestResult
                val url = hit?.extra
                if (!url.isNullOrBlank()) {
                    handleExternalOrPdfUrl(url)
                    return false
                }
                val tempWeb = WebView(this@MainActivity)
                tempWeb.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        v: WebView?,
                        req: WebResourceRequest?
                    ): Boolean {
                        req?.url?.toString()?.let { handleExternalOrPdfUrl(it) }
                        return true
                    }
                }
                val transport = resultMsg?.obj as? WebView.WebViewTransport
                transport?.webView = tempWeb
                resultMsg?.sendToTarget()
                return true
            }
        }

        webView.setDownloadListener { url, _, _, mimeType, _ ->
            if (url.isNullOrBlank()) return@setDownloadListener
            if (url.lowercase().contains(".pdf") || mimeType == "application/pdf") {
                downloadAndOpenPdf(url)
            } else {
                handleExternalOrPdfUrl(url)
            }
        }
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val uri = request?.url ?: return false
                val host = uri.host ?: ""
                val scheme = uri.scheme ?: ""

                if (scheme == "http" || scheme == "https") {
                    val lowerPath = (uri.path ?: "").lowercase()
                    if (lowerPath.endsWith(".pdf")) {
                        downloadAndOpenPdf(uri.toString())
                        return true
                    }
                    if (host == "techno-plus-store-feuz.vercel.app") {
                        return false
                    }
                    // الروابط الخارجية (واتساب، GitHub، إلخ) تفتح برّه المتجر
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, uri))
                    } catch (_: Exception) {
                    }
                    return true
                }

                return try {
                    startActivity(Intent(Intent.ACTION_VIEW, uri))
                    true
                } catch (_: Exception) {
                    true
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                swipeRefresh.isRefreshing = false
            }
        }

        swipeRefresh.setColorSchemeColors(0xFF10B981.toInt())
        swipeRefresh.setProgressBackgroundColorSchemeColor(0xFF1E293B.toInt())
        swipeRefresh.setOnRefreshListener { webView.reload() }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) {
                    webView.goBack()
                } else {
                    finish()
                }
            }
        })

        val targetUrl = resolveLaunchUrl(intent) ?: BuildConfig.STORE_URL
        webView.loadUrl(targetUrl)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val openUrl = resolveLaunchUrl(intent)
        if (!openUrl.isNullOrBlank()) {
            webView.loadUrl(openUrl)
        }
    }

    private fun resolveLaunchUrl(intent: Intent?): String? {
        if (intent == null) return null
        val extraUrl = intent.getStringExtra("open_url")
        if (!extraUrl.isNullOrBlank() && extraUrl.startsWith("https://techno-plus-store-feuz.vercel.app")) {
            return extraUrl
        }
        val dataUri = intent.data
        if (dataUri != null && dataUri.host == "techno-plus-store-feuz.vercel.app") {
            return dataUri.toString()
        }
        return null
    }

    override fun onResume() {
        super.onResume()
        val pending = pendingInstallFile
        if (pending != null && pending.exists()) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || packageManager.canRequestPackageInstalls()) {
                pendingInstallFile = null
                launchInstaller(pending)
            }
        }
    }


    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            applyImmersiveFullscreen()
        }
    }

    private fun applyImmersiveFullscreen() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val dl = NotificationChannel(
                CHANNEL_DOWNLOADS,
                "تحميل التطبيقات",
                NotificationManager.IMPORTANCE_LOW
            )
            val up = NotificationChannel(
                CHANNEL_UPDATES,
                "إشعارات التحديثات",
                NotificationManager.IMPORTANCE_HIGH
            )
            nm.createNotificationChannel(dl)
            nm.createNotificationChannel(up)
        }
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                    REQ_NOTIF
                )
            }
        }
    }

    private fun scheduleUpdateChecks() {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val periodic = PeriodicWorkRequestBuilder<UpdateCheckWorker>(6, TimeUnit.HOURS)
            .setConstraints(constraints)
            .build()

        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            "techno_plus_update_check",
            ExistingPeriodicWorkPolicy.KEEP,
            periodic
        )

        val immediate = OneTimeWorkRequestBuilder<UpdateCheckWorker>()
            .setConstraints(constraints)
            .build()
        WorkManager.getInstance(this).enqueue(immediate)
    }

    private fun launchInstaller(apkFile: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !packageManager.canRequestPackageInstalls()) {
            pendingInstallFile = apkFile
            runOnUiThread {
                Toast.makeText(this, "فعّل خيار السماح بتثبيت التطبيقات ثم ارجع", Toast.LENGTH_LONG).show()
                val intent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:$packageName")
                )
                startActivity(intent)
            }
            return
        }

        val apkUri = FileProvider.getUriForFile(
            this,
            "${applicationContext.packageName}.fileprovider",
            apkFile
        )
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(apkUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(installIntent)
    }

    private fun handleExternalOrPdfUrl(url: String) {
        val uri = Uri.parse(url)
        val lowerPath = (uri.path ?: "").lowercase()
        if (lowerPath.endsWith(".pdf")) {
            downloadAndOpenPdf(url)
            return
        }
        if (uri.host == "techno-plus-store-feuz.vercel.app") {
            webView.loadUrl(url)
            return
        }
        try {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
        } catch (_: Exception) {
        }
    }

    private fun downloadAndOpenPdf(urlStr: String) {
        val rawName = Uri.parse(urlStr).lastPathSegment?.takeIf { it.isNotBlank() } ?: "guide.pdf"
        val safeName = rawName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            .let { if (it.lowercase().endsWith(".pdf")) it else "$it.pdf" }

        runOnUiThread {
            Toast.makeText(this, "جاري تجهيز ملف PDF...", Toast.LENGTH_SHORT).show()
        }

        Thread {
            try {
                var currentUrl = urlStr
                var conn: HttpURLConnection
                var redirects = 0
                while (true) {
                    conn = URL(currentUrl).openConnection() as HttpURLConnection
                    conn.instanceFollowRedirects = false
                    conn.connectTimeout = 20000
                    conn.readTimeout = 30000
                    conn.setRequestProperty("User-Agent", "TechnoPlusStore-Android")
                    val code = conn.responseCode
                    if (code in 300..399 && redirects < 8) {
                        val loc = conn.getHeaderField("Location") ?: break
                        currentUrl = URL(URL(currentUrl), loc).toString()
                        conn.disconnect()
                        redirects++
                    } else {
                        break
                    }
                }
                if (conn.responseCode !in 200..299) {
                    throw RuntimeException("HTTP ${conn.responseCode}")
                }
                val docsDir = File(cacheDir, "docs").apply { mkdirs() }
                val outFile = File(docsDir, safeName)
                conn.inputStream.use { input ->
                    FileOutputStream(outFile).use { output ->
                        input.copyTo(output)
                    }
                }
                conn.disconnect()

                val pdfUri = FileProvider.getUriForFile(
                    this,
                    "${applicationContext.packageName}.fileprovider",
                    outFile
                )
                val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(pdfUri, "application/pdf")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                val chooser = Intent.createChooser(viewIntent, "افتح ملف PDF بواسطة").apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                runOnUiThread {
                    try {
                        startActivity(chooser)
                    } catch (_: Exception) {
                        Toast.makeText(this, "لا يوجد تطبيق لفتح ملفات PDF على جهازك", Toast.LENGTH_LONG).show()
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    Toast.makeText(this, "تعذر فتح ملف PDF: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun downloadApkFile(urlStr: String, fileName: String) {
        val safeName = fileName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            .let { if (it.endsWith(".apk")) it else "$it.apk" }
        val notifId = safeName.hashCode()
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val builder = NotificationCompat.Builder(this, CHANNEL_DOWNLOADS)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("جاري تحميل $safeName")
            .setContentText("0%")
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setProgress(100, 0, true)

        nm.notify(notifId, builder.build())

        Thread {
            try {
                var currentUrl = urlStr
                var conn: HttpURLConnection
                var redirects = 0
                while (true) {
                    conn = URL(currentUrl).openConnection() as HttpURLConnection
                    conn.instanceFollowRedirects = false
                    conn.connectTimeout = 20000
                    conn.readTimeout = 30000
                    conn.setRequestProperty("User-Agent", "TechnoPlusStore-Android")
                    val code = conn.responseCode
                    if (code in 300..399 && redirects < 8) {
                        val loc = conn.getHeaderField("Location") ?: break
                        currentUrl = URL(URL(currentUrl), loc).toString()
                        conn.disconnect()
                        redirects++
                    } else {
                        break
                    }
                }

                if (conn.responseCode !in 200..299) {
                    throw RuntimeException("HTTP ${conn.responseCode}")
                }

                val apkDir = File(cacheDir, "apks").apply { mkdirs() }
                val outFile = File(apkDir, safeName)
                val total = conn.contentLengthLong
                var downloaded = 0L
                var lastPct = -1

                conn.inputStream.use { input ->
                    FileOutputStream(outFile).use { output ->
                        val buffer = ByteArray(16 * 1024)
                        var read: Int
                        while (input.read(buffer).also { read = it } != -1) {
                            output.write(buffer, 0, read)
                            downloaded += read
                            if (total > 0) {
                                val pct = ((downloaded * 100) / total).toInt().coerceIn(0, 100)
                                if (pct != lastPct && pct % 4 == 0) {
                                    lastPct = pct
                                    builder.setProgress(100, pct, false)
                                        .setContentText("$pct%")
                                    nm.notify(notifId, builder.build())
                                }
                            }
                        }
                    }
                }
                conn.disconnect()

                nm.cancel(notifId)
                runOnUiThread {
                    Toast.makeText(this, "اكتمل التحميل — جاري فتح التثبيت", Toast.LENGTH_SHORT).show()
                    launchInstaller(outFile)
                }
            } catch (e: Exception) {
                nm.notify(
                    notifId,
                    NotificationCompat.Builder(this, CHANNEL_DOWNLOADS)
                        .setSmallIcon(R.drawable.ic_launcher)
                        .setContentTitle("فشل تحميل $safeName")
                        .setContentText(e.message ?: "حاول مرة أخرى")
                        .setOngoing(false)
                        .setAutoCancel(true)
                        .build()
                )
                runOnUiThread {
                    Toast.makeText(this, "تعذر التحميل: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    inner class TechnoBridge {
        @JavascriptInterface
        fun getStoreVersion(): String = BuildConfig.VERSION_NAME

        @JavascriptInterface
        fun getStoreVersionCode(): Int = BuildConfig.VERSION_CODE

        @JavascriptInterface
        fun getInstalledVersion(pkg: String?): String {
            if (pkg.isNullOrBlank()) return ""
            return try {
                val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    packageManager.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0))
                } else {
                    @Suppress("DEPRECATION")
                    packageManager.getPackageInfo(pkg, 0)
                }
                info.versionName ?: ""
            } catch (_: Exception) {
                ""
            }
        }

        @JavascriptInterface
        fun isInstalled(pkg: String?): Boolean = getInstalledVersion(pkg).isNotEmpty()

        @JavascriptInterface
        fun openApp(pkg: String?) {
            if (pkg.isNullOrBlank()) return
            val launch = packageManager.getLaunchIntentForPackage(pkg)
            if (launch != null) {
                startActivity(launch)
            } else {
                runOnUiThread {
                    Toast.makeText(this@MainActivity, "تعذر فتح التطبيق", Toast.LENGTH_SHORT).show()
                }
            }
        }

        @JavascriptInterface
        fun shareText(title: String?, text: String?) {
            if (text.isNullOrBlank()) return
            runOnUiThread {
                val sendIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, title ?: "متجر تكنو بلس")
                    putExtra(Intent.EXTRA_TEXT, text)
                }
                val chooser = Intent.createChooser(sendIntent, "مشاركة التطبيق عبر")
                startActivity(chooser)
            }
        }

        @JavascriptInterface
        fun downloadAndInstall(url: String?, fileName: String?, slug: String?, version: String?) {
            if (url.isNullOrBlank()) {
                runOnUiThread {
                    Toast.makeText(this@MainActivity, "رابط التحميل غير متاح", Toast.LENGTH_SHORT).show()
                }
                return
            }
            val finalName = fileName?.takeIf { it.isNotBlank() } ?: "${slug ?: "app"}-${version ?: "1"}.apk"
            downloadApkFile(url, finalName)
        }
    }
}