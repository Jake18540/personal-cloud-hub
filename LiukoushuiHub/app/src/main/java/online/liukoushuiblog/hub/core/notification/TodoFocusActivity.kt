package online.liukoushuiblog.hub.core.notification

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import online.liukoushuiblog.hub.core.database.TodoDao
import online.liukoushuiblog.hub.core.database.toDomain
import online.liukoushuiblog.hub.core.util.TodoChecklistParser
import online.liukoushuiblog.hub.data.repository.TodoRepository
import online.liukoushuiblog.hub.ui.theme.LiukoushuiHubTheme
import javax.inject.Inject

/**
 * 极简 Graphite 番茄专注计时页面：
 * 支持 15/25/45 分钟预设、暂停/恢复、加时 5 分钟与专注完成后一键标为已完成（周期任务自动顺延）。
 */
@AndroidEntryPoint
class TodoFocusActivity : ComponentActivity() {

    @Inject
    lateinit var todoDao: TodoDao

    @Inject
    lateinit var todoRepository: TodoRepository

    @Inject
    lateinit var alarmScheduler: TodoAlarmScheduler

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        startOrResumeFromIntent(intent)

        setContent {
            LiukoushuiHubTheme {
                val timerState by FocusTimerCoordinator.state.collectAsState()
                TodoFocusScreen(
                    state = timerState,
                    onSelectDuration = { mins ->
                        val targetId = timerState.todoId.takeIf { it > 0 } ?: intent.getLongExtra(TodoNotificationHelper.EXTRA_TODO_ID, -1L)
                        val title = timerState.todoTitle.ifBlank { intent.getStringExtra(TodoNotificationHelper.EXTRA_TODO_TITLE).orEmpty() }
                        FocusTimerCoordinator.start(this, targetId, title, mins)
                    },
                    onTogglePause = { FocusTimerCoordinator.togglePause(this) },
                    onAddFiveMinutes = { FocusTimerCoordinator.addMinutes(this, 5) },
                    onStopAndExit = {
                        FocusTimerCoordinator.stop(this)
                        finish()
                    },
                    onBack = { finish() },
                    onCompleteTask = {
                        val intentTodoId = intent?.getLongExtra(TodoNotificationHelper.EXTRA_TODO_ID, -1L) ?: -1L
                        val targetId = timerState.todoId.takeIf { it != -1L } ?: intentTodoId
                        lifecycleScope.launch {
                            val entity = withContext(Dispatchers.IO) {
                                if (targetId != -1L) todoDao.getTodoById(targetId) else null
                            }
                            if (entity != null && !entity.done) {
                                todoRepository.toggleTaskDone(entity.toDomain()).fold(
                                    onSuccess = {
                                        UrgentAlarmPlayer.stopIfActiveFor(entity.id)
                                        TodoNotificationHelper.cancelNotification(this@TodoFocusActivity, entity.id)
                                        LiveUpdateCapsuleAdapter.cancelDdlCapsuleIfShowingTodo(this@TodoFocusActivity, entity.id)
                                        alarmScheduler.cancelAllForTodo(entity.id)
                                        FocusTimerCoordinator.stop(this@TodoFocusActivity)
                                        val msg = if (entity.repeatAfter > 0 || entity.repeatMode > 0) {
                                            "已完成本期专注，周期任务已自动顺延"
                                        } else {
                                            "待办已标为完成，辛苦啦"
                                        }
                                        Toast.makeText(this@TodoFocusActivity, msg, Toast.LENGTH_SHORT).show()
                                        finish()
                                    },
                                    onFailure = { err ->
                                        Toast.makeText(
                                            this@TodoFocusActivity,
                                            "标记完成失败: ${err.localizedMessage ?: "请重试"}",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                )
                            } else {
                                FocusTimerCoordinator.stop(this@TodoFocusActivity)
                                val tip = if (entity == null && targetId != -1L) {
                                    "未找到对应待办（可能已删除或同步变更），已结束专注"
                                } else {
                                    "已结束本次专注"
                                }
                                Toast.makeText(this@TodoFocusActivity, tip, Toast.LENGTH_SHORT).show()
                                finish()
                            }
                        }
                    }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        FocusTimerCoordinator.restoreSessionIfNeeded(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        startOrResumeFromIntent(intent)
    }

    private fun startOrResumeFromIntent(targetIntent: Intent?) {
        FocusTimerCoordinator.restoreSessionIfNeeded(this)
        if (targetIntent == null) return
        val todoId = targetIntent.getLongExtra(TodoNotificationHelper.EXTRA_TODO_ID, -1L)
        val title = targetIntent.getStringExtra(TodoNotificationHelper.EXTRA_TODO_TITLE).orEmpty().ifBlank { "专注待办" }
        val duration = targetIntent.getIntExtra(EXTRA_DURATION_MINUTES, 25)
        val fromCompleted = targetIntent.getBooleanExtra(FocusTimerCoordinator.EXTRA_FOCUS_COMPLETED, false)
        val current = FocusTimerCoordinator.state.value
        if (fromCompleted && current.status == FocusTimerStatus.IDLE) {
            FocusTimerCoordinator.showCompletedFromNotification(todoId, title)
        } else if (current.status == FocusTimerStatus.IDLE || (todoId != -1L && current.todoId != todoId)) {
            FocusTimerCoordinator.start(this, todoId, title, duration)
        }
        if (todoId != -1L) {
            lifecycleScope.launch {
                val entity = withContext(Dispatchers.IO) { todoDao.getTodoById(todoId) }
                if (entity != null) {
                    val summary = TodoChecklistParser.parse(entity.description)
                    FocusTimerCoordinator.updateChecklistProgress(
                        this@TodoFocusActivity,
                        completed = summary.completedCount,
                        total = summary.totalCount
                    )
                }
            }
        }
    }

    companion object {
        const val EXTRA_DURATION_MINUTES = "EXTRA_DURATION_MINUTES"

        fun createIntent(context: Context, todoId: Long, todoTitle: String, durationMinutes: Int = 25): Intent {
            return Intent(context, TodoFocusActivity::class.java).apply {
                putExtra(TodoNotificationHelper.EXTRA_TODO_ID, todoId)
                putExtra(TodoNotificationHelper.EXTRA_TODO_TITLE, todoTitle)
                putExtra(EXTRA_DURATION_MINUTES, durationMinutes)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TodoFocusScreen(
    state: FocusTimerState,
    onSelectDuration: (Int) -> Unit,
    onTogglePause: () -> Unit,
    onAddFiveMinutes: () -> Unit,
    onStopAndExit: () -> Unit,
    onBack: () -> Unit,
    onCompleteTask: () -> Unit
) {
    val progress = FocusTimerCoordinator.computeProgress(state.totalSeconds, state.remainingSeconds)
    val selectedMins = state.totalSeconds / 60

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("专注计时", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回后台运行")
                    }
                },
                actions = {
                    TextButton(onClick = onStopAndExit) {
                        Text("结束", color = MaterialTheme.colorScheme.error)
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 24.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Timer,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = when (state.status) {
                                FocusTimerStatus.RUNNING -> "番茄专注进行中"
                                FocusTimerStatus.PAUSED -> "已暂停"
                                FocusTimerStatus.COMPLETED -> "专注已完成"
                                FocusTimerStatus.IDLE -> "准备开始"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                Text(
                    text = state.todoTitle.ifBlank { "当前任务" },
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                )
            }

            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(240.dp)
            ) {
                CircularProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxSize(),
                    strokeWidth = 10.dp,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant
                )
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = FocusTimerCoordinator.formatCountdown(state.remainingSeconds),
                        fontSize = 46.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "目标 ${state.totalSeconds / 60} 分钟",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.outline
                    )
                }
            }

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(15, 25, 45).forEach { mins ->
                        FilterChip(
                            selected = selectedMins == mins,
                            onClick = { onSelectDuration(mins) },
                            label = { Text("${mins}分钟") }
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = onTogglePause,
                        enabled = state.status == FocusTimerStatus.RUNNING || state.status == FocusTimerStatus.PAUSED,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = if (state.status == FocusTimerStatus.PAUSED) Icons.Default.PlayArrow else Icons.Default.Pause,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(if (state.status == FocusTimerStatus.PAUSED) "继续" else "暂停")
                    }

                    OutlinedButton(
                        onClick = onAddFiveMinutes,
                        enabled = state.status != FocusTimerStatus.IDLE,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("+5 分钟")
                    }
                }

                Button(
                    onClick = onCompleteTask,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("结束专注并标为已完成", fontWeight = FontWeight.Bold)
                }

                OutlinedButton(
                    onClick = onStopAndExit,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("仅停止计时并返回")
                }
            }
        }
    }
}
