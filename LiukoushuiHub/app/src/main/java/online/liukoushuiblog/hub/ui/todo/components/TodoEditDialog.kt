package online.liukoushuiblog.hub.ui.todo.components

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.os.Build
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import online.liukoushuiblog.hub.core.util.AutoStartHelper
import online.liukoushuiblog.hub.core.util.DateTimeUtils
import online.liukoushuiblog.hub.data.model.TodoItem
import online.liukoushuiblog.hub.data.model.TodoRecurrenceUtils
import online.liukoushuiblog.hub.data.model.displayDescription
import online.liukoushuiblog.hub.ui.todo.TodoDialogSubmitGate
import online.liukoushuiblog.hub.ui.todo.computeUpcomingSundayDateStr
import online.liukoushuiblog.hub.ui.todo.resolveDialogDueDateSubmission
import java.time.LocalDate
import java.util.Calendar
import java.util.Locale

@Composable
fun AddTodoDialog(
    initialDueDate: String = "",
    onDismiss: () -> Unit,
    onConfirm: (
        title: String,
        desc: String,
        priority: Int,
        dueDate: String?,
        isUrgent: Boolean,
        repeatAfter: Long,
        repeatMode: Int,
        onDone: (Boolean) -> Unit
    ) -> Unit
) {
    TodoFormDialog(
        dialogTitle = "新建待办事项",
        confirmLabel = "添加",
        saveableKey = "add_todo_$initialDueDate",
        initialTitle = "",
        initialDescription = "",
        initialPriority = 0,
        initialDueDate = initialDueDate,
        initialIsUrgent = false,
        initialRepeatAfter = 0L,
        initialRepeatMode = 0,
        onDismiss = onDismiss,
        onConfirm = onConfirm
    )
}

@Composable
fun EditTodoDialog(
    task: TodoItem,
    onDismiss: () -> Unit,
    onConfirm: (
        title: String,
        desc: String,
        priority: Int,
        dueDate: String?,
        isUrgent: Boolean,
        repeatAfter: Long,
        repeatMode: Int,
        onDone: (Boolean) -> Unit
    ) -> Unit
) {
    TodoFormDialog(
        dialogTitle = "编辑待办事项",
        confirmLabel = "保存",
        saveableKey = task.id,
        initialTitle = task.title,
        initialDescription = task.displayDescription,
        initialPriority = task.priority,
        initialDueDate = DateTimeUtils.formatTodoDueDate(task.dueDate),
        initialIsUrgent = task.isUrgent,
        initialRepeatAfter = task.repeatAfter,
        initialRepeatMode = task.repeatMode,
        onDismiss = onDismiss,
        onConfirm = onConfirm
    )
}

@Composable
private fun TodoFormDialog(
    dialogTitle: String,
    confirmLabel: String,
    saveableKey: Any,
    initialTitle: String,
    initialDescription: String,
    initialPriority: Int,
    initialDueDate: String,
    initialIsUrgent: Boolean,
    initialRepeatAfter: Long,
    initialRepeatMode: Int,
    onDismiss: () -> Unit,
    onConfirm: (
        title: String,
        desc: String,
        priority: Int,
        dueDate: String?,
        isUrgent: Boolean,
        repeatAfter: Long,
        repeatMode: Int,
        onDone: (Boolean) -> Unit
    ) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var overlayGranted by remember { mutableStateOf(AutoStartHelper.canDrawOverlays(context)) }
    var autoStartGranted by remember { mutableStateOf(AutoStartHelper.isAutoStartOrBatteryPermissionGranted(context)) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                overlayGranted = AutoStartHelper.canDrawOverlays(context)
                autoStartGranted = AutoStartHelper.isAutoStartOrBatteryPermissionGranted(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    var title by rememberSaveable(saveableKey) { mutableStateOf(initialTitle) }
    var description by rememberSaveable(saveableKey) { mutableStateOf(initialDescription) }
    var priority by rememberSaveable(saveableKey) { mutableIntStateOf(initialPriority) }
    var dueDate by rememberSaveable(saveableKey) { mutableStateOf(initialDueDate) }
    var dueDateError by rememberSaveable(saveableKey) { mutableStateOf<String?>(null) }
    var isUrgent by rememberSaveable(saveableKey) { mutableStateOf(initialIsUrgent) }
    var repeatAfter by rememberSaveable(saveableKey) { mutableLongStateOf(initialRepeatAfter) }
    var repeatMode by rememberSaveable(saveableKey) { mutableIntStateOf(initialRepeatMode) }
    var customDaysText by rememberSaveable(saveableKey) {
        val initDays = if (initialRepeatMode == 0 &&
            initialRepeatAfter > 0L &&
            initialRepeatAfter != TodoRecurrenceUtils.SECONDS_PER_DAY &&
            initialRepeatAfter != TodoRecurrenceUtils.SECONDS_PER_WEEK &&
            initialRepeatAfter % TodoRecurrenceUtils.SECONDS_PER_DAY == 0L
        ) {
            (initialRepeatAfter / TodoRecurrenceUtils.SECONDS_PER_DAY).toString()
        } else {
            ""
        }
        mutableStateOf(initDays)
    }
    var showCustomDaysInput by rememberSaveable(saveableKey) {
        mutableStateOf(customDaysText.isNotBlank())
    }
    var recurrenceError by rememberSaveable(saveableKey) { mutableStateOf<String?>(null) }
    val submitGate = remember(saveableKey) { TodoDialogSubmitGate() }

    val today = remember { LocalDate.now() }
    val todayStr = remember { today.toString() }
    val tomorrowStr = remember { today.plusDays(1).toString() }
    val sundayStr = remember { computeUpcomingSundayDateStr() }

    val calendar = Calendar.getInstance()
    var tempDate by remember { mutableStateOf("") }

    val timePickerDialog = TimePickerDialog(
        context,
        { _, hourOfDay, minute ->
            val date = tempDate.ifBlank {
                dueDate.substringBefore(" ").ifBlank { todayStr }
            }
            dueDate = String.format(Locale.getDefault(), "%s %02d:%02d", date, hourOfDay, minute)
            dueDateError = null
        },
        18,
        0,
        true
    )

    val datePickerDialog = DatePickerDialog(
        context,
        { _, year, month, dayOfMonth ->
            val picked = String.format(Locale.getDefault(), "%04d-%02d-%02d", year, month + 1, dayOfMonth)
            tempDate = picked
            dueDate = picked
            dueDateError = null
            timePickerDialog.show()
        },
        calendar.get(Calendar.YEAR),
        calendar.get(Calendar.MONTH),
        calendar.get(Calendar.DAY_OF_MONTH)
    )

    val handleUrgentToggle = { target: Boolean ->
        isUrgent = target
        if (target) {
            if (!AutoStartHelper.canDrawOverlays(context)) {
                AutoStartHelper.openOverlaySetting(context)
            } else if (!AutoStartHelper.isAutoStartOrBatteryPermissionGranted(context)) {
                if (!AutoStartHelper.isIgnoringBatteryOptimizations(context)) {
                    AutoStartHelper.requestIgnoreBatteryOptimizations(context)
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !AutoStartHelper.canScheduleExactAlarms(context)) {
                AutoStartHelper.openExactAlarmSetting(context)
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!submitGate.submitting) onDismiss() },
        title = { Text(dialogTitle) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("任务标题 *") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text("详细备注 (可选)") },
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth()
                )

                Text("优先级", style = MaterialTheme.typography.labelMedium)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val priorityOptions = listOf(
                        0 to "普通",
                        1 to "低优",
                        2 to "中优",
                        3 to "高优"
                    )
                    priorityOptions.forEach { (value, label) ->
                        FilterChip(
                            selected = priority == value,
                            onClick = {
                                priority = value
                                if (value == 3 && !isUrgent) {
                                    handleUrgentToggle(true)
                                }
                            },
                            label = { Text(label, fontSize = 11.sp) }
                        )
                    }
                }

                TodoDeadlineInputSection(
                    dueDate = dueDate,
                    dueDateError = dueDateError,
                    todayStr = todayStr,
                    tomorrowStr = tomorrowStr,
                    sundayStr = sundayStr,
                    onDueDateChange = {
                        dueDate = it
                        dueDateError = null
                    },
                    onOpenPicker = { datePickerDialog.show() }
                )

                TodoRecurrenceSection(
                    repeatAfter = repeatAfter,
                    repeatMode = repeatMode,
                    showCustomDaysInput = showCustomDaysInput,
                    customDaysText = customDaysText,
                    recurrenceError = recurrenceError,
                    onSelectPreset = { newAfter, newMode, isCustom ->
                        showCustomDaysInput = isCustom
                        recurrenceError = null
                        if (!isCustom) {
                            repeatAfter = newAfter
                            repeatMode = newMode
                            customDaysText = ""
                        }
                    },
                    onCustomDaysChange = { raw ->
                        customDaysText = raw.filter { it.isDigit() }.take(3)
                        recurrenceError = null
                        val days = customDaysText.toLongOrNull()
                        if (days != null && days > 0L) {
                            repeatAfter = days * TodoRecurrenceUtils.SECONDS_PER_DAY
                            repeatMode = TodoRecurrenceUtils.MODE_DEFAULT
                        }
                    }
                )

                Surface(
                    color = if (isUrgent) Color(0xFFFEE2E2).copy(alpha = 0.5f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { handleUrgentToggle(!isUrgent) },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = isUrgent,
                                onCheckedChange = { handleUrgentToggle(it) },
                                colors = CheckboxDefaults.colors(checkedColor = Color(0xFFDC2626))
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "全屏强提醒",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = if (isUrgent) Color(0xFFDC2626) else MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "到期亮屏唤醒、响铃与震动提醒（限时60秒）",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        if (isUrgent && (!overlayGranted || !autoStartGranted)) {
                            HorizontalDivider(
                                modifier = Modifier.padding(vertical = 6.dp),
                                color = Color(0xFFFECDD3)
                            )
                            if (!overlayGranted) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "需开启「悬浮窗/在其他应用上层显示」权限以在应用外显示",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Color(0xFFDC2626),
                                        modifier = Modifier.weight(1f)
                                    )
                                    FilledTonalButton(
                                        onClick = { AutoStartHelper.openOverlaySetting(context) },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                        modifier = Modifier.height(28.dp),
                                        colors = ButtonDefaults.filledTonalButtonColors(
                                            containerColor = Color(0xFFFEE2E2),
                                            contentColor = Color(0xFFDC2626)
                                        )
                                    ) {
                                        Text("去开启", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                                if (!autoStartGranted) {
                                    Spacer(modifier = Modifier.height(4.dp))
                                }
                            }

                            if (!autoStartGranted) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = if (AutoStartHelper.isXiaomi()) {
                                            "小米需开启「后台弹出界面」与自启动"
                                        } else {
                                            "需允许「${AutoStartHelper.getDeviceManufacturerLabel()}」自启动"
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Color(0xFFDC2626),
                                        modifier = Modifier.weight(1f)
                                    )
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        FilledTonalButton(
                                            onClick = {
                                                AutoStartHelper.setAutoStartConfigured(context, true)
                                                autoStartGranted = true
                                                if (AutoStartHelper.isXiaomi()) {
                                                    AutoStartHelper.openMiuiPermissionEditor(context)
                                                } else {
                                                    AutoStartHelper.openAutoStartSetting(context)
                                                }
                                            },
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                            modifier = Modifier.height(28.dp),
                                            colors = ButtonDefaults.filledTonalButtonColors(
                                                containerColor = Color(0xFFFEE2E2),
                                                contentColor = Color(0xFFDC2626)
                                            )
                                        ) {
                                            Text("一键配置", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                        }
                                        TextButton(
                                            onClick = {
                                                AutoStartHelper.setAutoStartConfigured(context, true)
                                                autoStartGranted = true
                                            },
                                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                                            modifier = Modifier.height(28.dp)
                                        ) {
                                            Text("已开启", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TodoDialogConfirmButton(
                label = confirmLabel,
                submitting = submitGate.submitting,
                enabled = title.isNotBlank() && !submitGate.submitting,
                onClick = {
                    val (parsedDueDate, deadlineError) = resolveDialogDueDateSubmission(dueDate)
                    if (deadlineError != null) {
                        dueDateError = deadlineError
                        return@TodoDialogConfirmButton
                    }
                    if (showCustomDaysInput) {
                        val days = customDaysText.toLongOrNull()
                        if (days == null || days <= 0L) {
                            recurrenceError = "请输入大于 0 的重复天数"
                            return@TodoDialogConfirmButton
                        }
                        repeatAfter = days * TodoRecurrenceUtils.SECONDS_PER_DAY
                        repeatMode = TodoRecurrenceUtils.MODE_DEFAULT
                    }
                    if (!submitGate.tryBegin(title)) return@TodoDialogConfirmButton
                    onConfirm(
                        title.trim(),
                        description.trim(),
                        priority,
                        parsedDueDate,
                        isUrgent,
                        repeatAfter,
                        repeatMode
                    ) {
                        submitGate.finish()
                    }
                }
            )
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !submitGate.submitting) {
                Text("取消")
            }
        }
    )
}

@Composable
private fun TodoRecurrenceSection(
    repeatAfter: Long,
    repeatMode: Int,
    showCustomDaysInput: Boolean,
    customDaysText: String,
    recurrenceError: String?,
    onSelectPreset: (repeatAfter: Long, repeatMode: Int, isCustom: Boolean) -> Unit,
    onCustomDaysChange: (String) -> Unit
) {
    Text("重复周期", style = MaterialTheme.typography.labelMedium)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        val isNone = !showCustomDaysInput && !TodoRecurrenceUtils.isRecurring(repeatAfter, repeatMode)
        val isDaily = !showCustomDaysInput && repeatMode == 0 && repeatAfter == TodoRecurrenceUtils.SECONDS_PER_DAY
        val isWeekly = !showCustomDaysInput && repeatMode == 0 && repeatAfter == TodoRecurrenceUtils.SECONDS_PER_WEEK
        val isMonthly = !showCustomDaysInput && repeatMode == TodoRecurrenceUtils.MODE_MONTH

        FilterChip(
            selected = isNone,
            onClick = { onSelectPreset(0L, 0, false) },
            label = { Text("不重复", fontSize = 11.sp) }
        )
        FilterChip(
            selected = isDaily,
            onClick = { onSelectPreset(TodoRecurrenceUtils.SECONDS_PER_DAY, 0, false) },
            label = { Text("每天", fontSize = 11.sp) }
        )
        FilterChip(
            selected = isWeekly,
            onClick = { onSelectPreset(TodoRecurrenceUtils.SECONDS_PER_WEEK, 0, false) },
            label = { Text("每周", fontSize = 11.sp) }
        )
        FilterChip(
            selected = isMonthly,
            onClick = { onSelectPreset(0L, TodoRecurrenceUtils.MODE_MONTH, false) },
            label = { Text("每月", fontSize = 11.sp) }
        )
        FilterChip(
            selected = showCustomDaysInput || (!isNone && !isDaily && !isWeekly && !isMonthly),
            onClick = { onSelectPreset(repeatAfter, repeatMode, true) },
            label = { Text("每 N 天", fontSize = 11.sp) }
        )
    }

    if (showCustomDaysInput) {
        OutlinedTextField(
            value = customDaysText,
            onValueChange = onCustomDaysChange,
            label = { Text("自定义间隔天数 (例如 3 表示每 3 天)") },
            singleLine = true,
            isError = recurrenceError != null,
            supportingText = recurrenceError?.let { msg -> { Text(msg) } },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun TodoDeadlineInputSection(
    dueDate: String,
    dueDateError: String?,
    todayStr: String,
    tomorrowStr: String,
    sundayStr: String,
    onDueDateChange: (String) -> Unit,
    onOpenPicker: () -> Unit
) {
    Text("快捷提醒时间预设", style = MaterialTheme.typography.labelMedium)
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        AssistChip(
            onClick = { onDueDateChange("$todayStr 18:00") },
            label = { Text("今天 18:00", fontSize = 11.sp) }
        )
        AssistChip(
            onClick = { onDueDateChange("$tomorrowStr 09:00") },
            label = { Text("明天 09:00", fontSize = 11.sp) }
        )
        AssistChip(
            onClick = { onDueDateChange("$sundayStr 20:00") },
            label = { Text("周日 20:00", fontSize = 11.sp) }
        )
    }

    OutlinedTextField(
        value = dueDate,
        onValueChange = onDueDateChange,
        label = { Text("截止/提醒时间 (如 2026-11-04 18:00)") },
        placeholder = { Text("格式: YYYY-MM-DD HH:mm") },
        isError = dueDateError != null,
        supportingText = dueDateError?.let { msg -> { Text(msg) } },
        trailingIcon = {
            Row {
                if (dueDate.isNotBlank()) {
                    IconButton(onClick = { onDueDateChange("") }) {
                        Icon(Icons.Default.Clear, contentDescription = "清除时间")
                    }
                }
                IconButton(onClick = onOpenPicker) {
                    Icon(Icons.Default.DateRange, contentDescription = "选择日期时间")
                }
            }
        },
        singleLine = true,
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun TodoDialogConfirmButton(
    label: String,
    submitting: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Button(
        onClick = onClick,
        enabled = enabled
    ) {
        if (submitting) {
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 2.dp
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text("提交中...")
        } else {
            Text(label)
        }
    }
}
