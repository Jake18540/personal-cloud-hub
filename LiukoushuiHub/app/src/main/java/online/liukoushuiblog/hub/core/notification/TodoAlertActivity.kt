package online.liukoushuiblog.hub.core.notification

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Snooze
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import online.liukoushuiblog.hub.core.database.TodoDao
import online.liukoushuiblog.hub.core.database.toDomain
import online.liukoushuiblog.hub.core.util.DateTimeUtils
import online.liukoushuiblog.hub.data.model.stripSyncTag
import online.liukoushuiblog.hub.data.repository.TodoRepository
import javax.inject.Inject

/**
 * 紧急Vikunja全屏强提醒页面
 * 在锁屏状态下点亮屏幕、全屏浮层展示紧急Vikunja，并支持立即完成、稍后10分钟及关闭响铃
 */
@AndroidEntryPoint
class TodoAlertActivity : ComponentActivity() {

    @Inject
    lateinit var todoRepository: TodoRepository

    @Inject
    lateinit var todoDao: TodoDao

    @Inject
    lateinit var alarmScheduler: TodoAlarmScheduler

    private var currentTodoId by mutableLongStateOf(-1L)
    private var currentTitle by mutableStateOf("紧急待办任务")
    private var currentDesc by mutableStateOf("")
    private var currentDueDate by mutableStateOf<String?>(null)

    private fun updateStateFromIntent(targetIntent: Intent) {
        val id = targetIntent.getLongExtra(TodoNotificationHelper.EXTRA_TODO_ID, -1L)
        if (id != -1L) {
            currentTodoId = id
        }
        currentTitle = targetIntent.getStringExtra(TodoNotificationHelper.EXTRA_TODO_TITLE).orEmpty().ifBlank { "紧急待办任务" }
        currentDesc = targetIntent.getStringExtra(TodoNotificationHelper.EXTRA_TODO_DESC).orEmpty()
        currentDueDate = targetIntent.getStringExtra(TodoNotificationHelper.EXTRA_TODO_DUE_DATE)
    }

    companion object {
        internal suspend fun isTodoStillActiveForAlert(todoDao: TodoDao, todoId: Long): Boolean {
            if (todoId == -1L) return false
            val entity = todoDao.getTodoById(todoId) ?: return false
            return !entity.done
        }

        internal suspend fun findActiveTodoForAlert(
            todoDao: TodoDao,
            targetId: Long,
            expectedTitle: String,
            expectedDueDate: String?
        ): online.liukoushuiblog.hub.core.database.TodoEntity? {
            if (targetId != -1L) {
                todoDao.getTodoById(targetId)?.takeIf { !it.done }?.let { return it }
            }
            if (expectedTitle.isNotBlank()) {
                return todoDao.getAllTodos().firstOrNull { entity ->
                    !entity.done && entity.title == expectedTitle && entity.dueDate == expectedDueDate
                }
            }
            return null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 1. 配置锁屏穿透与亮屏唤醒
        setupLockScreenFlags()
        updateStateFromIntent(intent)

        // 2. 修复 W1 (问题121): 即使点击常驻通知直达 Activity，启动铃声前也必须先回查 Room 权威状态
        lifecycleScope.launch {
            val active = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                isTodoStillActiveForAlert(todoDao, currentTodoId)
            }
            if (!active) {
                TodoNotificationHelper.cancelNotification(this@TodoAlertActivity, currentTodoId)
                alarmScheduler.cancelAllForTodo(currentTodoId)
                UrgentAlarmPlayer.stopIfActiveFor(currentTodoId)
                if (!isFinishing && !isDestroyed) {
                    finish()
                }
                return@launch
            }
            if (!isFinishing && !isDestroyed) {
                val timeoutHandler = {
                    if (!isFinishing && !isDestroyed) {
                        finish()
                    }
                }
                if (!UrgentAlarmPlayer.attachTimeoutCallback(currentTodoId, timeoutHandler)) {
                    UrgentAlarmPlayer.start(
                        this@TodoAlertActivity,
                        timeoutSeconds = 60,
                        todoId = currentTodoId,
                        onTimeout = timeoutHandler
                    )
                }
            }
        }

        setContent {
            MaterialTheme {
                TodoAlertScreen(
                    title = currentTitle,
                    description = currentDesc,
                    dueDate = currentDueDate,
                    todoId = currentTodoId,
                    onComplete = {
                        val targetId = currentTodoId
                        lifecycleScope.launch {
                            var completed = false
                            try {
                                val entity = findActiveTodoForAlert(
                                    todoDao = todoDao,
                                    targetId = targetId,
                                    expectedTitle = currentTitle,
                                    expectedDueDate = currentDueDate
                                )
                                if (entity != null) {
                                    val toggleResult = todoRepository.toggleTaskDone(entity.toDomain())
                                    if (toggleResult.isFailure) {
                                        android.util.Log.e(
                                            "TodoAlertActivity",
                                            "Failed to mark todo ${entity.id} complete",
                                            toggleResult.exceptionOrNull()
                                        )
                                        android.widget.Toast.makeText(
                                            this@TodoAlertActivity,
                                            "标记完成失败: ${toggleResult.exceptionOrNull()?.localizedMessage ?: "请重试"}",
                                            android.widget.Toast.LENGTH_SHORT
                                        ).show()
                                        return@launch
                                    }
                                    UrgentAlarmPlayer.stopIfActiveFor(targetId)
                                    TodoNotificationHelper.cancelNotification(this@TodoAlertActivity, targetId)
                                    alarmScheduler.cancelAllForTodo(targetId)
                                    if (entity.id != targetId) {
                                        UrgentAlarmPlayer.stopIfActiveFor(entity.id)
                                        TodoNotificationHelper.cancelNotification(this@TodoAlertActivity, entity.id)
                                        alarmScheduler.cancelAllForTodo(entity.id)
                                    }
                                    completed = true
                                } else {
                                    UrgentAlarmPlayer.stopIfActiveFor(targetId)
                                    TodoNotificationHelper.cancelNotification(this@TodoAlertActivity, targetId)
                                    alarmScheduler.cancelAllForTodo(targetId)
                                    android.widget.Toast.makeText(
                                        this@TodoAlertActivity,
                                        "待办已完成或不存在",
                                        android.widget.Toast.LENGTH_SHORT
                                    ).show()
                                    completed = true
                                }
                            } catch (e: Exception) {
                                android.util.Log.e("TodoAlertActivity", "Error marking todo $targetId complete", e)
                                android.widget.Toast.makeText(
                                    this@TodoAlertActivity,
                                    "更新待办状态失败: ${e.localizedMessage ?: "请重试"}",
                                    android.widget.Toast.LENGTH_SHORT
                                ).show()
                                return@launch
                            }
                            if (completed) {
                                finish()
                            }
                        }
                    },
                    onSnooze = {
                        val targetId = currentTodoId
                        val title = currentTitle
                        val desc = currentDesc
                        val due = currentDueDate
                        UrgentAlarmPlayer.stopIfActiveFor(targetId)
                        TodoNotificationHelper.cancelNotification(this@TodoAlertActivity, targetId)
                        alarmScheduler.scheduleSnooze(
                            todoId = targetId,
                            title = title,
                            description = desc,
                            dueDate = due,
                            snoozeMinutes = 10,
                            isUrgent = true
                        )
                        finish()
                    },
                    onDismiss = {
                        val targetId = currentTodoId
                        UrgentAlarmPlayer.stopIfActiveFor(targetId)
                        TodoNotificationHelper.cancelNotification(this@TodoAlertActivity, targetId)
                        finish()
                    },
                    onStartFocus = {
                        val targetId = currentTodoId
                        val title = currentTitle
                        UrgentAlarmPlayer.stopIfActiveFor(targetId)
                        TodoNotificationHelper.cancelNotification(this@TodoAlertActivity, targetId)
                        startActivity(TodoFocusActivity.createIntent(this@TodoAlertActivity, targetId, title, 25))
                        finish()
                    }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        setupLockScreenFlags()
        val oldId = currentTodoId
        val newId = intent.getLongExtra(TodoNotificationHelper.EXTRA_TODO_ID, -1L)
        if (oldId != -1L && newId != -1L && oldId != newId) {
            // 修复 W2 & W5: 仅在切换至不同任务时清理上一条已替换任务的常驻通知，保留同任务强提醒通知
            TodoNotificationHelper.cancelNotification(this, oldId)
        }
        updateStateFromIntent(intent)
        lifecycleScope.launch {
            val active = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                isTodoStillActiveForAlert(todoDao, currentTodoId)
            }
            if (!active) {
                TodoNotificationHelper.cancelNotification(this@TodoAlertActivity, currentTodoId)
                alarmScheduler.cancelAllForTodo(currentTodoId)
                UrgentAlarmPlayer.stopIfActiveFor(currentTodoId)
                if (!isFinishing && !isDestroyed) {
                    finish()
                }
                return@launch
            }
            if (!isFinishing && !isDestroyed) {
                val timeoutHandler = {
                    if (!isFinishing && !isDestroyed) {
                        finish()
                    }
                }
                if (!UrgentAlarmPlayer.attachTimeoutCallback(currentTodoId, timeoutHandler)) {
                    UrgentAlarmPlayer.start(
                        this@TodoAlertActivity,
                        timeoutSeconds = 60,
                        todoId = currentTodoId,
                        onTimeout = timeoutHandler
                    )
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (UrgentAlarmPlayer.shouldStopOnActivityDestroy(isChangingConfigurations)) {
            UrgentAlarmPlayer.stopIfActiveFor(currentTodoId)
        }
    }

    private fun setupLockScreenFlags() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
            val keyguardManager = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
            keyguardManager?.requestDismissKeyguard(this, null)
        }
        @Suppress("DEPRECATION")
        window.addFlags(
            WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
            WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD or
            WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        )
    }
}

@Composable
fun TodoAlertScreen(
    title: String,
    description: String,
    dueDate: String?,
    todoId: Long = 0L,
    onComplete: () -> Unit,
    onSnooze: () -> Unit,
    onDismiss: () -> Unit,
    onStartFocus: (() -> Unit)? = null
) {
    // 问题 207：单一计时源，直接订阅 UrgentAlarmPlayer 的权威剩余秒数，杜绝 UI 与播放器双计时器失步/重置
    val playerRemainingSeconds by UrgentAlarmPlayer.remainingSecondsFlow.collectAsState()
    val countdownSeconds = if (playerRemainingSeconds > 0 || UrgentAlarmPlayer.isAlertingFor(todoId)) {
        playerRemainingSeconds
    } else {
        60
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.75f))
            .padding(20.dp),
        contentAlignment = Alignment.Center
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .border(2.dp, Color(0xFFEF4444), RoundedCornerShape(20.dp)),
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 12.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // 顶部警报闪烁徽标
                Box(
                    modifier = Modifier
                        .size(64.dp)
                        .background(Color(0xFFFEE2E2), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Alarm,
                        contentDescription = "紧急待办警报",
                        tint = Color(0xFFDC2626),
                        modifier = Modifier.size(36.dp)
                    )
                }

                // 标题区
                Text(
                    text = "待办到期提醒",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFFDC2626)
                )

                // Vikunja标题卡片
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )

                        val displayDesc = stripSyncTag(description)
                        if (displayDesc.isNotBlank()) {
                            Text(
                                text = displayDesc,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        val formattedDueDate = DateTimeUtils.formatTodoDueDate(dueDate)
                        if (formattedDueDate.isNotBlank()) {
                            Text(
                                text = "截止时间: $formattedDueDate",
                                style = MaterialTheme.typography.labelMedium,
                                color = Color(0xFFDC2626),
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }

                // 60秒倒计时提示
                Text(
                    text = "正在提醒（${countdownSeconds}s 后转入通知栏）",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center
                )

                // 操作按钮组
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = onComplete,
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF16A34A)),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Default.Check, contentDescription = null)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("标为完成", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = onSnooze,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(Icons.Default.Snooze, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("稍后 10 分钟", fontSize = 13.sp)
                        }

                        OutlinedButton(
                            onClick = onDismiss,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("关闭提醒", fontSize = 13.sp)
                        }
                    }

                    if (onStartFocus != null) {
                        OutlinedButton(
                            onClick = onStartFocus,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(Icons.Default.Timer, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("开始专注（25 分钟）", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }
        }
    }
}
