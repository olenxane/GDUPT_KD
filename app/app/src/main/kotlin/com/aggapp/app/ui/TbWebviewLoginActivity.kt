package com.aggapp.app.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.TextView
import com.aggapp.platform.api.AppLog

/**
 * 淘宝真机 WebView 登录（2026-12-09，替代短信协议登录）。
 *
 * 背景：协议登录（TaobaoLoginClient）ua/umidToken 传空串、写死 Nexus5 UA，
 * 属于"零指纹客户端"。阿里风控 2026-12 起对该类会话的宽限期从天级压缩到秒级：
 * cookie2/unb 真实落地后 mtop 网关即刻回 FAIL_SYS_SESSION_EXPIRED（详见
 * aggapp-debug-20261208 日志：12-03 起每次登录同一秒巡检 EXPIRED，_m_h5_tk 全程为空）。
 * 协议层无解（服务端按环境指纹杀会话，不是签名/cookie 问题），改为在真实 WebView
 * 环境中走官方 H5 登录页：阿里安全 SDK 采集真实设备指纹，会话按正常浏览器用户授信。
 *
 * 流程：
 *   1. 清空 .taobao.com 域残留 Cookie（防旧登录态自证成功/秒退误判），加载官方 H5 登录页；
 *   2. 用户在页内完成手机号+短信验证码（含可能的风控验证），全部在真实渲染环境进行；
 *   3. 轮询 CookieManager：www.taobao.com 下出现 cookie2+unb 即判定登录成功，
 *      合并 m.taobao.com / login.m.taobao.com 两域 Cookie 后一次性回传；
 *   4. UA 用本机 WebView 默认 UA 去掉 "; wv" 标记（伪装移动 Chrome，与 PDD 同款处理），
 *      禁止写死机型 UA——指纹自洽是本次改造的核心目的。
 *
 * 结果约定与 CaptchaActivity 一致：非 null = 登录态 Cookie 头，null = 用户关闭/超时。
 */
class TbWebviewLoginActivity : Activity() {

    private var webViewRef: WebView? = null
    private val handler = Handler(Looper.getMainLooper())
    private var done = false
    private var resultHeader: String? = null
    private var pollDeadline = 0L

    companion object {
        /** 官方 H5 登录页（与手机浏览器访问同一入口，安全 SDK 完整加载） */
        const val LOGIN_URL = "https://login.m.taobao.com/login.htm"

        /** 登录态判定域：cookie2/unb 以该域为准（页面登录完成后跳回主站种下） */
        private const val TAOBAO_HOME = "https://www.taobao.com/"

        /** Cookie 收割域：mtop 直调需要全量 Cookie，三个主要 .taobao.com 子域都取并合并 */
        private val HARVEST_URLS = listOf(
            "https://www.taobao.com/",
            "https://m.taobao.com/",
            "https://login.m.taobao.com/",
        )

        /** 登录等待上限：用户可能在页内过风控/等短信，给足 6 分钟 */
        private const val POLL_TIMEOUT_MS = 6 * 60_000L
        private const val POLL_INTERVAL_MS = 1_200L

        var onResult: ((String?) -> Unit)? = null
    }

    /** www.taobao.com 下 cookie2 与 unb 同时非空 = 登录成功（沿用 detectLoginSuccess 幂等规则） */
    private fun loginCookiePresent(): Boolean {
        val ck = CookieManager.getInstance().getCookie(TAOBAO_HOME) ?: return false
        val hasCookie2 = Regex("(?:^|; )cookie2=[^;]").containsMatchIn(ck)
        val unb = Regex("(?:^|; )unb=([^;]*)").find(ck)?.groupValues?.get(1)
        return hasCookie2 && !unb.isNullOrBlank()
    }

    /** 合并三个子域的 Cookie（后者不覆盖前者同名值——www 域是登录态权威来源） */
    private fun harvestCookies(): String {
        val cm = CookieManager.getInstance()
        val merged = linkedMapOf<String, String>()
        for (url in HARVEST_URLS) {
            cm.getCookie(url)?.split("; ")?.forEach { pair ->
                val eq = pair.indexOf('=')
                if (eq > 0) {
                    val k = pair.substring(0, eq).trim()
                    if (!merged.containsKey(k)) merged[k] = pair.substring(eq + 1).trim()
                }
            }
        }
        return merged.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    private val poll = object : Runnable {
        override fun run() {
            if (done || isFinishing || isDestroyed) return
            if (loginCookiePresent()) {
                val header = harvestCookies()
                AppLog.d("TB", "webview login: cookie2/unb detected, harvested len=${header.length}")
                done = true
                resultHeader = header
                finish()
                return
            }
            if (System.currentTimeMillis() > pollDeadline) {
                AppLog.w("TB", "webview login: poll timeout")
                finish()
                return
            }
            handler.postDelayed(this, POLL_INTERVAL_MS)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dm = resources.displayMetrics
        val dp = dm.density

        val root = android.widget.FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#88000000"))
        }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = 16 * dp
            }
        }
        val header = TextView(this).apply {
            text = "淘宝登录"
            setTextColor(Color.parseColor("#1C1B1F"))
            textSize = 16f
            gravity = Gravity.CENTER
            setPadding((24 * dp).toInt(), (16 * dp).toInt(), (24 * dp).toInt(), (4 * dp).toInt())
        }
        val subtitle = TextView(this).apply {
            text = "在页面中完成手机号短信登录，成功后自动返回"
            setTextColor(Color.parseColor("#5A5A5F"))
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding((24 * dp).toInt(), 0, (24 * dp).toInt(), (8 * dp).toInt())
        }
        val closeBtn = TextView(this).apply {
            text = "关闭"
            setTextColor(Color.parseColor("#5A5A5F"))
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, (10 * dp).toInt())
            setOnClickListener { finish() }
        }

        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)

        val webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            // 本机 WebView 默认 UA 去掉 "; wv" 标记（伪装移动 Chrome，与 PDD 同款）；
            // 不写死机型 UA——真实设备指纹是会话被服务端授信的前提
            settings.userAgentString = settings.userAgentString.replace("; wv", "")
            // 登录页含阿里安全 SDK 跨域 iframe（alicdn/aliyun 域），三方 Cookie 必须放行
            cm.setAcceptThirdPartyCookies(this, true)

            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val u = request.url
                    // 拦下 taobao:// 等 deep link（未安装官方 App 时整页报错）
                    if (u.scheme != "http" && u.scheme != "https") {
                        AppLog.d("TB", "webview login block scheme jump: $u")
                        return true
                    }
                    return false
                }

                override fun onPageFinished(view: WebView, u: String) {
                    AppLog.d("TB", "webview login page finish: ${u.take(120)}")
                    // SPA 登录可能不触发整页跳转，检测以轮询为准；这里补一次即时检查减少等待
                    if (loginCookiePresent()) {
                        handler.removeCallbacks(poll)
                        handler.post(poll)
                    }
                }

                override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                    val desc = "webview login error ${error.errorCode} ${error.description} url=${request.url.toString().take(100)}"
                    if (request.isForMainFrame) AppLog.e("TB", desc) else AppLog.w("TB", desc)
                }

                override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                    AppLog.w("TB", "webview login http ${response.statusCode} url=${request.url.toString().take(100)}")
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onConsoleMessage(msg: android.webkit.ConsoleMessage): Boolean {
                    val level = msg.messageLevel()
                    val text = "webview login console[$level] ${msg.message()?.take(200)}"
                    if (level == android.webkit.ConsoleMessage.MessageLevel.ERROR) {
                        AppLog.e("TB", text)
                    } else {
                        AppLog.d("TB", text)
                    }
                    return true
                }
            }
        }

        // 清淘宝域残留再加载：CookieManager 是 App 级共享存储，removeAllCookies 会把
        // PDD/京东/顺丰的会话一并清掉，绝对不能用；改为逐个域名枚举 taobao 域 Cookie
        // 并覆写为已过期值（Domain=.taobao.com 覆盖各级子域共享的 cookie）。
        // 目的：上次的失效登录态会让页面秒跳"已登录"或让轮询读到旧 cookie2/unb 自证成功。
        run {
            val expired = "; Domain=.taobao.com; Path=/; Expires=Thu, 01 Jan 1970 00:00:00 GMT"
            val names = mutableSetOf<String>()
            for (url in HARVEST_URLS) {
                cm.getCookie(url)?.split("; ")?.forEach { pair ->
                    val eq = pair.indexOf('=')
                    if (eq > 0) names += pair.substring(0, eq).trim()
                }
            }
            for (name in names) {
                for (url in HARVEST_URLS) cm.setCookie(url, "$name=$expired")
            }
            cm.flush()
            AppLog.d("TB", "webview login: expired ${names.size} stale taobao cookies before load")
        }
        webView.loadUrl(LOGIN_URL)
        pollDeadline = System.currentTimeMillis() + POLL_TIMEOUT_MS
        handler.postDelayed(poll, 1_500)

        card.addView(header)
        card.addView(subtitle)
        card.addView(
            webView,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (dm.heightPixels * 0.72f).toInt(),
            ).apply { setMargins((16 * dp).toInt(), 0, (16 * dp).toInt(), 0) },
        )
        card.addView(closeBtn)
        root.addView(
            card,
            android.widget.FrameLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                gravity = Gravity.CENTER
                setMargins((16 * dp).toInt(), 0, (16 * dp).toInt(), 0)
            },
        )
        webViewRef = webView
        setContentView(root)
    }

    override fun finish() {
        if (!done && resultHeader == null) {
            done = true
        }
        onResult?.let { cb -> cb(resultHeader); onResult = null }
        super.finish()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        webViewRef?.let { wv ->
            (wv.parent as? android.view.ViewGroup)?.removeView(wv)
            wv.loadUrl("about:blank")
            wv.destroy()
        }
        webViewRef = null
        onResult = null
        super.onDestroy()
    }
}
