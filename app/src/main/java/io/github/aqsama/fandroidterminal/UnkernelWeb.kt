// SPDX-License-Identifier: GPL-3.0-only
package io.github.aqsama.fandroidterminal

import android.annotation.SuppressLint
import android.content.Context
import android.content.MutableContextWrapper
import android.content.res.AssetManager
import android.view.accessibility.AccessibilityManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.URL

private const val host = "unkernel.fandroid.invalid"
private val files = setOf("index.html", "web.mjs", "core.mjs", "xterm.mjs", "addon-fit.mjs", "xterm.css", "console.css", "console.mjs")
private val phases = setOf("downloads", "active", "sync", "off", "busy", "unsaved", "ended", "error", "unsupported")

/** An origin private to this guest. No file:// URLs, JS interfaces, external navigation or WebView permissions. */
@SuppressLint("SetJavaScriptEnabled")
internal fun unkernelWebView(context: Context, runtime: File, packages: Boolean, phase: (String) -> Unit): WebView {
    val locale = if (context.resources.configuration.locales[0].language == "ar") "ar" else "en"
    val reader = context.getSystemService(AccessibilityManager::class.java)?.isTouchExplorationEnabled == true
    fun toggle(enabled: Boolean) = if (enabled) "on" else "off"
    val flags = "lang=$locale&packages=" + toggle(packages) + "&reader=" + toggle(reader)
    return WebView(MutableContextWrapper(context.applicationContext)).apply {
        setBackgroundColor(0xff101617.toInt())
        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowContentAccess = false
            allowFileAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            cacheMode = WebSettings.LOAD_NO_CACHE
        }
        webViewClient = GuestResources(context.applicationContext.assets, runtime, packages) { phase("crashed") }
        webChromeClient = object : WebChromeClient() {
            override fun onReceivedTitle(view: WebView, title: String?) {
                if (title != null && title in phases) phase(title)
            }
        }
        loadUrl("https://$host/index.html?$flags")
    }
}

private class GuestResources(
    private val assets: AssetManager,
    private val runtime: File,
    private val packages: Boolean,
    private val crashed: () -> Unit,
) : WebViewClient() {
    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true

    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        crashed()
        return true
    }

    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
        val uri = request.url
        val path = uri.encodedPath ?: return deny()
        if (request.method != "GET" || uri.scheme != "https" || uri.encodedAuthority != host ||
            (path != "/index.html" && uri.encodedQuery != null)
        ) return deny()
        val name = path.removePrefix("/")
        return try {
            when {
                name in files -> {
                    val mime = when (name.substringAfterLast('.')) {
                        "html" -> "text/html"
                        "css" -> "text/css"
                        else -> "application/javascript"
                    }
                    serve(mime, assets.open("unkernel/$name"), "UTF-8")
                }
                name == "unkernel.wasm" || name == "alpine.erofs" -> {
                    val image = File(runtime, name)
                    val mime = if (name == "unkernel.wasm") "application/wasm" else "application/octet-stream"
                    serve(mime, image.inputStream(), length = image.length())
                }
                packages -> relay(UnkernelMirror.url(path) ?: return deny())
                else -> deny()
            }
        } catch (_: IOException) {
            deny(502)
        }
    }

    private fun deny(status: Int = 403) = WebResourceResponse(
        "text/plain", "UTF-8", status, "Unavailable", emptyMap(), ByteArrayInputStream(byteArrayOf()),
    )

    private fun serve(mime: String, stream: InputStream, encoding: String? = null, length: Long = -1): WebResourceResponse {
        val headers = mutableMapOf("X-Content-Type-Options" to "nosniff", "Cache-Control" to "no-store")
        if (length >= 0) headers["Content-Length"] = length.toString()
        return WebResourceResponse(mime, encoding, 200, "OK", headers, stream)
    }

    // Never forward WebView headers, credentials, redirect targets or arbitrary guest URLs.
    // Alpine's normal apk signature and index verification still run inside the guest.
    private fun relay(url: URL): WebResourceResponse {
        val limit = 256L * 1024 * 1024
        val conn = UnkernelImage.connect(url)
        try {
            if (conn.responseCode != 200 || conn.contentLengthLong > limit) {
                conn.disconnect()
                return deny(502)
            }
            val stream = object : FilterInputStream(conn.inputStream) {
                var remaining = limit
                private fun used(n: Int) {
                    remaining -= n
                    if (remaining < 0) throw IOException("Package exceeds limit")
                }
                override fun read() = super.read().also { if (it >= 0) used(1) }
                override fun read(b: ByteArray, off: Int, len: Int) = super.read(b, off, len).also { if (it > 0) used(it) }
                override fun close() {
                    try { super.close() } finally { conn.disconnect() }
                }
            }
            return serve("application/octet-stream", stream, length = conn.contentLengthLong)
        } catch (e: Exception) {
            conn.disconnect()
            throw e
        }
    }
}
