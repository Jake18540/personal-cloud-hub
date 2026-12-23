package online.liukoushuiblog.hub.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import online.liukoushuiblog.hub.core.database.MemoryEntryDao
import online.liukoushuiblog.hub.core.database.MemoryEntryEntity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import org.json.JSONArray
import org.json.JSONObject

@HiltViewModel
class MemoryManagerViewModel @Inject constructor(
    private val memoryDao: MemoryEntryDao
) : ViewModel() {

    val entries: StateFlow<List<MemoryEntryEntity>> = memoryDao
        .getAllFlow()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun addOrUpdate(content: String, existingId: String? = null) {
        val clean = content.trim()
        if (clean.isBlank()) return
        viewModelScope.launch {
            val now = System.currentTimeMillis()
            memoryDao.upsert(
                MemoryEntryEntity(
                    id = existingId ?: "mem_${UUID.randomUUID().toString().take(8)}",
                    content = clean,
                    createdAt = now,
                    updatedAt = now
                )
            )
        }
    }

    fun delete(id: String) {
        viewModelScope.launch {
            memoryDao.deleteById(id)
        }
    }

    /** E22：长期记忆导出（JSON）与导入恢复。 */
    fun exportJson(): String {
        val array = JSONArray()
        entries.value.forEach { e ->
            array.put(JSONObject()
                .put("id", e.id)
                .put("content", e.content)
                .put("sourceSessionId", e.sourceSessionId ?: JSONObject.NULL)
                .put("createdAt", e.createdAt)
                .put("updatedAt", e.updatedAt))
        }
        return array.toString()
    }

    fun importJson(raw: String): Int {
        return try {
            val array = JSONArray(raw)
            val now = System.currentTimeMillis()
            val incoming = buildList {
                for (i in 0 until array.length()) {
                    val o = array.getJSONObject(i)
                    val content = o.optString("content").trim()
                    if (content.isBlank()) continue
                    add(MemoryEntryEntity(
                        id = o.optString("id").ifBlank { "mem_${UUID.randomUUID().toString().take(8)}" },
                        content = content,
                        sourceSessionId = if (o.isNull("sourceSessionId")) null else o.optString("sourceSessionId"),
                        createdAt = o.optLong("createdAt", now),
                        updatedAt = o.optLong("updatedAt", now)
                    ))
                }
            }
            if (incoming.isNotEmpty()) viewModelScope.launch { incoming.forEach { memoryDao.upsert(it) } }
            incoming.size
        } catch (e: Exception) { -1 }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MemoryManagerScreen(
    viewModel: MemoryManagerViewModel,
    onBackClick: () -> Unit
) {
    val entries by viewModel.entries.collectAsState()
    var showAddDialog by rememberSaveable { mutableStateOf(false) }
    var showExportDialog by rememberSaveable { mutableStateOf(false) }
    var showImportDialog by rememberSaveable { mutableStateOf(false) }
    var importText by remember { mutableStateOf("") }
    val context = androidx.compose.ui.platform.LocalContext.current
    val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("长期记忆与偏好管理", fontWeight = FontWeight.SemiBold) },
                navigationIcon = {
                    IconButton(onClick = onBackClick) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    TextButton(onClick = { showExportDialog = true }) { Text("导出") }
                    TextButton(onClick = { showImportDialog = true }) { Text("导入") }
                }
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { showAddDialog = true }) {
                Icon(Icons.Default.Add, contentDescription = "新增记忆")
            }
        }
    ) { innerPadding ->
        if (entries.isEmpty()) {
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
                        Icons.Default.Psychology,
                        contentDescription = null,
                        modifier = Modifier.size(44.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text("尚未保存长期记忆事实", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        text = "例如：我是CS-101班同学 / 周报保持简洁技术风",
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
                items(entries, key = { it.id }) { entry ->
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = entry.content,
                                    style = MaterialTheme.typography.bodyMedium
                                )
                                Text(
                                    text = "更新于 ${fmt.format(Date(entry.updatedAt))}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            IconButton(onClick = { viewModel.delete(entry.id) }) {
                                Icon(
                                    Icons.Default.Delete,
                                    contentDescription = "删除记忆",
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showAddDialog) {
        var text by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAddDialog = false },
            title = { Text("添加长期记忆条目") },
            text = {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text("偏好或事实（将注入 Agent 上下文）") },
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.addOrUpdate(text)
                        showAddDialog = false
                    },
                    enabled = text.isNotBlank()
                ) {
                    Text("保存")
                }
            },
            dismissButton = {
                TextButton(onClick = { showAddDialog = false }) { Text("取消") }
            }
        )
    }

    if (showExportDialog) {
        val exportJson = remember(entries) { viewModel.exportJson() }
        AlertDialog(
            onDismissRequest = { showExportDialog = false },
            title = { Text("导出长期记忆") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("已生成 JSON（也可复制到剪贴板保存文件）：", style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(value = exportJson, onValueChange = {}, readOnly = true, maxLines = 8, modifier = Modifier.fillMaxWidth())
                    TextButton(onClick = {
                        val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                        cm.setPrimaryClip(android.content.ClipData.newPlainText("liukoushui-memory", exportJson))
                    }) { Text("复制到剪贴板") }
                }
            },
            confirmButton = { Button(onClick = { showExportDialog = false }) { Text("关闭") } }
        )
    }

    if (showImportDialog) {
        AlertDialog(
            onDismissRequest = { showImportDialog = false },
            title = { Text("导入长期记忆") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("粘贴此前导出的 JSON 内容（按 id 覆盖合并）：", style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(value = importText, onValueChange = { importText = it }, minLines = 4, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                Button(onClick = {
                    val n = viewModel.importJson(importText)
                    if (n >= 0) { showImportDialog = false; importText = "" }
                }) { Text("导入") }
            },
            dismissButton = { TextButton(onClick = { showImportDialog = false }) { Text("取消") } }
        )
    }
}
