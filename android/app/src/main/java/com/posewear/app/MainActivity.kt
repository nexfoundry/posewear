package com.posewear.app

import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import java.io.File

private val SplashBg = Color(0xFF111111)

class MainActivity : ComponentActivity() {

    private var webView: WebView? = null
    private var rootLayout: SwipeRefreshLayout? = null

    private fun isNight(context: Context): Boolean =
        (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    private fun bandColor(context: Context): Int =
        if (isNight(context)) 0xFF111111.toInt() else 0xFFFFFFFF.toInt()

    private fun applySystemBarAppearance() {
        val night = isNight(this)
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.isAppearanceLightStatusBars = !night
        controller.isAppearanceLightNavigationBars = !night
        rootLayout?.setBackgroundColor(bandColor(this))
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applySystemBarAppearance()
    }
    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private var pendingFileParams: WebChromeClient.FileChooserParams? = null
    private var cameraCaptureUri: Uri? = null
    private var pendingLegacyWrite: Triple<String, ByteArray, String>? = null

    private val fileChooserLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            var uris = WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data)
            if (uris == null) {
                cameraCaptureUri?.let { uris = arrayOf(it) }
            }
            filePathCallback?.onReceiveValue(uris)
            filePathCallback = null
            cameraCaptureUri = null
        }

    private val cameraPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            val params = pendingFileParams
            pendingFileParams = null
            if (params != null) openFileChooser(params, withCamera = granted)
        }

    private val storagePermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            val pending = pendingLegacyWrite
            pendingLegacyWrite = null
            if (granted && pending != null) {
                writeLegacyDownload(pending.first, pending.second, pending.third)
            } else if (pending != null) {
                toast("Storage permission needed to save downloads")
            }
        }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val siteUrl = getString(R.string.site_url)
        setContent {
            MaterialTheme {
                PoseWearApp(siteUrl = siteUrl)
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    @Composable
    private fun PoseWearApp(siteUrl: String) {
        var loading by remember { mutableStateOf(true) }
        var failed by remember { mutableStateOf(false) }
        var reloadKey by remember { mutableIntStateOf(0) }
        var canGoBack by remember { mutableStateOf(false) }

        BackHandler(enabled = canGoBack) {
            webView?.goBack()
        }

        Box(modifier = Modifier.fillMaxSize().background(SplashBg)) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { context ->
                    val refresh = SwipeRefreshLayout(context)
                    refresh.setBackgroundColor(bandColor(context))
                    val wv = WebView(context)
                    refresh.addView(wv)

                    // Keep the page clear of the status bar, gesture bar and cutouts:
                    // pad the container, the band behind the bars takes the page color.
                    ViewCompat.setOnApplyWindowInsetsListener(refresh) { v, insets ->
                        val bars = insets.getInsets(
                            WindowInsetsCompat.Type.systemBars() or
                                WindowInsetsCompat.Type.displayCutout()
                        )
                        v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                        insets
                    }

                    wv.settings.apply {
                        javaScriptEnabled = true
                        domStorageEnabled = true
                        loadWithOverviewMode = true
                        useWideViewPort = true
                        // No page-level pinch zoom: with a zoomed visual viewport the site's
                        // fixed-position dropdowns/panels render offset from their anchors.
                        // The site has its own zoom tools inside the image lightbox.
                        setSupportZoom(false)
                        builtInZoomControls = false
                        displayZoomControls = false
                        setSupportMultipleWindows(false)
                    }

                    wv.webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(
                            view: WebView,
                            request: WebResourceRequest
                        ): Boolean {
                            val url = request.url
                            // Everything http(s) stays inside the app, like a browser tab.
                            // Only non-web schemes (tel:, mailto:, intent:, ...) go to the system.
                            return if (url.scheme == "http" || url.scheme == "https") {
                                false
                            } else {
                                runCatching {
                                    context.startActivity(Intent(Intent.ACTION_VIEW, url))
                                }
                                true
                            }
                        }

                        override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                            loading = true
                            failed = false
                        }

                        override fun onPageFinished(view: WebView?, url: String?) {
                            loading = false
                            refresh.isRefreshing = false
                            canGoBack = view?.canGoBack() == true
                        }

                        override fun onReceivedError(
                            view: WebView,
                            request: WebResourceRequest,
                            error: WebResourceError
                        ) {
                            if (request.isForMainFrame) {
                                failed = true
                                loading = false
                                refresh.isRefreshing = false
                            }
                        }
                    }

                    wv.webChromeClient = object : WebChromeClient() {
                        override fun onShowFileChooser(
                            webView: WebView?,
                            filePathCallback: ValueCallback<Array<Uri>>,
                            fileChooserParams: FileChooserParams
                        ): Boolean {
                            this@MainActivity.filePathCallback?.onReceiveValue(null)
                            this@MainActivity.filePathCallback = filePathCallback
                            val wantsCamera =
                                fileChooserParams.acceptTypes.any { it.startsWith("image/") }
                            if (wantsCamera &&
                                ContextCompat.checkSelfPermission(
                                    context,
                                    android.Manifest.permission.CAMERA
                                ) != PackageManager.PERMISSION_GRANTED
                            ) {
                                pendingFileParams = fileChooserParams
                                cameraPermissionLauncher.launch(android.Manifest.permission.CAMERA)
                            } else {
                                openFileChooser(fileChooserParams, withCamera = wantsCamera)
                            }
                            return true
                        }

                        override fun onPermissionRequest(request: PermissionRequest) {
                            // The site is the app: grant in-page camera/mic (AI try-on) requests.
                            val wanted = request.resources.filter {
                                it == PermissionRequest.RESOURCE_VIDEO_CAPTURE ||
                                    it == PermissionRequest.RESOURCE_AUDIO_CAPTURE
                            }.toTypedArray()
                            if (wanted.isNotEmpty()) {
                                request.grant(wanted)
                            } else {
                                request.deny()
                            }
                        }
                    }

                    wv.setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
                        handleDownload(context, url, userAgent, contentDisposition, mimeType)
                    }

                    // Long-press an image to save it, like a browser.
                    wv.setOnLongClickListener {
                        val hit = wv.hitTestResult
                        val imageUrl = when (hit.type) {
                            WebView.HitTestResult.IMAGE_TYPE,
                            WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> hit.extra
                            else -> null
                        }
                        if (imageUrl != null && (imageUrl.startsWith("http://") || imageUrl.startsWith("https://"))) {
                            handleDownload(context, imageUrl, null, null, null)
                            true
                        } else {
                            false
                        }
                    }

                    wv.addJavascriptInterface(object {
                        @JavascriptInterface
                        fun saveBase64(base64: String, filename: String, mime: String) {
                            runCatching {
                                val bytes = Base64.decode(base64, Base64.DEFAULT)
                                saveDownload(context, filename, bytes, mime)
                            }.onFailure {
                                runOnUiThread { toast("Download failed") }
                            }
                        }

                        @JavascriptInterface
                        fun saveError(message: String) {
                            runOnUiThread { toast("Download failed") }
                        }
                    }, "PoseWearDownloader")

                    refresh.setOnRefreshListener { wv.reload() }

                    webView = wv
                    rootLayout = refresh
                    applySystemBarAppearance()
                    wv.loadUrl(siteUrl)
                    refresh
                },
                update = {
                    if (reloadKey > 0) {
                        webView?.loadUrl(siteUrl)
                        reloadKey = 0
                    }
                }
            )

            if (failed) {
                ErrorScreen(onRetry = { reloadKey++ })
            } else if (loading) {
                SplashScreen()
            }
        }
    }

    private fun openFileChooser(
        params: WebChromeClient.FileChooserParams,
        withCamera: Boolean
    ) {
        val contentIntent = runCatching { params.createIntent() }.getOrNull() ?: return
        if (withCamera) {
            val captureFile = File(File(cacheDir, "camera").apply { mkdirs() }, "capture_${System.currentTimeMillis()}.jpg")
            val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", captureFile)
            cameraCaptureUri = uri
            val captureIntent = Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
                putExtra(MediaStore.EXTRA_OUTPUT, uri)
                addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent(Intent.ACTION_CHOOSER).apply {
                putExtra(Intent.EXTRA_INTENT, contentIntent)
                putExtra(Intent.EXTRA_INITIAL_INTENTS, arrayOf(captureIntent))
            }
            fileChooserLauncher.launch(chooser)
        } else {
            fileChooserLauncher.launch(contentIntent)
        }
    }

    private fun handleDownload(
        context: Context,
        url: String,
        userAgent: String?,
        contentDisposition: String?,
        mimeType: String?
    ) {
        when {
            url.startsWith("http://") || url.startsWith("https://") -> {
                val filename = URLUtil.guessFileName(url, contentDisposition, mimeType)
                runCatching {
                    val request = DownloadManager.Request(Uri.parse(url)).apply {
                        setMimeType(mimeType)
                        addRequestHeader("User-Agent", userAgent ?: "")
                        CookieManager.getInstance().getCookie(url)?.let {
                            addRequestHeader("Cookie", it)
                        }
                        setTitle(filename)
                        setNotificationVisibility(
                            DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
                        )
                        setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, filename)
                    }
                    (context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager).enqueue(request)
                    toast("Downloading $filename")
                }.onFailure {
                    toast("Download failed")
                }
            }
            url.startsWith("blob:") -> {
                val filename = URLUtil.guessFileName(url, contentDisposition, mimeType)
                    .replace("downloadfile.bin", "posewear-${System.currentTimeMillis()}")
                val safeUrl = url.replace("'", "\\'")
                val safeName = filename.replace("'", "")
                val js = """
                    (function() {
                      fetch('$safeUrl').then(function(r) { return r.blob(); }).then(function(b) {
                        var fr = new FileReader();
                        fr.onloadend = function() {
                          var base64 = fr.result.split(',')[1];
                          PoseWearDownloader.saveBase64(base64, '$safeName', b.type || 'application/octet-stream');
                        };
                        fr.readAsDataURL(b);
                      }).catch(function(e) { PoseWearDownloader.saveError(String(e)); });
                    })();
                """.trimIndent()
                webView?.evaluateJavascript(js, null)
                toast("Preparing download…")
            }
            else -> toast("This download type is not supported")
        }
    }

    private fun saveDownload(context: Context, filename: String, bytes: ByteArray, mime: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, filename)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/PoseWear")
            }
            val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            if (uri != null) {
                context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                runOnUiThread { toast("Saved to Downloads/$filename") }
            } else {
                runOnUiThread { toast("Download failed") }
            }
        } else if (
            ContextCompat.checkSelfPermission(context, android.Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            writeLegacyDownload(filename, bytes, mime)
        } else {
            pendingLegacyWrite = Triple(filename, bytes, mime)
            storagePermissionLauncher.launch(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
    }

    private fun writeLegacyDownload(filename: String, bytes: ByteArray, mime: String) {
        runCatching {
            val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            File(dir, filename).writeBytes(bytes)
            runOnUiThread { toast("Saved to Downloads/$filename") }
        }.onFailure {
            runOnUiThread { toast("Download failed") }
        }
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
}

@Composable
fun SplashScreen() {
    Box(
        modifier = Modifier.fillMaxSize().background(SplashBg),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Image(
                painter = painterResource(id = R.drawable.ic_splash_logo),
                contentDescription = null,
                modifier = Modifier.size(96.dp)
            )
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = stringResource(id = R.string.app_name),
                style = MaterialTheme.typography.headlineSmall,
                color = Color.White
            )
        }
    }
}

@Composable
fun ErrorScreen(onRetry: () -> Unit) {
    Box(
        modifier = Modifier.fillMaxSize().background(SplashBg),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                text = stringResource(id = R.string.error_title),
                style = MaterialTheme.typography.headlineSmall,
                color = Color.White
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = stringResource(id = R.string.error_body),
                style = MaterialTheme.typography.bodyMedium,
                color = Color(0xFFB0B0B0),
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(24.dp))
            Button(onClick = onRetry) {
                Text(text = stringResource(id = R.string.retry))
            }
        }
    }
}
