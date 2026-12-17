package dev.homedroid

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslCertificate
import android.net.http.SslError
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import java.util.concurrent.ConcurrentHashMap

/**
 * A small in-app browser (homedroid5.1 port). The phone's own browser on Android 5 to 7.0 rejects
 * sites whose certificates chain to roots added later (Let's Encrypt's ISRG Root X1 among them),
 * so login pages such as Tailscale's can't be opened. This WebView rechecks only that error
 * against the bundled Mozilla roots ([LegacyTrustCore]) and loads the page when a fresh, fully
 * validated handshake returns the very certificate the WebView saw.
 */
class BrowserActivity : MobileActivity() {
    companion object {
        private const val EXTRA_URL = "url"

        fun open(ctx: Context, url: String) {
            ctx.startActivity(Intent(ctx, BrowserActivity::class.java).putExtra(EXTRA_URL, url))
        }

        /** Hosts whose leaf certificate (DER) passed the recheck, for this process. */
        private val verified = ConcurrentHashMap<String, ByteArray>()
    }

    private lateinit var web: WebView
    private lateinit var address: EditText
    private lateinit var progress: ProgressBar

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Focusable so the address field doesn't take focus (and the keyboard) on its own.
        val root = design.column().apply { setBackgroundColor(design.background); isFocusableInTouchMode = true }
        root.setOnApplyWindowInsetsListener { view, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val edges = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
                view.setPadding(edges.left, edges.top, edges.right, edges.bottom)
            } else {
                @Suppress("DEPRECATION")
                view.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            }
            insets
        }

        val bar = design.row().apply { minimumHeight = design.dp(56); setPadding(design.dp(4), 0, design.dp(4), 0) }
        bar.addView(design.iconButton(Icon.Close, getString(R.string.browser_close)) { finish() })
        val textColor = design.text("").currentTextColor
        address = EditText(this).apply {
            hint = getString(R.string.browser_address)
            contentDescription = getString(R.string.browser_address)
            setSingleLine(true)
            textSize = 15f
            setTextColor(textColor)
            setHintTextColor(design.muted)
            setSelectAllOnFocus(true)
            inputType = android.text.InputType.TYPE_TEXT_VARIATION_URI or android.text.InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_GO
            setOnEditorActionListener { _, action, event ->
                val go = action == EditorInfo.IME_ACTION_GO ||
                    (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
                if (go) navigate(text.toString())
                go
            }
        }
        bar.addView(address, design.lp(0, -2, 1f, start = Space.XS))
        bar.addView(design.iconButton(Icon.Refresh, getString(R.string.browser_reload)) { web.reload() })
        bar.addView(design.iconButton(Icon.OpenExternal, getString(R.string.browser_open_external)) { openExternally() })
        root.addView(bar)

        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
        }
        root.addView(progress, LinearLayout.LayoutParams(-1, design.dp(3)))

        web = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            settings.loadWithOverviewMode = true
            settings.useWideViewPort = true
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
            webViewClient = Client()
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView, newProgress: Int) {
                    this@BrowserActivity.progress.progress = newProgress
                    this@BrowserActivity.progress.visibility = if (newProgress in 1..99) View.VISIBLE else View.GONE
                }
            }
        }
        root.addView(web, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT) { goBack() }
        }

        val start = intent.getStringExtra(EXTRA_URL)?.let(BrowserCore::normalize)
        if (savedInstanceState != null) web.restoreState(savedInstanceState)
        else if (start != null) web.loadUrl(start)
        if (savedInstanceState == null && start == null) address.requestFocus() else root.requestFocus()
    }

    private fun navigate(typed: String) {
        val url = BrowserCore.normalize(typed)
        if (url == null) {
            design.snackbar(getString(R.string.browser_bad_address))
            return
        }
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(address.windowToken, 0)
        address.clearFocus()
        web.loadUrl(url)
    }

    private fun openExternally() {
        val url = web.url ?: BrowserCore.normalize(address.text.toString()) ?: return
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            .onFailure { design.snackbar(getString(R.string.browser_no_app)) }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        web.saveState(outState)
    }

    private fun goBack() {
        if (web.canGoBack()) web.goBack() else finish()
    }

    // API 33+ uses OnBackInvokedDispatcher (registered in onCreate); this covers older versions.
    @android.annotation.SuppressLint("GestureBackNavigation")
    @Deprecated("Legacy back callback below API 33")
    override fun onBackPressed() { goBack() }

    override fun onDestroy() {
        web.destroy()
        super.onDestroy()
    }

    private inner class Client : WebViewClient() {
        override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
            if (!address.hasFocus()) address.setText(url.orEmpty())
        }

        override fun onPageFinished(view: WebView, url: String?) {
            if (!address.hasFocus()) address.setText(url.orEmpty())
        }

        // Only http(s) loads here; other schemes (intent:, mailto:, market:) go to the system.
        @Deprecated("Called instead of the WebResourceRequest overload below API 24")
        override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean = route(url)

        override fun shouldOverrideUrlLoading(view: WebView, request: android.webkit.WebResourceRequest): Boolean =
            route(request.url.toString())

        private fun route(url: String): Boolean {
            val scheme = url.substringBefore(':').lowercase()
            if (scheme == "http" || scheme == "https") return false
            if (scheme == "mailto" || scheme == "tel") runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            return true
        }

        // proceed() only after LegacyTrustCore revalidates the chain and host for this exact leaf.
        @android.annotation.SuppressLint("WebViewClientOnReceivedSslError")
        override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
            val codes = (0..5).filter { error.hasError(it) }.toSet()
            val tls = HomedroidApp.legacyTls
            val uri = runCatching { Uri.parse(error.url) }.getOrNull()
            val host = uri?.host
            val seen = derOf(error.certificate)
            if (tls == null || host == null || !LegacyTrustCore.mayRecheck(codes, Build.VERSION.SDK_INT)) {
                refuse(handler)
                return
            }
            if (LegacyTrustCore.sameLeaf(seen, verified[host])) {
                handler.proceed()
                return
            }
            val port = uri.port.takeIf { it > 0 } ?: 443
            Thread({
                val leaf = runCatching { LegacyTrustCore.verifiedLeaf(tls, host, port) }.getOrNull()
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    if (leaf != null && LegacyTrustCore.sameLeaf(seen, leaf)) {
                        verified[host] = leaf
                        handler.proceed()
                    } else {
                        refuse(handler)
                    }
                }
            }, "browser-tls-check").start()
        }

        private fun refuse(handler: SslErrorHandler) {
            handler.cancel()
            design.snackbar(getString(R.string.browser_cert_error))
        }
    }

    /** The certificate's DER bytes: x509Certificate on API 29+, the saved-state bundle before. */
    private fun derOf(cert: SslCertificate?): ByteArray? {
        cert ?: return null
        if (Build.VERSION.SDK_INT >= 29) return runCatching { cert.x509Certificate?.encoded }.getOrNull()
        return SslCertificate.saveState(cert).getByteArray("x509-certificate")
    }
}
