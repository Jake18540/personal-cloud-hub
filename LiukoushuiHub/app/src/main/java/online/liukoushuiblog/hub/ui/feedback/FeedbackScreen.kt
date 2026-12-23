package online.liukoushuiblog.hub.ui.feedback

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import online.liukoushuiblog.hub.data.repository.FeedbackSubmitResult

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FeedbackScreen(
    viewModel: FeedbackViewModel,
    onBackClick: () -> Unit
) {
    val state by viewModel.uiState.collectAsState()
    val context = LocalContext.current

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("问题反馈") },
                navigationIcon = {
                    IconButton(onClick = onBackClick) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // 顶部隐私与公开说明横幅
            Surface(
                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f),
                shape = MaterialTheme.shapes.medium
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Default.Info,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onErrorContainer
                    )
                    Text(
                        text = "反馈内容公开可见，请勿填写密码、密钥、身份证号等敏感信息。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer
                    )
                }
            }

            // 全局通用错误提示卡片 (如敏感词拦截 40002 / 限流 429)
            if (state.generalError != null) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = MaterialTheme.shapes.medium
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Default.WarningAmber,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "提交受阻",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                            Text(
                                text = state.generalError.orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                        TextButton(onClick = { viewModel.dismissResult() }) {
                            Text("关闭")
                        }
                    }
                }
            }

            // 1. 反馈类型选择
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("反馈类型", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val types = listOf(
                        "bug" to "Bug 缺陷",
                        "feature" to "功能建议",
                        "ux" to "体验优化",
                        "other" to "其他"
                    )
                    types.forEach { (typeKey, label) ->
                        FilterChip(
                            selected = state.type == typeKey,
                            onClick = { viewModel.onTypeSelected(typeKey) },
                            label = { Text(label, style = MaterialTheme.typography.bodySmall) },
                            leadingIcon = if (state.type == typeKey) {
                                { Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                            } else null
                        )
                    }
                }
            }

            // 2. 影响程度级别
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("影响程度", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val severities = listOf(
                        "low" to "低",
                        "medium" to "中",
                        "high" to "高",
                        "critical" to "严重"
                    )
                    severities.forEach { (sevKey, label) ->
                        FilterChip(
                            selected = state.severity == sevKey,
                            onClick = { viewModel.onSeveritySelected(sevKey) },
                            label = { Text(label, style = MaterialTheme.typography.bodySmall) }
                        )
                    }
                }
            }

            // 3. 问题标题
            OutlinedTextField(
                value = state.title,
                onValueChange = { viewModel.onTitleChanged(it) },
                label = { Text("一句话标题 (必填)") },
                placeholder = { Text("简述遇到的问题或核心诉求 (4-200字)") },
                singleLine = true,
                isError = state.titleError != null,
                supportingText = {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(state.titleError ?: "")
                        Text("${state.title.length}/200")
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )

            // 4. 详细描述
            OutlinedTextField(
                value = state.content,
                onValueChange = { viewModel.onContentChanged(it) },
                label = { Text("详细描述 (必填)") },
                placeholder = { Text("请尽可能详细描述发生问题的场景、具体现象或期望的改进效果 (10-5000字)...") },
                minLines = 5,
                maxLines = 12,
                isError = state.contentError != null,
                supportingText = {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(state.contentError ?: "")
                        Text("${state.content.length}/5000")
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )

            // 5. 复现步骤 (选填)
            OutlinedTextField(
                value = state.repro,
                onValueChange = { viewModel.onReproChanged(it) },
                label = { Text("复现步骤 (选填)") },
                placeholder = { Text("1. 打开应用进入日记页\n2. 点击右下角写日记\n3. 观察到...") },
                minLines = 3,
                maxLines = 8,
                supportingText = {
                    Text("${state.repro.length}/2000", modifier = Modifier.fillMaxWidth(), textAlign = androidx.compose.ui.text.style.TextAlign.End)
                },
                modifier = Modifier.fillMaxWidth()
            )

            // 6. 联系方式 (选填)
            OutlinedTextField(
                value = state.contact,
                onValueChange = { viewModel.onContactChanged(it) },
                label = { Text("联系方式 (选填，公开可见)") },
                placeholder = { Text("微信号 / 邮箱 / GitHub 等，便于交流跟进") },
                singleLine = true,
                supportingText = {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("注意：此项随反馈公开可见")
                        Text("${state.contact.length}/100")
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )

            // 7. 设备与运行环境折叠区
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("环境诊断信息 (自动采集 · 只读)", style = MaterialTheme.typography.labelMedium)
                        IconButton(onClick = { viewModel.toggleEnvExpanded() }, modifier = Modifier.size(28.dp)) {
                            Icon(
                                if (state.isEnvExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                contentDescription = if (state.isEnvExpanded) "收起" else "展开"
                            )
                        }
                    }

                    AnimatedVisibility(visible = state.isEnvExpanded) {
                        Column(
                            modifier = Modifier.padding(top = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text("应用版本: ${state.appVersion} (${state.versionCode})", style = MaterialTheme.typography.bodySmall)
                            Text("系统版本: Android ${state.androidVersion}", style = MaterialTheme.typography.bodySmall)
                            Text("设备机型: ${state.deviceModel}", style = MaterialTheme.typography.bodySmall)
                            Text("提交入口: ${state.currentTab}", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // 8. 提交按钮
            Button(
                onClick = { viewModel.submit() },
                enabled = !state.isSubmitting,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
            ) {
                if (state.isSubmitting) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("正在提交...")
                } else {
                    Text("提交反馈")
                }
            }
        }
    }

    // 成功弹窗
    val result = state.submissionResult
    if (result is FeedbackSubmitResult.Success) {
        AlertDialog(
            onDismissRequest = {
                viewModel.dismissResult()
                onBackClick()
            },
            title = { Text(if (result.duplicate) "提示：反馈已接收" else "🎉 提交成功") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        if (result.duplicate) {
                            "检测到 5 分钟内提交了相同反馈，系统已去重受理。"
                        } else {
                            "您的反馈已成功同步至公开问题库，我们将持续排查并处理。"
                        }
                    )
                    if (result.url.isNotBlank()) {
                        Text(
                            text = "公开跟踪链接:\n${result.url}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            },
            confirmButton = {
                if (result.url.isNotBlank()) {
                    FilledTonalButton(
                        onClick = {
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            clipboard.setPrimaryClip(ClipData.newPlainText("反馈链接", result.url))
                            Toast.makeText(context, "已复制跟踪链接至剪贴板", Toast.LENGTH_SHORT).show()
                            viewModel.dismissResult()
                            onBackClick()
                        }
                    ) {
                        Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("复制链接并返回")
                    }
                } else {
                    Button(
                        onClick = {
                            viewModel.dismissResult()
                            onBackClick()
                        }
                    ) {
                        Text("完成")
                    }
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        viewModel.resetForm()
                    }
                ) {
                    Text("再提一条")
                }
            }
        )
    }

    // 离线入队提示弹窗
    if (result is FeedbackSubmitResult.QueuedOffline) {
        AlertDialog(
            onDismissRequest = {
                viewModel.dismissResult()
                onBackClick()
            },
            title = { Text("📦 已保存至离线队列") },
            text = {
                Text("当前网络不通畅或服务器暂时不可用，反馈已安全保存至手机本地队列中。恢复联网后后台引擎将自动为您完成提交。")
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.dismissResult()
                        onBackClick()
                    }
                ) {
                    Text("知道了")
                }
            }
        )
    }
}
