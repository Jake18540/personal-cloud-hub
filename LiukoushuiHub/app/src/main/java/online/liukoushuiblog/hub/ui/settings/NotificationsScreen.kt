package online.liukoushuiblog.hub.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.NotificationsNone
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import coil3.compose.AsyncImage
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import online.liukoushuiblog.hub.core.database.HubNotificationDao
import online.liukoushuiblog.hub.core.database.HubNotificationEntity
import online.liukoushuiblog.hub.core.security.HubAccountScope
import online.liukoushuiblog.hub.core.security.HubAccountsClient
import online.liukoushuiblog.hub.core.security.HubAdminAccountItem
import online.liukoushuiblog.hub.core.security.HubApplicationItem
import online.liukoushuiblog.hub.ui.theme.parseBrandAccentColor
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject

@HiltViewModel
class NotificationsViewModel @Inject constructor(
    private val notificationDao: HubNotificationDao,
    private val hubAccountsClient: HubAccountsClient
) : ViewModel() {

    val isMainAccount: Boolean
        get() = HubAccountScope.isMainAccount()

    val notifications: StateFlow<List<HubNotificationEntity>> = notificationDao
        .getRecentFlow(100)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _pendingApplications = MutableStateFlow<List<HubApplicationItem>>(emptyList())
    val pendingApplications: StateFlow<List<HubApplicationItem>> = _pendingApplications.asStateFlow()

    private val _adminAccounts = MutableStateFlow<List<HubAdminAccountItem>>(emptyList())
    val adminAccounts: StateFlow<List<HubAdminAccountItem>> = _adminAccounts.asStateFlow()

    private val _applicationsLoading = MutableStateFlow(false)
    val applicationsLoading: StateFlow<Boolean> = _applicationsLoading.asStateFlow()

    private val _reviewingEmail = MutableStateFlow<String?>(null)
    val reviewingEmail: StateFlow<String?> = _reviewingEmail.asStateFlow()

    private val _deletingUsername = MutableStateFlow<String?>(null)
    val deletingUsername: StateFlow<String?> = _deletingUsername.asStateFlow()

    private val _applicationBanner = MutableStateFlow<String?>(null)
    val applicationBanner: StateFlow<String?> = _applicationBanner.asStateFlow()

    private val _applicationError = MutableStateFlow<String?>(null)
    val applicationError: StateFlow<String?> = _applicationError.asStateFlow()

    init {
        if (isMainAccount) {
            refreshApplications()
        }
    }

    fun refreshApplications() {
        if (!isMainAccount) return
        viewModelScope.launch(Dispatchers.IO) {
            _applicationsLoading.value = true
            _applicationError.value = null
            val res = hubAccountsClient.listAdminApplications("pending")
            val accRes = hubAccountsClient.listAdminAccounts()
            _applicationsLoading.value = false
            if (res.ok) {
                _pendingApplications.value = res.applications
            } else {
                _applicationError.value = when (res.httpCode) {
                    403 -> "主账号会话无效或无审批权限，请用主账号密码重新登录后重试 (HTTP 403)"
                    else -> "拉取待审申请失败：${res.error ?: "网络异常"}"
                }
            }
            if (accRes.ok) {
                _adminAccounts.value = accRes.accounts
            } else if (_applicationError.value == null && accRes.httpCode != 0) {
                _applicationError.value = when (accRes.httpCode) {
                    403 -> "主账号会话无效或无权限查看账号列表 (HTTP 403)"
                    else -> "拉取账号列表失败：${accRes.error ?: "网络异常"}"
                }
            }
        }
    }

    fun approveApplication(item: HubApplicationItem) {
        if (!isMainAccount || _reviewingEmail.value != null || _deletingUsername.value != null) return
        viewModelScope.launch(Dispatchers.IO) {
            _reviewingEmail.value = item.email
            _applicationError.value = null
            _applicationBanner.value = null
            val res = hubAccountsClient.reviewAdminApplication(item.email, "approved")
            if (!res.ok) {
                _reviewingEmail.value = null
                _applicationError.value = when (res.httpCode) {
                    403 -> "主账号会话无效或无审批权限，请用主账号密码重新登录后重试 (HTTP 403)"
                    507 -> "服务器可用内存不足 (<300MB)，触发容量保护，暂未开通 (507)"
                    else -> "审批开通失败：${res.error ?: "未知错误"}"
                }
                return@launch
            }
            _pendingApplications.value = _pendingApplications.value.filterNot { it.email == item.email }
            val jobId = res.jobId
            if (jobId.isBlank()) {
                _reviewingEmail.value = null
                _applicationBanner.value = "已同意 ${item.username} 的开通申请"
                return@launch
            }
            // C10：审批已受理，后台逐服务开通，这里轮询 job 进度
            _applicationBanner.value = "已受理 ${item.username} 的开通请求，正在后台开通…"
            var job = hubAccountsClient.fetchProvisionJob(jobId).job
            var polls = 0
            while (job != null && job.status in setOf("queued", "running") && polls < 120) {
                val stepNow = job.steps.lastOrNull()?.let { "${it.step} (${it.status})" }.orEmpty()
                _applicationBanner.value = "正在开通 ${item.username}…${if (stepNow.isNotBlank()) "当前步骤：$stepNow" else ""}"
                delay(2000)
                job = hubAccountsClient.fetchProvisionJob(jobId).job
                polls++
            }
            _reviewingEmail.value = null
            when (job?.status) {
                "succeeded" -> {
                    val accRes = hubAccountsClient.listAdminAccounts()
                    if (accRes.ok) _adminAccounts.value = accRes.accounts
                    _applicationBanner.value = "已同意并开通 ${item.username}（https://${item.username}.example.com）\n已发送通知邮件"
                }
                "failed" -> {
                    val failed = job.failedStep()
                    _applicationError.value = "开通失败：${failed?.let { "${it.step} - ${it.detail}" } ?: job.error.ifBlank { "未知错误" }}（可重试）"
                }
                else -> _applicationBanner.value = "开通仍在进行中，稍后下拉刷新查看结果（jobId=$jobId）"
            }
        }
    }

    fun rejectApplication(item: HubApplicationItem, note: String) {
        if (!isMainAccount || _reviewingEmail.value != null || _deletingUsername.value != null) return
        viewModelScope.launch(Dispatchers.IO) {
            _reviewingEmail.value = item.email
            _applicationError.value = null
            _applicationBanner.value = null
            val res = hubAccountsClient.reviewAdminApplication(item.email, "rejected", note)
            _reviewingEmail.value = null
            if (res.ok) {
                _pendingApplications.value = _pendingApplications.value.filterNot { it.email == item.email }
                _applicationBanner.value = "已拒绝 ${item.username} 的申请并邮件告知"
            } else {
                _applicationError.value = when (res.httpCode) {
                    403 -> "主账号会话无效或无审批权限，请用主账号密码重新登录后重试 (HTTP 403)"
                    else -> "拒绝操作失败：${res.error ?: "未知错误"}"
                }
            }
        }
    }

    fun deleteAccount(item: HubAdminAccountItem) {
        if (!isMainAccount || item.username == HubAccountScope.MAIN_ACCOUNT || _deletingUsername.value != null || _reviewingEmail.value != null) return
        viewModelScope.launch(Dispatchers.IO) {
            _deletingUsername.value = item.username
            _applicationError.value = null
            _applicationBanner.value = null
            val res = hubAccountsClient.deleteAdminAccount(item.username)
            _deletingUsername.value = null
            if (res.ok) {
                _adminAccounts.value = _adminAccounts.value.filterNot { it.username == item.username }
                val appsRes = hubAccountsClient.listAdminApplications("pending")
                if (appsRes.ok) _pendingApplications.value = appsRes.applications
                _applicationBanner.value = "已删除账号 ${item.username}（独立容器/域名/凭据已回收，数据归档保留 5 天）"
            } else {
                _applicationError.value = when (res.httpCode) {
                    403 -> "主账号会话无效或无删除权限 (HTTP 403)"
                    else -> "删除账号失败：${res.error ?: "未知错误"}"
                }
            }
        }
    }

    fun markRead(id: Long) {
        viewModelScope.launch {
            notificationDao.markRead(id, System.currentTimeMillis())
        }
    }

    fun markAllRead() {
        viewModelScope.launch {
            notificationDao.markAllRead(System.currentTimeMillis())
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotificationsScreen(
    viewModel: NotificationsViewModel,
    onBackClick: () -> Unit,
    onOpenRoute: (String) -> Unit
) {
    val items by viewModel.notifications.collectAsState()
    val pendingApps by viewModel.pendingApplications.collectAsState()
    val adminAccounts by viewModel.adminAccounts.collectAsState()
    val appsLoading by viewModel.applicationsLoading.collectAsState()
    val reviewingEmail by viewModel.reviewingEmail.collectAsState()
    val deletingUsername by viewModel.deletingUsername.collectAsState()
    val appBanner by viewModel.applicationBanner.collectAsState()
    val appError by viewModel.applicationError.collectAsState()
    val isMainAccount = viewModel.isMainAccount
    var rejectTarget by remember { mutableStateOf<HubApplicationItem?>(null) }
    var rejectNote by remember { mutableStateOf("") }
    var deleteAccountTarget by remember { mutableStateOf<HubAdminAccountItem?>(null) }
    val hasUnread = items.any { it.readAt == null }
    val fmt = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("站内通知中心", fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    IconButton(onClick = onBackClick) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    if (isMainAccount) {
                        IconButton(onClick = { viewModel.refreshApplications() }, enabled = !appsLoading) {
                            Icon(Icons.Default.Refresh, contentDescription = "刷新申请")
                        }
                    }
                    if (hasUnread) {
                        TextButton(onClick = { viewModel.markAllRead() }) {
                            Icon(Icons.Default.DoneAll, contentDescription = null, modifier = Modifier.size(16.dp))
                            Text(" 全部已读", fontSize = 13.sp)
                        }
                    }
                }
            )
        }
    ) { innerPadding ->
        if (!isMainAccount && items.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        Icons.Default.NotificationsNone,
                        contentDescription = null,
                        modifier = Modifier.size(44.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text("暂无站内通知", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        text = "待办临期预警、巡检告警与聚焦完成记录将汇总在此",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (isMainAccount) {
                    item(key = "apps_header") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "好友账号申请 (${pendingApps.size})",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary
                            )
                            if (appsLoading) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            }
                        }
                    }
                    appBanner?.let { banner ->
                        item(key = "apps_banner") {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.primaryContainer
                            ) {
                                Text(
                                    text = banner,
                                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                            }
                        }
                    }
                    appError?.let { err ->
                        item(key = "apps_error") {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.errorContainer
                            ) {
                                Text(
                                    text = err,
                                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer
                                )
                            }
                        }
                    }
                    if (pendingApps.isEmpty() && !appsLoading && appError == null) {
                        item(key = "apps_empty") {
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                            ) {
                                Text(
                                    text = "当前没有待审批的账号申请，点右上角刷新可同步最新状态。",
                                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                    items(pendingApps, key = { "apply_${it.email}" }) { app ->
                        val accent = parseBrandAccentColor(app.color) ?: MaterialTheme.colorScheme.primary
                        val busy = reviewingEmail == app.email
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp, accent.copy(alpha = 0.45f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    val iconUrl = app.resolvedIconUrl()
                                    if (iconUrl.isNotBlank()) {
                                        AsyncImage(
                                            model = iconUrl,
                                            contentDescription = "申请图标",
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier
                                                .size(40.dp)
                                                .clip(RoundedCornerShape(10.dp))
                                                .border(1.dp, accent.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
                                        )
                                    } else {
                                        Box(
                                            modifier = Modifier
                                                .size(40.dp)
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(accent.copy(alpha = 0.16f)),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = app.username.take(1).uppercase(),
                                                color = accent,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                    }
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Text(app.username, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                            if (app.appName.isNotBlank()) {
                                                Surface(shape = RoundedCornerShape(6.dp), color = accent.copy(alpha = 0.14f)) {
                                                    Text(
                                                        text = app.appName,
                                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = accent
                                                    )
                                                }
                                            }
                                            Box(modifier = Modifier.size(10.dp).clip(CircleShape).background(accent))
                                        }
                                        Text(
                                            text = "${app.email} · ${if (app.hasPassword) "已自设密码" else "未填密码(将生成随机初始密码)"}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                                if (app.purpose.isNotBlank()) {
                                    Text(
                                        text = "说明：${app.purpose}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = fmt.format(Date(app.submittedAt * 1000L)),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        OutlinedButton(
                                            onClick = {
                                                rejectNote = ""
                                                rejectTarget = app
                                            },
                                            enabled = reviewingEmail == null
                                        ) { Text("拒绝") }
                                        Button(
                                            onClick = { viewModel.approveApplication(app) },
                                            enabled = reviewingEmail == null && deletingUsername == null
                                        ) {
                                            if (busy) {
                                                CircularProgressIndicator(
                                                    modifier = Modifier.size(14.dp),
                                                    strokeWidth = 2.dp,
                                                    color = MaterialTheme.colorScheme.onPrimary
                                                )
                                                Spacer(Modifier.width(6.dp))
                                                Text("开通中...")
                                            } else {
                                                Text("同意并开通")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    item(key = "accounts_header") {
                        Text(
                            text = "已注册账号列表 (${adminAccounts.size})",
                            modifier = Modifier.padding(top = 6.dp),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    items(adminAccounts, key = { "acct_${it.username}" }) { acc ->
                        val accent = parseBrandAccentColor(acc.color) ?: MaterialTheme.colorScheme.primary
                        val isSelfMain = acc.username == HubAccountScope.MAIN_ACCOUNT
                        val delBusy = deletingUsername == acc.username
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                val iconUrl = acc.resolvedIconUrl()
                                if (iconUrl.isNotBlank()) {
                                    AsyncImage(
                                        model = iconUrl,
                                        contentDescription = acc.username,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.size(36.dp).clip(RoundedCornerShape(9.dp))
                                    )
                                } else {
                                    Box(
                                        modifier = Modifier
                                            .size(36.dp)
                                            .clip(RoundedCornerShape(9.dp))
                                            .background(accent.copy(alpha = 0.16f)),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(acc.username.take(1).uppercase(), color = accent, fontWeight = FontWeight.Bold)
                                    }
                                }
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text(acc.username, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = if (isSelfMain) MaterialTheme.colorScheme.primaryContainer else accent.copy(alpha = 0.14f)
                                        ) {
                                            Text(
                                                text = if (isSelfMain) "主账号" else (acc.appName.ifBlank { "好友账号" }),
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (isSelfMain) MaterialTheme.colorScheme.onPrimaryContainer else accent
                                            )
                                        }
                                    }
                                    Text(
                                        text = "${acc.domain}${if (acc.email.isNotBlank()) " · ${acc.email}" else ""}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                if (!isSelfMain) {
                                    OutlinedButton(
                                        onClick = { deleteAccountTarget = acc },
                                        enabled = deletingUsername == null && reviewingEmail == null,
                                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
                                    ) {
                                        if (delBusy) {
                                            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                                        } else {
                                            Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text("删除")
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (items.isEmpty()) {
                        item(key = "local_empty_hint") {
                            Text(
                                text = "暂无待办/巡检类本地站内通知",
                                modifier = Modifier.padding(top = 6.dp),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                items(items, key = { it.id }) { item ->
                    val unread = item.readAt == null
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(
                            1.dp,
                            if (unread) MaterialTheme.colorScheme.primary.copy(alpha = 0.45f) else MaterialTheme.colorScheme.outlineVariant
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .clickable {
                                if (unread) viewModel.markRead(item.id)
                                if (item.targetRoute.isNotBlank()) onOpenRoute(item.targetRoute)
                            }
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            Box(
                                modifier = Modifier
                                    .padding(top = 6.dp)
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (unread) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
                                    )
                            )
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = item.title,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        text = fmt.format(Date(item.createdAt)),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Text(
                                    text = item.body,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    rejectTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { rejectTarget = null },
            title = { Text("拒绝 ${target.username} 的申请") },
            text = {
                OutlinedTextField(
                    value = rejectNote,
                    onValueChange = { rejectNote = it },
                    label = { Text("拒绝原因（可选，将随邮件发送）") },
                    maxLines = 2,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.rejectApplication(target, rejectNote)
                        rejectTarget = null
                    }
                ) { Text("确认拒绝") }
            },
            dismissButton = {
                TextButton(onClick = { rejectTarget = null }) { Text("取消") }
            }
        )
    }

    deleteAccountTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteAccountTarget = null },
            title = { Text("确认删除账号 ${target.username}") },
            text = {
                Text("删除后将停用该账号、清理其独立站点 (${target.domain}) 与服务绑定（数据目录归档保留 5 天）。此操作不可撤销。")
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.deleteAccount(target)
                        deleteAccountTarget = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) { Text("确认删除") }
            },
            dismissButton = {
                TextButton(onClick = { deleteAccountTarget = null }) { Text("取消") }
            }
        )
    }
}
