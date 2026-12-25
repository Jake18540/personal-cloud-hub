package online.liukoushuiblog.hub.ui.blog

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import online.liukoushuiblog.hub.core.util.DownloadHelper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.launch
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import online.liukoushuiblog.hub.core.common.AppConfig
import online.liukoushuiblog.hub.core.datastore.TokenManager
import online.liukoushuiblog.hub.core.security.HubAuthEvent
import org.json.JSONObject
import java.net.URI

/**
 * 解析 Halo 控制台基址：优先沿用用户在设置页保存的自定义VanBlog地址，缺失时回落默认域名（W4 修复）。
 */
internal fun resolveBlogConsoleBaseUrl(configuredBlogUrl: String?): String {
    val trimmed = configuredBlogUrl?.trim()?.takeIf { it.isNotBlank() }
    return (trimmed ?: AppConfig.DEFAULT_BLOG_BASE_URL).removeSuffix("/")
}

/**
 * 校验 WebView 导航域名是否属于已配置VanBlog主机或其子域/自有基础设施主机（W4 修复）。
 */
internal fun isAllowedConsoleHost(requestUrl: String, configuredBlogUrl: String?): Boolean {
    val host = try {
        URI(requestUrl).host?.lowercase()
    } catch (_: Exception) {
        null
    } ?: return false
    if (host.isBlank()) return false

    val configuredHost = try {
        configuredBlogUrl?.trim()?.takeIf { it.isNotBlank() }?.let { URI(it).host?.lowercase() }
    } catch (_: Exception) {
        null
    }
    if (!configuredHost.isNullOrBlank() && (host == configuredHost || host.endsWith(".$configuredHost"))) {
        return true
    }

    return host == "example.com" ||
        host.endsWith(".example.com") ||
        host == "legacy.example.com" ||
        host.endsWith(".legacy.example.com") ||
        host == "203.0.113.10" ||
        host == "127.0.0.1" ||
        host == "localhost"
}

internal enum class VanBlogLoginPageAction {
    NONE,
    INJECT_TOKEN_ONCE,
    EXPIRE_AND_PROMPT
}

internal fun decideVanBlogLoginPageAction(
    url: String?,
    vanblogToken: String,
    autoAuthRetryCount: Int
): VanBlogLoginPageAction {
    if (url?.contains("/user/login") != true || vanblogToken.isBlank()) {
        return VanBlogLoginPageAction.NONE
    }
    return if (autoAuthRetryCount < 1) {
        VanBlogLoginPageAction.INJECT_TOKEN_ONCE
    } else {
        VanBlogLoginPageAction.EXPIRE_AND_PROMPT
    }
}

internal fun buildVanBlogBootstrapHtml(startUrl: String, vanblogToken: String): String {
    val quotedToken = JSONObject.quote(vanblogToken)
    val quotedUrl = JSONObject.quote(startUrl)
    return """
        <!DOCTYPE html><html><head><meta charset="utf-8"></head><body>
        <script>
          (function() {
            try { window.localStorage.setItem('token', $quotedToken); } catch (e) {}
            window.location.replace($quotedUrl);
          })();
        </script>
        </body></html>
    """.trimIndent()
}

@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun HaloConsoleScreen(
    initialPath: String = "/admin",
    onBackClick: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var webView: WebView? by remember { mutableStateOf(null) }
    var loadingProgress by remember { mutableIntStateOf(0) }
    var isLoading by remember { mutableStateOf(true) }
    var currentUrl by remember { mutableStateOf("") }

    // 绑定生命周期：前后台切换与离开页面时同步刷新持久化 Cookie 到磁盘
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> webView?.onResume()
                Lifecycle.Event.ON_PAUSE -> {
                    CookieManager.getInstance().flush()
                    webView?.onPause()
                }
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            CookieManager.getInstance().flush()
            lifecycleOwner.lifecycle.removeObserver(observer)
            try {
                webView?.stopLoading()
                webView?.loadUrl("about:blank")
                webView?.clearHistory()
                webView?.destroy()
                webView = null
            } catch (_: Exception) {}
        }
    }

    // 原生系统文件/图片选择器桥接（支持手机直接上传VanBlog插图与附件）
    var fileCallback: ValueCallback<Array<Uri>>? by remember { mutableStateOf(null) }
    val fileChooserLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val results = WebChromeClient.FileChooserParams.parseResult(result.resultCode, result.data)
        fileCallback?.onReceiveValue(results)
        fileCallback = null
    }

    val configuredBlogUrl = remember { TokenManager.instance?.getCachedBlogBaseUrl() }
    var vanblogToken by remember { mutableStateOf(TokenManager.instance?.getCachedVanBlogToken()?.trim().orEmpty()) }
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var expiredNotified by remember { mutableStateOf(false) }
    var autoAuthRetryCount by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        TokenManager.instance?.authEvents?.collect { event ->
            if (event is HubAuthEvent.VanBlogTokenExpired) {
                vanblogToken = ""
                if (!expiredNotified) {
                    expiredNotified = true
                    snackbarHostState.showSnackbar("博客凭据已过期，请重新登录后台")
                }
            }
        }
    }
    val baseUrl = remember(configuredBlogUrl) { resolveBlogConsoleBaseUrl(configuredBlogUrl) }
    val startUrl = remember(baseUrl, initialPath) {
        val path = if (initialPath.startsWith("/")) initialPath else "/$initialPath"
        "$baseUrl$path"
    }

    BackHandler {
        if (webView?.canGoBack() == true) {
            webView?.goBack()
        } else {
            onBackClick()
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text("博客创作与后台") },
                navigationIcon = {
                    IconButton(onClick = {
                        if (webView?.canGoBack() == true) {
                            webView?.goBack()
                        } else {
                            onBackClick()
                        }
                    }) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    IconButton(onClick = { webView?.reload() }) {
                        Icon(Icons.Default.Refresh, contentDescription = "刷新")
                    }
                    IconButton(onClick = {
                        val target = if (currentUrl.isNotBlank()) currentUrl else startUrl
                        val browserIntent = Intent(Intent.ACTION_VIEW, Uri.parse(target))
                        context.startActivity(browserIntent)
                    }) {
                        Icon(Icons.Default.OpenInBrowser, contentDescription = "在外部浏览器打开")
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = innerPadding.calculateTopPadding())
                .navigationBarsPadding()
                .imePadding()
        ) {
            if (isLoading && loadingProgress < 100) {
                LinearProgressIndicator(
                    progress = { loadingProgress / 100f },
                    modifier = Modifier.fillMaxWidth()
                )
            }

            AndroidView(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                factory = { ctx ->
                    WebView(ctx).apply {
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                        isFocusable = true
                        isFocusableInTouchMode = true
                        settings.apply {
                            javaScriptEnabled = true
                            domStorageEnabled = true
                            databaseEnabled = true
                            useWideViewPort = true
                            loadWithOverviewMode = true
                            allowFileAccess = false
                            allowContentAccess = false
                            cacheMode = WebSettings.LOAD_DEFAULT
                            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                            userAgentString = userAgentString + " LiukoushuiHub/1.0"
                            @Suppress("DEPRECATION")
                            setRenderPriority(WebSettings.RenderPriority.HIGH)
                            loadsImagesAutomatically = true
                            blockNetworkImage = false
                        }
                        setLayerType(android.view.View.LAYER_TYPE_HARDWARE, null)

                        // 开启持久化 Cookie 支持，长效保持后台登录态
                        val cookieManager = CookieManager.getInstance()
                        cookieManager.setAcceptCookie(true)
                        cookieManager.setAcceptThirdPartyCookies(this, true)

                        // 关键支持：支持直接下载后台附件库、文件管理中的 App (APK)、PDF、压缩包等各种附件
                        setDownloadListener { downloadUrl, userAgent, contentDisposition, mimetype, _ ->
                            DownloadHelper.download(context, downloadUrl, userAgent, contentDisposition, mimetype)
                        }

                        webViewClient = object : WebViewClient() {
                            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                super.onPageStarted(view, url, favicon)
                                isLoading = true
                                loadingProgress = 0
                                currentUrl = url.orEmpty()
                            }

                            override fun onPageFinished(view: WebView?, url: String?) {
                                super.onPageFinished(view, url)
                                isLoading = false
                                loadingProgress = 100
                                currentUrl = url.orEmpty()
                                CookieManager.getInstance().flush()

                                // 若重定向至 VanBlog Studio 登录页：首次自动注入一次 token；重入仍回到登录页说明凭据已过期，清理并提示用户
                                when (decideVanBlogLoginPageAction(url, vanblogToken, autoAuthRetryCount)) {
                                    VanBlogLoginPageAction.INJECT_TOKEN_ONCE -> {
                                        autoAuthRetryCount += 1
                                        val quotedToken = JSONObject.quote(vanblogToken)
                                        val quotedTarget = JSONObject.quote(startUrl)
                                        val vanblogAutoLoginJs = """
                                            (function() {
                                                try {
                                                    window.localStorage.setItem('token', $quotedToken);
                                                    window.location.replace($quotedTarget);
                                                } catch (e) {}
                                            })()
                                        """.trimIndent()
                                        view?.evaluateJavascript(vanblogAutoLoginJs, null)
                                        return
                                    }
                                    VanBlogLoginPageAction.EXPIRE_AND_PROMPT -> {
                                        view?.evaluateJavascript(
                                            "(function(){try{window.localStorage.removeItem('token');}catch(e){}})()",
                                            null
                                        )
                                        vanblogToken = ""
                                        TokenManager.instance?.clearExpiredVanBlogToken()
                                        if (!expiredNotified) {
                                            expiredNotified = true
                                            scope.launch {
                                                snackbarHostState.showSnackbar("博客凭据已过期，请重新登录后台")
                                            }
                                        }
                                    }
                                    VanBlogLoginPageAction.NONE -> {}
                                }

                                // 若重定向至旧版 Halo 登录页，自动勾选保持会话 (remember-me)
                                if (url?.contains("/login") == true && !url.contains("/user/login")) {
                                    val autoFillJs = """
                                        (function() {
                                            // 关键配置：自动勾选“保持登录会话” (remember-me)，服务端将生成持久有效 Token
                                            var rememberMe = document.getElementById('remember-me') || document.querySelector('input[name="remember-me"]');
                                            if (rememberMe && !rememberMe.checked) {
                                                rememberMe.checked = true;
                                                rememberMe.dispatchEvent(new Event('change', { bubbles: true }));
                                            }
                                        })()
                                    """.trimIndent()
                                    view?.evaluateJavascript(autoFillJs, null)
                                }

                                // 注入移动端编辑器智能光标跟随助手与 Zen 悬浮按钮优化（防遮挡、支持拖拽、键盘智能避让）
                                val editorAssistJs = """
                                    (function() {
                                        if (window.__halo_editor_assist_installed__) return;
                                        window.__halo_editor_assist_installed__ = true;

                                        // 1. 注入针对移动端 Zen 悬浮按钮的样式适配
                                        if (!document.getElementById('hub-zen-style')) {
                                            var style = document.createElement('style');
                                            style.id = 'hub-zen-style';
                                            style.textContent = 
                                                '@media (max-width: 1024px) {' +
                                                '  #ui-zen-btn {' +
                                                '    bottom: 76px !important;' +
                                                '    right: 16px !important;' +
                                                '    padding: 6px 14px !important;' +
                                                '    font-size: 12px !important;' +
                                                '    border-radius: 20px !important;' +
                                                '    opacity: 0.85 !important;' +
                                                '    transform: scale(0.92) !important;' +
                                                '    transform-origin: bottom right !important;' +
                                                '    touch-action: none !important;' +
                                                '    user-select: none !important;' +
                                                '    -webkit-user-select: none !important;' +
                                                '    transition: opacity 0.2s ease, transform 0.2s ease !important;' +
                                                '  }' +
                                                '  #ui-zen-btn:hover, #ui-zen-btn:active {' +
                                                '    opacity: 1 !important;' +
                                                '  }' +
                                                '  .hub-keyboard-active #ui-zen-btn {' +
                                                '    opacity: 0.15 !important;' +
                                                '    pointer-events: none !important;' +
                                                '  }' +
                                                '}';
                                            (document.head || document.documentElement).appendChild(style);
                                        }

                                        // 2. 支持 Zen 悬浮按钮在屏幕上任意拖拽移动，防止阻挡任何操作区域
                                        function bindZenButton() {
                                            var btn = document.getElementById('ui-zen-btn');
                                            if (!btn || btn.__hub_drag_bound__) return;
                                            btn.__hub_drag_bound__ = true;

                                            var startX = 0, startY = 0, startLeft = 0, startTop = 0, hasMoved = false;

                                            btn.addEventListener('touchstart', function(e) {
                                                if (e.touches.length !== 1) return;
                                                var touch = e.touches[0];
                                                var rect = btn.getBoundingClientRect();
                                                startX = touch.clientX;
                                                startY = touch.clientY;
                                                startLeft = rect.left;
                                                startTop = rect.top;
                                                hasMoved = false;
                                            }, { passive: true });

                                            btn.addEventListener('touchmove', function(e) {
                                                if (e.touches.length !== 1) return;
                                                var touch = e.touches[0];
                                                var dx = touch.clientX - startX;
                                                var dy = touch.clientY - startY;
                                                if (!hasMoved && (Math.abs(dx) > 6 || Math.abs(dy) > 6)) {
                                                    hasMoved = true;
                                                }
                                                if (hasMoved) {
                                                    if (e.cancelable) e.preventDefault();
                                                    var newX = startLeft + dx;
                                                    var newY = startTop + dy;
                                                    var maxW = window.innerWidth - btn.offsetWidth;
                                                    var maxH = window.innerHeight - btn.offsetHeight;
                                                    newX = Math.max(8, Math.min(maxW - 8, newX));
                                                    newY = Math.max(8, Math.min(maxH - 8, newY));
                                                    btn.style.setProperty('left', newX + 'px', 'important');
                                                    btn.style.setProperty('top', newY + 'px', 'important');
                                                    btn.style.setProperty('right', 'auto', 'important');
                                                    btn.style.setProperty('bottom', 'auto', 'important');
                                                }
                                            }, { passive: false });

                                            btn.addEventListener('click', function(e) {
                                                if (hasMoved) {
                                                    e.stopImmediatePropagation();
                                                    e.preventDefault();
                                                    hasMoved = false;
                                                }
                                            }, true);
                                        }

                                        if (window.MutationObserver) {
                                            var zenObserver = new MutationObserver(function() {
                                                bindZenButton();
                                            });
                                            zenObserver.observe(document.documentElement, { childList: true, subtree: true });
                                        }
                                        bindZenButton();

                                        // 3. 智能光标跟随与键盘状态监听
                                        function getActiveEditorElement() {
                                            try {
                                                var sel = window.getSelection();
                                                if (sel && sel.rangeCount > 0) {
                                                    var range = sel.getRangeAt(0);
                                                    var node = range.startContainer;
                                                    if (node) {
                                                        var el = (node.nodeType === Node.ELEMENT_NODE) ? node : node.parentElement;
                                                        if (el) return el;
                                                    }
                                                }
                                            } catch (e) {}
                                            var active = document.activeElement;
                                            if (active && (active.isContentEditable || active.tagName === 'INPUT' || active.tagName === 'TEXTAREA')) {
                                                return active;
                                            }
                                            return null;
                                        }

                                        function ensureCursorVisible(center) {
                                            try {
                                                var targetEl = getActiveEditorElement();
                                                if (targetEl && typeof targetEl.scrollIntoView === 'function') {
                                                    targetEl.scrollIntoView({
                                                        block: center ? 'center' : 'nearest',
                                                        behavior: 'auto'
                                                    });
                                                }
                                            } catch (e) {}
                                        }

                                        var resizeTimer = null;
                                        function handleViewportResize() {
                                            if (resizeTimer) clearTimeout(resizeTimer);
                                            resizeTimer = setTimeout(function() {
                                                var vv = window.visualViewport;
                                                var vh = vv ? vv.height : window.innerHeight;
                                                var fullH = window.screen.availHeight || window.innerHeight;
                                                var isKeyboard = vh < fullH * 0.78;

                                                if (isKeyboard) {
                                                    document.documentElement.classList.add('hub-keyboard-active');
                                                    ensureCursorVisible(true);
                                                } else {
                                                    document.documentElement.classList.remove('hub-keyboard-active');
                                                }
                                            }, 120);
                                        }

                                        if (window.visualViewport) {
                                            window.visualViewport.addEventListener('resize', handleViewportResize, { passive: true });
                                        }

                                        document.addEventListener('focusin', function(e) {
                                            var active = e.target;
                                            if (active && (active.isContentEditable || active.tagName === 'INPUT' || active.tagName === 'TEXTAREA')) {
                                                document.documentElement.classList.add('hub-keyboard-active');
                                                setTimeout(function() {
                                                    ensureCursorVisible(true);
                                                }, 250);
                                            }
                                        }, { passive: true });

                                        document.addEventListener('focusout', function() {
                                            setTimeout(function() {
                                                var active = document.activeElement;
                                                if (!active || (!active.isContentEditable && active.tagName !== 'INPUT' && active.tagName !== 'TEXTAREA')) {
                                                    document.documentElement.classList.remove('hub-keyboard-active');
                                                }
                                            }, 200);
                                        }, { passive: true });
                                    })();
                                """.trimIndent()
                                view?.evaluateJavascript(editorAssistJs, null)
                            }

                            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                                val reqUrl = request?.url?.toString() ?: return false
                                return handleConsoleLink(view, reqUrl)
                            }

                            @Suppress("DEPRECATION")
                            override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                                val reqUrl = url ?: return false
                                return handleConsoleLink(view, reqUrl)
                            }

                            private fun handleConsoleLink(view: WebView?, reqUrl: String): Boolean {
                                if (!reqUrl.startsWith("http://") && !reqUrl.startsWith("https://")) {
                                    // 仅放行安全的系统级通用协议，杜绝任意第三方 intent:// 协议被恶意滥用
                                    if (reqUrl.startsWith("tel:") || reqUrl.startsWith("mailto:") || reqUrl.startsWith("sms:")) {
                                        return try {
                                            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(reqUrl)).apply {
                                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                            }
                                            context.startActivity(intent)
                                            true
                                        } catch (_: Exception) {
                                            true
                                        }
                                    }
                                    return true // 阻止不安全的协议
                                }

                                if (DownloadHelper.isDownloadableUrl(reqUrl)) {
                                    DownloadHelper.download(context, reqUrl, view?.settings?.userAgentString)
                                    return true
                                }

                                // SEC-06 / W4: 允许用户已配置的VanBlog域及其子域与自有基础设施主机，外部链接统一拉起系统浏览器
                                val uri = Uri.parse(reqUrl)
                                val isAllowedHost = isAllowedConsoleHost(reqUrl, configuredBlogUrl)

                                if (!isAllowedHost) {
                                    try {
                                        val browserIntent = Intent(Intent.ACTION_VIEW, uri).apply {
                                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        }
                                        context.startActivity(browserIntent)
                                    } catch (_: Exception) {}
                                    return true
                                }

                                return false
                            }
                        }

                        webChromeClient = object : WebChromeClient() {
                            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                loadingProgress = newProgress
                                if (newProgress >= 100) {
                                    isLoading = false
                                }
                            }

                            // 关键适配：支持 Halo 富文本/Markdown 编辑器与附件库调用手机相册与文件管理器
                            override fun onShowFileChooser(
                                webView: WebView?,
                                filePathCallback: ValueCallback<Array<Uri>>?,
                                fileChooserParams: FileChooserParams?
                            ): Boolean {
                                fileCallback?.onReceiveValue(null)
                                fileCallback = filePathCallback
                                val intent = fileChooserParams?.createIntent() ?: Intent(Intent.ACTION_GET_CONTENT).apply {
                                    type = "*/*"
                                    addCategory(Intent.CATEGORY_OPENABLE)
                                }
                                return try {
                                    fileChooserLauncher.launch(intent)
                                    true
                                } catch (e: Exception) {
                                    fileCallback = null
                                    false
                                }
                            }
                        }

                        if (vanblogToken.isNotBlank() && !startUrl.contains("/console")) {
                            loadDataWithBaseURL(
                                startUrl,
                                buildVanBlogBootstrapHtml(startUrl, vanblogToken),
                                "text/html",
                                "utf-8",
                                null
                            )
                        } else {
                            loadUrl(startUrl)
                        }
                        webView = this
                    }
                },
                update = { view ->
                    webView = view
                }
            )
        }
    }
}
