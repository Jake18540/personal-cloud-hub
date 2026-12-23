package online.liukoushuiblog.hub.ui.blog

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import online.liukoushuiblog.hub.core.util.DownloadHelper
import org.json.JSONArray
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

internal fun resolvePostHttpError(isForMainFrame: Boolean, statusCode: Int): String? {
    return if (isForMainFrame && statusCode >= 400) {
        "文章加载失败 (HTTP $statusCode)"
    } else {
        null
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun PostDetailScreen(
    url: String,
    title: String,
    onBackClick: () -> Unit,
    onEditClick: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentBlogBase = remember {
        online.liukoushuiblog.hub.core.datastore.TokenManager.instance?.getCachedBlogBaseUrl()
            ?: online.liukoushuiblog.hub.core.common.AppConfig.DEFAULT_BLOG_BASE_URL
    }
    val targetUrl = remember(url, currentBlogBase) {
        if (url.isNotBlank()) {
            if (url.startsWith("http://") || url.startsWith("https://")) {
                url
            } else {
                val cleanBase = currentBlogBase.removeSuffix("/")
                val cleanPath = if (url.startsWith("/")) url else "/$url"
                "$cleanBase$cleanPath"
            }
        } else {
            currentBlogBase
        }
    }
    var webView: WebView? by remember { mutableStateOf(null) }
    var loadingProgress by remember { mutableIntStateOf(0) }
    var isLoading by remember { mutableStateOf(true) }
    var hasLoadError by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf("") }

    // 全屏沉浸式图片查看器状态
    var previewImageUrl by remember { mutableStateOf<String?>(null) }
    var previewAllImages by remember { mutableStateOf<List<String>>(emptyList()) }
    var previewInitialIndex by remember { mutableIntStateOf(0) }

    // 绑定页面生命周期：前后台切换时正确唤醒/挂起，离开页面时即刻释放 WebView 与网络资源，杜绝后台死连接与内存泄漏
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

    // 原生返回拦截：
    // 1. 如果大图查看器处于打开状态，优先关闭大图查看器
    // 2. 如果 WebView 内部有多级页面跳转，优先回退上一页
    // 3. 否则回退文章列表
    BackHandler {
        if (previewImageUrl != null) {
            previewImageUrl = null
        } else if (webView?.canGoBack() == true) {
            webView?.goBack()
        } else {
            onBackClick()
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = title.ifBlank { "文章详情" },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                navigationIcon = {
                    IconButton(onClick = {
                        if (previewImageUrl != null) {
                            previewImageUrl = null
                        } else if (webView?.canGoBack() == true) {
                            webView?.goBack()
                        } else {
                            onBackClick()
                        }
                    }) {
                        Icon(
                            Icons.Default.ArrowBack,
                            contentDescription = "返回"
                        )
                    }
                },
                actions = {
                    if (onEditClick != null) {
                        // 在后台编辑此文
                        IconButton(onClick = onEditClick) {
                            Icon(Icons.Default.Edit, contentDescription = "在后台编辑")
                        }
                    }
                    // 分享文章
                    IconButton(onClick = {
                        val sendIntent = Intent().apply {
                            action = Intent.ACTION_SEND
                            putExtra(Intent.EXTRA_TEXT, "$title: $targetUrl")
                            type = "text/plain"
                        }
                        val shareIntent = Intent.createChooser(sendIntent, "分享文章")
                        context.startActivity(shareIntent)
                    }) {
                        Icon(Icons.Default.Share, contentDescription = "分享")
                    }
                    // 在外部浏览器打开（保留逃生通道）
                    IconButton(onClick = {
                        val browserIntent = Intent(Intent.ACTION_VIEW, Uri.parse(targetUrl))
                        context.startActivity(browserIntent)
                    }) {
                        Icon(Icons.Default.OpenInBrowser, contentDescription = "在浏览器打开")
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
            // 加载进度条
            if (isLoading && loadingProgress < 100) {
                LinearProgressIndicator(
                    progress = { loadingProgress / 100f },
                    modifier = Modifier.fillMaxWidth()
                )
            }

            // 内嵌原生 WebView 阅读容器
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    WebView(ctx).apply {
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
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
                            @Suppress("DEPRECATION")
                            setRenderPriority(WebSettings.RenderPriority.HIGH)
                            loadsImagesAutomatically = true
                            blockNetworkImage = false
                            setSupportMultipleWindows(false)
                            javaScriptCanOpenWindowsAutomatically = true
                        }
                        setLayerType(android.view.View.LAYER_TYPE_HARDWARE, null)

                        // 开启持久化 Cookie 支持，与后台共享登录态
                        val cookieManager = CookieManager.getInstance()
                        cookieManager.setAcceptCookie(true)
                        cookieManager.setAcceptThirdPartyCookies(this, true)

                        // 关键支持：支持直接下载文章内的 App (APK)、PDF、压缩包等各种附件与文件
                        setDownloadListener { downloadUrl, userAgent, contentDisposition, mimetype, _ ->
                            DownloadHelper.download(context, downloadUrl, userAgent, contentDisposition, mimetype)
                        }

                        webViewClient = object : WebViewClient() {
                            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                super.onPageStarted(view, url, favicon)
                                isLoading = true
                                loadingProgress = 0
                                hasLoadError = false
                                injectAppCleanStyle(view)
                            }

                            override fun onReceivedError(
                                view: WebView?,
                                request: WebResourceRequest?,
                                error: WebResourceError?
                            ) {
                                super.onReceivedError(view, request, error)
                                if (request?.isForMainFrame == true) {
                                    hasLoadError = true
                                    errorMessage = error?.description?.toString() ?: "页面加载失败"
                                    isLoading = false
                                }
                            }

                            override fun onReceivedHttpError(
                                view: WebView?,
                                request: WebResourceRequest?,
                                errorResponse: WebResourceResponse?
                            ) {
                                super.onReceivedHttpError(view, request, errorResponse)
                                val httpErr = resolvePostHttpError(
                                    isForMainFrame = request?.isForMainFrame == true,
                                    statusCode = errorResponse?.statusCode ?: 200
                                )
                                if (httpErr != null) {
                                    hasLoadError = true
                                    errorMessage = httpErr
                                    isLoading = false
                                }
                            }

                            override fun onPageCommitVisible(view: WebView?, url: String?) {
                                super.onPageCommitVisible(view, url)
                                injectAppCleanStyle(view)
                            }

                            override fun onPageFinished(view: WebView?, url: String?) {
                                super.onPageFinished(view, url)
                                isLoading = false
                                injectAppCleanStyle(view)
                                CookieManager.getInstance().flush()
                            }

                            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                                val reqUrl = request?.url?.toString() ?: return false
                                return handleArticleLink(view, reqUrl)
                            }

                            @Suppress("DEPRECATION")
                            override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                                val reqUrl = url ?: return false
                                return handleArticleLink(view, reqUrl)
                            }

                            private fun handleArticleLink(view: WebView?, reqUrl: String): Boolean {
                                // 拦截非 HTTP(S) 协议（仅放行 tel:, mailto:, sms:）
                                if (!reqUrl.startsWith("http://") && !reqUrl.startsWith("https://")) {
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
                                    return true
                                }

                                // 拦截直接指向可下载文件（如 .apk, .pdf, .zip 等）的链接并交由 DownloadManager 处理
                                if (DownloadHelper.isDownloadableUrl(reqUrl)) {
                                    DownloadHelper.download(context, reqUrl, view?.settings?.userAgentString)
                                    return true
                                }

                                // SEC-06 / 问题 197: 允许已配置VanBlog域及其子域与自有基础设施主机，外部链接拉起系统默认浏览器
                                val uri = Uri.parse(reqUrl)
                                val isAllowedHost = isAllowedConsoleHost(reqUrl, currentBlogBase)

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
                        }

                        // 注入原生 JS 桥接，接收图片点击并呼起全屏图片查看器
                        addJavascriptInterface(
                            object {
                                @JavascriptInterface
                                fun openImage(src: String, allImagesJson: String?, index: Int) {
                                    val list = try {
                                        if (!allImagesJson.isNullOrBlank()) {
                                            val jsonArray = JSONArray(allImagesJson)
                                            (0 until jsonArray.length()).map { jsonArray.getString(it) }
                                        } else emptyList()
                                    } catch (_: Exception) {
                                        emptyList()
                                    }
                                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                                        previewImageUrl = src
                                        previewAllImages = if (list.isNotEmpty()) list else listOf(src)
                                        previewInitialIndex = if (index >= 0) index else 0
                                    }
                                }
                            },
                            "HubImageBridge"
                        )

                        loadUrl(targetUrl)
                        webView = this
                    }
                },
                update = { view ->
                    webView = view
                }
            )

            if (hasLoadError) {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(24.dp)
                        .align(Alignment.Center),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.9f)
                    )
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Warning,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(48.dp)
                        )
                        Text(
                            text = "文章加载失败",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                        Text(
                            text = if (errorMessage.isNotBlank()) errorMessage else "网络异常或离线，请检查网络连接后重试",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.85f),
                            textAlign = TextAlign.Center
                        )
                        Button(
                            onClick = {
                                hasLoadError = false
                                isLoading = true
                                webView?.loadUrl(targetUrl)
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error
                            )
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("重新加载")
                        }
                    }
                }
            }
        }
    }
}

    // 全屏沉浸式图片查看器
    if (previewImageUrl != null) {
        FullScreenImageViewer(
            initialImageUrl = previewImageUrl!!,
            allImages = previewAllImages,
            initialIndex = previewInitialIndex,
            onDismiss = {
                previewImageUrl = null
            }
        )
    }
}

/**
 * 注入自定义 CSS 样式，彻底移除手机端网页顶部冗余的导航栏、全屏巨幅 Banner、波浪与空白留白
 */
private fun injectAppCleanStyle(view: WebView?) {
    val js = """
        (function() {
            function applyClean() {
                var parent = document.head || document.documentElement;
                if (!parent) return;
                var style = document.getElementById('hub-app-clean-style');
                if (!style) {
                    style = document.createElement('style');
                    style.id = 'hub-app-clean-style';
                    style.type = 'text/css';
                    parent.appendChild(style);
                }
                var css = `
                    /* 1. 变量彻底归零：重置 Halo Ethereal 主题顶栏、Banner 与波浪的预留高度 */
                    :root, html, body {
                        --no-banner-panel-top: 0px !important;
                        --banner-height: 0px !important;
                        --banner-height-home: 0px !important;
                        --banner-height-extend: 0px !important;
                        --panel-overlap: 0px !important;
                        --navbar-height: 0px !important;
                        --bannerOffset: 0px !important;
                        --banner-home-content-gap: 0px !important;
                        padding-top: 0px !important;
                        margin-top: 0px !important;
                    }

                    /* 2. 彻底隐藏网页端顶栏占位行、导航栏模糊层、Banner、全宽波浪容器及多余组件 */
                    #top-row,
                    #navbar-wrapper,
                    #navbar,
                    .navbar,
                    .navbar-blur,
                    #navbar-card,
                    header,
                    #banner-wrapper,
                    #banner,
                    .banner,
                    #banner-overlay,
                    #wave-container,
                    #scroll-down-indicator,
                    #page-height-extend,
                    .welcome-wrapper,
                    #welcome-wrapper,
                    .welcome-card,
                    #sidebar-left,
                    #sidebar-right,
                    #display-settings-switch,
                    #nav-menu-switch,
                    #nav-menu-panel {
                        display: none !important;
                        height: 0px !important;
                        min-height: 0px !important;
                        max-height: 0px !important;
                        margin: 0px !important;
                        padding: 0px !important;
                        border: none !important;
                        opacity: 0 !important;
                        pointer-events: none !important;
                    }

                    /* 3. 让主面板与其包裹层从 WebView 最顶部自然紧密贴合 */
                    #main-panel-wrapper,
                    .enable-banner #main-panel-wrapper,
                    body.is-home #main-panel-wrapper,
                    html[data-banner-display=fullscreen] body.is-home #main-panel-wrapper {
                        position: relative !important;
                        top: 0px !important;
                        padding-top: 0px !important;
                        margin-top: 0px !important;
                        min-height: 0px !important;
                        translate: none !important;
                        transform: none !important;
                    }

                    #main-grid,
                    .enable-banner #main-grid,
                    .is-home.enable-banner #main-grid,
                    #swup-container,
                    #content-wrapper,
                    article {
                        margin-top: 0px !important;
                        padding-top: 0px !important;
                        translate: none !important;
                        transform: none !important;
                    }

                    /* 4. 消除卡片顶部圆角缺口，与原生 TopAppBar 无缝拼接；收紧内容内边距 */
                    article {
                        border-top-left-radius: 0px !important;
                        border-top-right-radius: 0px !important;
                    }

                    #post-container {
                        padding-top: 0.75rem !important;
                    }

                    /* 5. 彻底隐藏网页端内置被遮挡的 lightbox 弹窗（Fancybox / Medium-zoom / ViewerJS 等），交由原生全屏图片查看器接管 */
                    .fancybox-container,
                    .fancybox-is-open,
                    .viewer-container,
                    .medium-zoom-overlay,
                    .medium-zoom-image--opened,
                    .lg-container,
                    .pswp,
                    [class*="lightbox"],
                    [class*="image-viewer"] {
                        display: none !important;
                        visibility: hidden !important;
                        opacity: 0 !important;
                        pointer-events: none !important;
                    }

                    article img, .post-content img, .entry-content img, .markdown-body img, #post-container img, main img {
                        cursor: zoom-in !important;
                    }
                `;
                if (style.textContent !== css) {
                    style.textContent = css;
                }
                if (document.body) {
                    document.body.classList.remove('enable-banner');
                }
            }

            function initImageClickBridge() {
                var selector = 'article img, .post-content img, .entry-content img, .markdown-body img, #post-container img, main img';
                var allImgs = Array.from(document.querySelectorAll(selector)).filter(function(img) {
                    var s = img.currentSrc || img.src;
                    if (!s || s.startsWith('data:image/svg')) return false;
                    if (s.indexOf('avatar') !== -1 || s.indexOf('badge') !== -1) return false;
                    return true;
                });

                var urls = allImgs.map(function(img) { return img.currentSrc || img.src; });

                allImgs.forEach(function(img, idx) {
                    if (img.dataset.hubImageBound === 'true') return;
                    img.dataset.hubImageBound = 'true';

                    // 在捕获阶段拦截点击事件，阻断第三方 Fancybox / Viewer 插件的触发
                    img.addEventListener('click', function(e) {
                        var src = img.currentSrc || img.src;
                        if (src && window.HubImageBridge && typeof window.HubImageBridge.openImage === 'function') {
                            e.preventDefault();
                            e.stopPropagation();
                            if (e.stopImmediatePropagation) e.stopImmediatePropagation();
                            window.HubImageBridge.openImage(src, JSON.stringify(urls), idx);
                        }
                    }, true);
                });
            }

            applyClean();
            initImageClickBridge();

            if (document.readyState === 'loading') {
                document.addEventListener('DOMContentLoaded', function() {
                    applyClean();
                    initImageClickBridge();
                });
            }
            document.addEventListener('swup:content:replace', function() {
                applyClean();
                initImageClickBridge();
            });
            document.addEventListener('swup:page:view', function() {
                applyClean();
                initImageClickBridge();
            });

            if (!window.__hub_img_observer__) {
                window.__hub_img_observer__ = new MutationObserver(function() {
                    initImageClickBridge();
                });
                window.__hub_img_observer__.observe(document.body || document.documentElement, {
                    childList: true,
                    subtree: true
                });
            }
        })()
    """.trimIndent()
    view?.evaluateJavascript(js, null)
}

