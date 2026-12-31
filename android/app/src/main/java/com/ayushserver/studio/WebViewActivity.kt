package com.ayushserver.studio

import android.annotation.SuppressLint
import android.content.ContentValues
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.View
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.ayushserver.studio.databinding.ActivityWebviewBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

class WebViewActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_URL = "target_url"
        const val EXTRA_TITLE = "target_title"
    }

    private lateinit var binding: ActivityWebviewBinding
    private var fileChooserCallback: ValueCallback<Array<Uri>>? = null
    private var customFullscreenView: View? = null
    private var customFullscreenCallback: WebChromeClient.CustomViewCallback? = null

    private val filePickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        val cb = fileChooserCallback
        fileChooserCallback = null
        if (cb != null) {
            cb.onReceiveValue(if (uris.isNullOrEmpty()) null else uris.toTypedArray())
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityWebviewBinding.inflate(layoutInflater)
        setContentView(binding.root)
        LiveStyle.screen(binding.root,"WebViewScreen")

        val prefs = ServerPreferences(this)
        val serverUrl = intent.getStringExtra(EXTRA_URL)?.takeIf { it.isNotBlank() } ?: prefs.getLocalServerUrl()
        val initialTitle = intent.getStringExtra(EXTRA_TITLE)?.takeIf { it.isNotBlank() } ?: "AyushServer Studio"
        binding.txtWebTitle.text = initialTitle
        binding.webView.setBackgroundColor(ContextCompat.getColor(this, R.color.bg_primary))

        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(binding.webView, true)
        }

        binding.webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            cacheMode = WebSettings.LOAD_DEFAULT
            allowFileAccess = false
            allowContentAccess = true
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            useWideViewPort = true
            loadWithOverviewMode = true
        }

        binding.webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val url = request?.url ?: return false
                val host = url.host ?: ""
                if (host == "127.0.0.1" || host == "localhost") {
                    return false
                }
                return false
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                CookieManager.getInstance().flush()
                binding.txtWebTitle.text = view?.title?.ifBlank { "AyushServer Studio" } ?: "AyushServer Studio"
            }
        }

        binding.webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                binding.webProgressBar.visibility = if (newProgress in 1..99) View.VISIBLE else View.GONE
                binding.webProgressBar.progress = newProgress
            }

            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                if (view == null) return
                if (customFullscreenView != null) {
                    callback?.onCustomViewHidden()
                    return
                }
                customFullscreenView = view
                customFullscreenCallback = callback
                binding.fullscreenContainer.removeAllViews()
                binding.fullscreenContainer.addView(view)
                binding.fullscreenContainer.visibility = View.VISIBLE
                binding.webNormalContainer.visibility = View.GONE
            }

            override fun onHideCustomView() {
                val fsView = customFullscreenView ?: return
                binding.fullscreenContainer.removeView(fsView)
                binding.fullscreenContainer.visibility = View.GONE
                binding.webNormalContainer.visibility = View.VISIBLE
                customFullscreenView = null
                customFullscreenCallback?.onCustomViewHidden()
                customFullscreenCallback = null
            }

            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                fileChooserCallback?.onReceiveValue(null)
                fileChooserCallback = filePathCallback
                val mimeTypes = fileChooserParams?.acceptTypes
                    ?.filter { it.isNotBlank() }
                    ?.toTypedArray()
                    ?.takeIf { it.isNotEmpty() }
                    ?: arrayOf("*/*")
                filePickerLauncher.launch(mimeTypes)
                return true
            }
        }

        binding.webView.setDownloadListener { url, userAgent, contentDisposition, mimetype, _ ->
            downloadFileFromLocalServer(url, userAgent, contentDisposition, mimetype)
        }

        binding.btnWebBack.setOnClickListener { finish() }
        binding.btnWebReload.setOnClickListener { binding.webView.reload() }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (customFullscreenView != null) {
                    customFullscreenCallback?.onCustomViewHidden()
                    return
                }
                if (binding.webView.canGoBack()) {
                    binding.webView.goBack()
                } else {
                    finish()
                }
            }
        })

        binding.webView.loadUrl(serverUrl)
    }

    private fun downloadFileFromLocalServer(
        urlStr: String,
        userAgent: String?,
        contentDisposition: String?,
        mimetype: String?
    ) {
        val fileName = URLUtil.guessFileName(urlStr, contentDisposition, mimetype)
            .replace(Regex("[/\\\\]"), "_")
        Toast.makeText(this, "Downloading $fileName...", Toast.LENGTH_SHORT).show()

        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 15_000
                        readTimeout = 60_000
                        val cookies = CookieManager.getInstance().getCookie(urlStr)
                        if (!cookies.isNullOrBlank()) {
                            setRequestProperty("Cookie", cookies)
                        }
                        if (!userAgent.isNullOrBlank()) {
                            setRequestProperty("User-Agent", userAgent)
                        }
                    }
                    try {
                        val code = conn.responseCode
                        if (code !in 200..299) {
                            throw IllegalStateException("HTTP $code")
                        }

                        val mime = conn.contentType?.substringBefore(';')?.trim()
                            ?: mimetype
                            ?: "application/octet-stream"

                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            val values = ContentValues().apply {
                                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                                put(MediaStore.Downloads.MIME_TYPE, mime)
                                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/AyushServer")
                                put(MediaStore.Downloads.IS_PENDING, 1)
                            }
                            val resolver = contentResolver
                            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                                ?: throw IllegalStateException("Failed to create Downloads entry")
                            try {
                                val outStream = resolver.openOutputStream(uri)
                                    ?: throw IllegalStateException("Cannot write to Downloads entry")
                                outStream.use { out ->
                                    conn.inputStream.use { inp -> inp.copyTo(out, 64 * 1024) }
                                }
                                values.clear()
                                values.put(MediaStore.Downloads.IS_PENDING, 0)
                                resolver.update(uri, values, null, null)
                            } catch (t: Throwable) {
                                try { resolver.delete(uri, null, null) } catch (_: Exception) {}
                                throw t
                            }
                        } else {
                            @Suppress("DEPRECATION")
                            val dir = File(
                                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                                "AyushServer"
                            ).apply { mkdirs() }
                            val outFile = File(dir, fileName)
                            val tmpFile = File(dir, "$fileName.part")
                            try {
                                FileOutputStream(tmpFile).use { out ->
                                    conn.inputStream.use { inp -> inp.copyTo(out, 64 * 1024) }
                                }
                                if (!tmpFile.renameTo(outFile)) {
                                    tmpFile.copyTo(outFile, overwrite = true)
                                    tmpFile.delete()
                                }
                            } catch (t: Throwable) {
                                tmpFile.delete()
                                throw t
                            }
                        }
                    } finally {
                        conn.disconnect()
                    }
                    null
                } catch (e: Exception) {
                    e.message ?: "Download failed"
                }
            }

            if (result == null) {
                Toast.makeText(this@WebViewActivity, "Saved to Downloads/AyushServer/$fileName", Toast.LENGTH_LONG).show()
            } else {
                Toast.makeText(this@WebViewActivity, "Download error: $result", Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        binding.webView.onResume()
    }

    override fun onPause() {
        binding.webView.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        fileChooserCallback?.onReceiveValue(null)
        fileChooserCallback = null
        binding.webView.stopLoading()
        binding.webView.destroy()
        super.onDestroy()
    }
}
