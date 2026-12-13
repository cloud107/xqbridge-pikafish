package com.local.xqbridge

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import java.net.URLEncoder
import kotlin.random.Random

/**
 * Loads Tencent's official QQ OAuth2 authorization page used by Tiantian Xiangqi Web (`h5login.qqchess.qq.com`)
 * and captures the single-use `code` parameter upon redirect.
 */
class QqAuthActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_OAUTH_CODE = "extra_oauth_code"
        private const val QQ_APP_ID = "100880170"
        private const val REDIRECT_BASE = "https://h5login.qqchess.qq.com/auth/auth.html"
        private const val FINAL_ORIGIN = "https://h5login.qqchess.qq.com"
    }

    private lateinit var webView: WebView
    private var desktopMode = false
    private var codeDelivered = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_qq_auth)

        webView = findViewById(R.id.webAuth)
        findViewById<MaterialButton>(R.id.btnCancelAuth).setOnClickListener {
            setResult(RESULT_CANCELED)
            finish()
        }
        val btnToggleUa = findViewById<MaterialButton>(R.id.btnToggleUa)
        btnToggleUa.setOnClickListener {
            desktopMode = !desktopMode
            btnToggleUa.text = if (desktopMode) "切换手机版" else "切换电脑版"
            applyUserAgent()
            webView.loadUrl(buildQqOAuthUrl())
        }

        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        cm.setAcceptThirdPartyCookies(webView, true)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(false)
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            useWideViewPort = true
            loadWithOverviewMode = true
        }
        applyUserAgent()

        webView.webChromeClient = WebChromeClient()
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val uri = request.url
                val url = uri.toString()

                if (tryExtractCode(uri)) return true

                val scheme = uri.scheme?.lowercase().orEmpty()
                if (scheme != "http" && scheme != "https") {
                    // Allow QQ mobile quick-auth deep links (wtloginmqq://, mqq://, etc.)
                    return try {
                        startActivity(Intent(Intent.ACTION_VIEW, uri))
                        true
                    } catch (_: Throwable) {
                        Toast.makeText(this@QqAuthActivity, "无法唤起 QQ 客户端，请直接输入账号密码或扫码登录", Toast.LENGTH_SHORT).show()
                        true
                    }
                }
                return false
            }

            override fun onPageFinished(view: WebView, url: String?) {
                super.onPageFinished(view, url)
                if (!url.isNullOrBlank()) {
                    tryExtractCode(Uri.parse(url))
                }
            }
        }

        webView.loadUrl(buildQqOAuthUrl())
    }

    private fun applyUserAgent() {
        webView.settings.userAgentString = if (desktopMode) {
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
        } else {
            "Mozilla/5.0 (Linux; Android 14; 23127PN0CC) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
        }
    }

    private fun buildQqOAuthUrl(): String {
        val state = "fromQQ_" + (1..10).map { Random.nextInt(0, 10) }.joinToString("")
        val reqUrlEncoded = URLEncoder.encode(FINAL_ORIGIN, "UTF-8")
        val redirectUri = "$REDIRECT_BASE?requrl=$reqUrlEncoded"
        val redirectEncoded = URLEncoder.encode(redirectUri, "UTF-8")
        return "https://graph.qq.com/oauth2.0/authorize?scope=all&response_type=code" +
            "&client_id=$QQ_APP_ID&state=$state&redirect_uri=$redirectEncoded"
    }

    private fun tryExtractCode(uri: Uri): Boolean {
        if (codeDelivered) return true
        val host = uri.host?.lowercase().orEmpty()
        if (host.endsWith("qqchess.qq.com")) {
            val code = uri.getQueryParameter("code")
            if (!code.isNullOrBlank()) {
                codeDelivered = true
                setResult(RESULT_OK, Intent().putExtra(EXTRA_OAUTH_CODE, code))
                finish()
                return true
            }
        }
        return false
    }

    override fun onDestroy() {
        webView.destroy()
        super.onDestroy()
    }
}
