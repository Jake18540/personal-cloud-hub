package online.liukoushuiblog.hub.ui.auth

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PersonOutline
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import java.io.ByteArrayOutputStream
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.FragmentActivity
import online.liukoushuiblog.hub.core.security.HubAccountVault
import online.liukoushuiblog.hub.core.security.HubAuthPhase
import online.liukoushuiblog.hub.core.security.HubServiceKind
import online.liukoushuiblog.hub.core.security.HubServiceTokens
import online.liukoushuiblog.hub.core.security.ServiceConnectionState

@Composable
fun UnifiedLoginScreen(
    state: HubAuthUiState,
    activity: FragmentActivity?,
    onCreateAccount: (username: String, password: String, confirm: String) -> Unit,
    onLoginWithPassword: (username: String, password: String) -> Unit,
    onToggleRememberLogin: (Boolean) -> Unit,
    onTriggerBiometric: (FragmentActivity, Boolean) -> Unit,
    onResetWithRecoveryCode: (recoveryCode: String, newPassword: String, confirm: String) -> Unit,
    onConfirmRecoveryCodeSaved: () -> Unit,
    onSaveAndVerifyTokens: (HubServiceTokens, finishWizard: Boolean) -> Unit,
    onSkipTokenWizard: () -> Unit,
    onApplyAccount: () -> Unit = {},
    onRequestApplyEmailCode: (email: String) -> Unit = {},
    onVerifyApplyEmailCode: (email: String, code: String) -> Unit = { _, _ -> },
    onSubmitAccountApplication: (username: String, email: String, password: String, appName: String, color: String, purpose: String) -> Unit = { _, _, _, _, _, _ -> },
    onUploadApplyIcon: (email: String, pngBytes: ByteArray) -> Unit = { _, _ -> },
    onResetApplyDialog: () -> Unit = {},
    onRequestServerPasswordReset: (username: String) -> Unit = {},
    onConfirmServerPasswordReset: (username: String, code: String, newPassword: String, confirm: String) -> Unit = { _, _, _, _ -> },
    onResetServerPasswordDialog: () -> Unit = {},
    initialTokens: HubServiceTokens,
    darkTheme: Boolean = isSystemInDarkTheme()
) {
    val bgColor = if (darkTheme) Color(0xFF0A0C10) else Color(0xFFF3F5FA)
    val cardColor = if (darkTheme) Color(0xFF171C26) else Color.White
    val fieldBgColor = if (darkTheme) Color(0xFF10141C) else Color(0xFFF7F9FC)
    val borderColor = if (darkTheme) Color(0xFF283142) else Color(0xFFDCE2EC)
    val primaryText = if (darkTheme) Color(0xFFF1F5FB) else Color(0xFF161B26)
    val mutedText = if (darkTheme) Color(0xFF8B97AC) else Color(0xFF606D82)
    val accentBlue = Color(0xFF5D84C8)

    if (state.phase == HubAuthPhase.UNLOCKED && state.pendingRecoveryCodeToSave == null && state.needsTokenSetupWizard) {
        FirstTimeServiceTokenWizard(
            initialTokens = initialTokens,
            state = state,
            darkTheme = darkTheme,
            onSaveAndVerify = onSaveAndVerifyTokens,
            onSkip = onSkipTokenWizard
        )
        return
    }

    var username by rememberSaveable { mutableStateOf(state.username) }
    var password by rememberSaveable { mutableStateOf("") }
    var confirmPassword by rememberSaveable { mutableStateOf("") }
    var showPassword by rememberSaveable { mutableStateOf(false) }
    var showForgotDialog by rememberSaveable { mutableStateOf(false) }
    var showApplyDialog by rememberSaveable { mutableStateOf(false) }
    var localAdminSetupMode by rememberSaveable { mutableStateOf(false) }
    var autoBiometricPrompted by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(state.phase, state.rememberLogin, state.hasQuickUnlockSession) {
        if (state.phase == HubAuthPhase.LOCKED &&
            state.rememberLogin &&
            state.hasQuickUnlockSession &&
            state.lockoutRemainingSeconds <= 0L &&
            !autoBiometricPrompted &&
            activity != null
        ) {
            autoBiometricPrompted = true
            onTriggerBiometric(activity, true)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(bgColor)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(modifier = Modifier.height(24.dp))

            HubBrandAvatar(modifier = Modifier.size(84.dp))

            Spacer(modifier = Modifier.height(18.dp))

            Text(
                text = "LiuKoushuiHub",
                fontSize = 27.sp,
                fontWeight = FontWeight.Bold,
                color = primaryText
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "登录到你的空间",
                fontSize = 14.sp,
                color = mutedText
            )

            Spacer(modifier = Modifier.height(30.dp))

            // 主登录 / 初始化卡片（默认始终直接呈现账号密码登录页；管理员首次可选切换本地初始化）
            val isAdminLocalCreate = state.phase == HubAuthPhase.NEEDS_SETUP && localAdminSetupMode
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, borderColor, RoundedCornerShape(22.dp)),
                color = cardColor,
                shape = RoundedCornerShape(22.dp)
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    OutlinedTextField(
                        value = if (isAdminLocalCreate) HubAccountVault.HUB_ADMIN_USERNAME else username,
                        onValueChange = { if (!isAdminLocalCreate) username = it },
                        readOnly = isAdminLocalCreate,
                        singleLine = true,
                        label = { Text("账号") },
                        placeholder = { Text("请输入账号") },
                        leadingIcon = {
                            Icon(Icons.Default.PersonOutline, contentDescription = null, tint = mutedText)
                        },
                        shape = RoundedCornerShape(14.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = fieldBgColor,
                            unfocusedContainerColor = fieldBgColor,
                            focusedBorderColor = accentBlue,
                            unfocusedBorderColor = borderColor
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        singleLine = true,
                        label = {
                            Text(if (isAdminLocalCreate) "设置主密码（至少 8 位）" else "密码")
                        },
                        placeholder = { Text("请输入密码") },
                        leadingIcon = {
                            Icon(Icons.Default.Lock, contentDescription = null, tint = mutedText)
                        },
                        trailingIcon = {
                            IconButton(onClick = { showPassword = !showPassword }) {
                                Icon(
                                    imageVector = if (showPassword) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                    contentDescription = "切换密码可见性",
                                    tint = mutedText
                                )
                            }
                        },
                        visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        shape = RoundedCornerShape(14.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = fieldBgColor,
                            unfocusedContainerColor = fieldBgColor,
                            focusedBorderColor = accentBlue,
                            unfocusedBorderColor = borderColor
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )

                    if (isAdminLocalCreate) {
                        OutlinedTextField(
                            value = confirmPassword,
                            onValueChange = { confirmPassword = it },
                            singleLine = true,
                            label = { Text("确认主密码") },
                            placeholder = { Text("再次输入主密码") },
                            leadingIcon = {
                                Icon(Icons.Default.Lock, contentDescription = null, tint = mutedText)
                            },
                            visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            shape = RoundedCornerShape(14.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedContainerColor = fieldBgColor,
                                unfocusedContainerColor = fieldBgColor,
                                focusedBorderColor = accentBlue,
                                unfocusedBorderColor = borderColor
                            ),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.clickable { onToggleRememberLogin(!state.rememberLogin) }
                        ) {
                            Checkbox(
                                checked = state.rememberLogin,
                                onCheckedChange = onToggleRememberLogin,
                                colors = CheckboxDefaults.colors(checkedColor = accentBlue)
                            )
                            Text("记住登录", fontSize = 13.5.sp, color = primaryText)
                        }
                        if (!isAdminLocalCreate) {
                            TextButton(onClick = {
                                onResetServerPasswordDialog()
                                showForgotDialog = true
                            }) {
                                Text("忘记密码", fontSize = 13.5.sp, color = accentBlue)
                            }
                        }
                    }

                    if (!state.errorMessage.isNullOrBlank()) {
                        Surface(
                            color = MaterialTheme.colorScheme.error.copy(alpha = 0.14f),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = state.errorMessage,
                                color = MaterialTheme.colorScheme.error,
                                fontSize = 12.5.sp,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                            )
                        }
                    }

                    if (state.lockoutRemainingSeconds > 0L) {
                        Text(
                            text = "安全冷却中：剩余 ${state.lockoutRemainingSeconds} 秒",
                            color = MaterialTheme.colorScheme.error,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }

                    val canSubmit = state.lockoutRemainingSeconds <= 0L && password.isNotEmpty()
                    val gradientBrush = Brush.horizontalGradient(
                        colors = listOf(Color(0xFF4B638E), Color(0xFF6B8CC4))
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (canSubmit) gradientBrush else Brush.horizontalGradient(listOf(Color(0xFF333B4A), Color(0xFF333B4A))))
                            .clickable(enabled = canSubmit) {
                                if (isAdminLocalCreate) {
                                    onCreateAccount(HubAccountVault.HUB_ADMIN_USERNAME, password, confirmPassword)
                                } else {
                                    onLoginWithPassword(username, password)
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (isAdminLocalCreate) "初始化管理员本地库" else "登录",
                            color = Color.White,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("还没有账号？", fontSize = 13.sp, color = mutedText)
                TextButton(onClick = {
                    onResetApplyDialog()
                    onApplyAccount()
                    showApplyDialog = true
                }) {
                    Text("申请账号 >", fontSize = 13.sp, color = accentBlue, fontWeight = FontWeight.Medium)
                }
            }
            if (state.phase == HubAuthPhase.NEEDS_SETUP) {
                TextButton(onClick = { localAdminSetupMode = !localAdminSetupMode }) {
                    Text(
                        text = if (localAdminSetupMode) "返回账号密码登录 >" else "管理员首次本地初始化 >",
                        fontSize = 12.sp,
                        color = mutedText
                    )
                }
            }

            if (state.phase == HubAuthPhase.LOCKED) {
                Spacer(modifier = Modifier.height(24.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(0.86f),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    HorizontalDivider(modifier = Modifier.weight(1f), color = borderColor)
                    Text(
                        text = "  或  ",
                        fontSize = 13.sp,
                        color = mutedText
                    )
                    HorizontalDivider(modifier = Modifier.weight(1f), color = borderColor)
                }

                Spacer(modifier = Modifier.height(22.dp))

                Surface(
                    shape = CircleShape,
                    color = cardColor,
                    modifier = Modifier
                        .size(66.dp)
                        .border(1.dp, borderColor, CircleShape)
                        .clip(CircleShape)
                        .clickable(enabled = state.lockoutRemainingSeconds <= 0L && activity != null) {
                            activity?.let { onTriggerBiometric(it, false) }
                        }
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Default.Fingerprint,
                            contentDescription = "指纹登录",
                            tint = accentBlue,
                            modifier = Modifier.size(34.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = "指纹登录",
                    fontSize = 13.sp,
                    color = mutedText
                )
            }

            Spacer(modifier = Modifier.weight(1f, fill = true))
            Spacer(modifier = Modifier.height(28.dp))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.VerifiedUser,
                    contentDescription = null,
                    tint = mutedText,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = "凭据保存在本机安全存储",
                    fontSize = 12.5.sp,
                    color = mutedText
                )
            }
        }
    }

    state.pendingRecoveryCodeToSave?.let { code ->
        RecoveryCodeDialog(
            recoveryCode = code,
            onConfirmed = onConfirmRecoveryCodeSaved
        )
    }

    if (showForgotDialog) {
        ForgotPasswordRecoveryDialog(
            state = state,
            initialUsername = username,
            allowLocalRecovery = state.phase == HubAuthPhase.LOCKED,
            onDismiss = { showForgotDialog = false },
            onRequestServerReset = onRequestServerPasswordReset,
            onConfirmServerReset = onConfirmServerPasswordReset,
            onLocalReset = { rec, np, cp ->
                onResetWithRecoveryCode(rec, np, cp)
                if (state.errorMessage == null) {
                    showForgotDialog = false
                }
            }
        )
    }

    if (showApplyDialog) {
        ApplyFriendAccountDialog(
            state = state,
            onDismiss = { showApplyDialog = false },
            onRequestCode = onRequestApplyEmailCode,
            onVerifyCode = onVerifyApplyEmailCode,
            onUploadIcon = onUploadApplyIcon,
            onSubmit = onSubmitAccountApplication
        )
    }
}

@Composable
private fun ApplyFriendAccountDialog(
    state: HubAuthUiState,
    onDismiss: () -> Unit,
    onRequestCode: (String) -> Unit,
    onVerifyCode: (String, String) -> Unit,
    onUploadIcon: (String, ByteArray) -> Unit,
    onSubmit: (username: String, email: String, password: String, appName: String, color: String, purpose: String) -> Unit
) {
    val context = LocalContext.current
    var email by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var passwordVisible by remember { mutableStateOf(false) }
    var appName by remember { mutableStateOf(username) }
    var color by remember { mutableStateOf("#4F6BFF") }
    var purpose by remember { mutableStateOf("") }
    var previewBitmap by remember { mutableStateOf<Bitmap?>(null) }
    val presetColors = listOf("#4F6BFF", "#0EA5E9", "#10B981", "#F59E0B", "#EF4444", "#8B5CF6", "#EC4899")
    val iconPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            val cropped = runCatching {
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    BitmapFactory.decodeStream(stream)?.let { raw ->
                        val side = minOf(raw.width, raw.height)
                        val left = (raw.width - side) / 2
                        val top = (raw.height - side) / 2
                        val square = Bitmap.createBitmap(raw, left, top, side, side)
                        Bitmap.createScaledBitmap(square, 256, 256, true)
                    }
                }
            }.getOrNull()
            if (cropped != null) {
                previewBitmap = cropped
                val out = ByteArrayOutputStream()
                cropped.compress(Bitmap.CompressFormat.PNG, 95, out)
                onUploadIcon(email, out.toByteArray())
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("申请专属云中枢账号") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    "通过邮箱验证后提交开通申请，审批通过将为您生成独立专属端与隔离数据空间。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    "待办数据库：审批通过后，首次进入「待办」页时可选择「主数据库（与主账号共用）」或「私有数据库（首次登录自动创建待办账号）」。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = email,
                        onValueChange = { email = it },
                        label = { Text("邮箱地址") },
                        singleLine = true,
                        enabled = !state.applyEmailVerified && !state.applyBusy,
                        modifier = Modifier.weight(1f)
                    )
                    if (!state.applyEmailVerified) {
                        OutlinedButton(
                            onClick = { onRequestCode(email) },
                            enabled = !state.applyBusy && email.contains("@")
                        ) { Text("发码") }
                    }
                }
                if (!state.applyEmailVerified) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = code,
                            onValueChange = { code = it },
                            label = { Text("6 位验证码") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        Button(
                            onClick = { onVerifyCode(email, code) },
                            enabled = !state.applyBusy && code.trim().length >= 4
                        ) { Text("验证") }
                    }
                } else if (!state.applyCompleted) {
                    OutlinedTextField(
                        value = username,
                        onValueChange = { newName ->
                            if (appName.isBlank() || appName == username) appName = newName
                            username = newName
                        },
                        label = { Text("申请用户名（字母/数字/_/-）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text("设置登录密码（至少 8 位）") },
                        singleLine = true,
                        visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        trailingIcon = {
                            IconButton(onClick = { passwordVisible = !passwordVisible }) {
                                Icon(
                                    imageVector = if (passwordVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                    contentDescription = if (passwordVisible) "隐藏密码" else "显示密码"
                                )
                            }
                        },
                        isError = password.isNotEmpty() && password.length < 8,
                        supportingText = if (password.isNotEmpty() && password.length < 8) {
                            { Text("密码长度需至少 8 位") }
                        } else null,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = confirmPassword,
                        onValueChange = { confirmPassword = it },
                        label = { Text("确认登录密码") },
                        singleLine = true,
                        visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        isError = confirmPassword.isNotEmpty() && confirmPassword != password,
                        supportingText = if (confirmPassword.isNotEmpty() && confirmPassword != password) {
                            { Text("两次输入的密码不一致") }
                        } else null,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = appName,
                        onValueChange = { appName = it },
                        label = { Text("专属应用名称（仅应用内显示，默认同用户名）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        previewBitmap?.let { bmp ->
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = "图标预览",
                                modifier = Modifier.size(44.dp).clip(RoundedCornerShape(10.dp))
                            )
                        }
                        OutlinedButton(
                            onClick = { iconPicker.launch("image/*") },
                            enabled = !state.applyIconUploading && !state.applyBusy,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(
                                when {
                                    state.applyIconUploading -> "正在裁剪上传..."
                                    state.applyIconPath.isNotBlank() -> "更换定制图标（已上传）"
                                    else -> "上传图标（自动裁剪正方形）"
                                }
                            )
                        }
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        presetColors.forEach { hex ->
                            val swatch = online.liukoushuiblog.hub.ui.theme.parseBrandAccentColor(hex) ?: Color(0xFF4F6BFF)
                            val selected = color.equals(hex, ignoreCase = true)
                            Box(
                                modifier = Modifier
                                    .size(26.dp)
                                    .clip(CircleShape)
                                    .background(swatch)
                                    .border(
                                        width = if (selected) 2.5.dp else 1.dp,
                                        color = if (selected) MaterialTheme.colorScheme.onSurface else Color.Transparent,
                                        shape = CircleShape
                                    )
                                    .clickable { color = hex }
                            )
                        }
                    }
                    OutlinedTextField(
                        value = color,
                        onValueChange = { color = it },
                        label = { Text("主题色（如 #4F6BFF）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = purpose,
                        onValueChange = { purpose = it },
                        label = { Text("使用场景说明") },
                        maxLines = 2,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                state.applyStatusMessage?.let { msg ->
                    Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
                state.applyErrorMessage?.let { err ->
                    Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            if (state.applyEmailVerified && !state.applyCompleted) {
                Button(
                    onClick = { onSubmit(username, email, password, appName, color, purpose) },
                    enabled = !state.applyBusy && !state.applyIconUploading &&
                        username.isNotBlank() && password.length >= 8 && password == confirmPassword
                ) { Text("提交申请") }
            } else {
                TextButton(onClick = onDismiss) { Text("关闭") }
            }
        },
        dismissButton = {
            if (state.applyEmailVerified && !state.applyCompleted) {
                TextButton(onClick = onDismiss) { Text("取消") }
            }
        }
    )
}

@Composable
internal fun HubBrandAvatar(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .clip(CircleShape)
            .border(2.dp, Color(0xFF4F6488), CircleShape)
            .background(
                Brush.verticalGradient(
                    colors = listOf(Color(0xFF282C54), Color(0xFF4F558A), Color(0xFF1A2238))
                )
            ),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            drawCircle(
                color = Color(0xFFE7EEFF),
                radius = w * 0.085f,
                center = Offset(w * 0.56f, h * 0.27f)
            )
            val backPeak = Path().apply {
                moveTo(0f, h * 0.80f)
                lineTo(w * 0.34f, h * 0.44f)
                lineTo(w * 0.65f, h * 0.70f)
                lineTo(w * 0.84f, h * 0.50f)
                lineTo(w, h * 0.72f)
                lineTo(w, h)
                lineTo(0f, h)
                close()
            }
            drawPath(backPeak, color = Color(0xFF2E3C66))
            val frontPeak = Path().apply {
                moveTo(0f, h * 0.90f)
                lineTo(w * 0.22f, h * 0.64f)
                lineTo(w * 0.48f, h * 0.82f)
                lineTo(w * 0.76f, h * 0.58f)
                lineTo(w, h * 0.84f)
                lineTo(w, h)
                lineTo(0f, h)
                close()
            }
            drawPath(frontPeak, color = Color(0xFF162038))
        }
    }
}

@Composable
private fun RecoveryCodeDialog(
    recoveryCode: String,
    onConfirmed: () -> Unit
) {
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = { /* 强制用户确认已备份恢复码 */ },
        title = { Text("请立即备份主账号恢复码") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "恢复码仅在本页面展示一次，不会上传云端或写入日志。建议立即复制保存至 Vaultwarden。忘记主密码时凭此码重置（重置将清空旧服务 Token）。",
                    style = MaterialTheme.typography.bodySmall
                )
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = recoveryCode,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = {
                            clipboard.setText(AnnotatedString(recoveryCode))
                            copied = true
                        }) {
                            Icon(Icons.Default.ContentCopy, contentDescription = "复制恢复码")
                        }
                    }
                }
                if (copied) {
                    Text(
                        "已复制到剪贴板，请粘入 Vaultwarden 后妥善清剪贴板",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        },
        confirmButton = {
            Button(onClick = onConfirmed) {
                Text("我已保存至 Vaultwarden")
            }
        }
    )
}

@Composable
private fun ForgotPasswordRecoveryDialog(
    state: HubAuthUiState,
    initialUsername: String,
    allowLocalRecovery: Boolean,
    onDismiss: () -> Unit,
    onRequestServerReset: (username: String) -> Unit,
    onConfirmServerReset: (username: String, code: String, newPassword: String, confirmPassword: String) -> Unit,
    onLocalReset: (recoveryCode: String, newPassword: String, confirmPassword: String) -> Unit
) {
    var useLocalRecovery by remember { mutableStateOf(false) }
    var targetUsername by remember { mutableStateOf(initialUsername) }
    var emailCode by remember { mutableStateOf("") }
    var recoveryCode by remember { mutableStateOf("") }
    var newPassword by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (useLocalRecovery) "恢复码重置本地主密码" else "邮箱验证码找回密码") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (allowLocalRecovery) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = !useLocalRecovery,
                            onClick = { useLocalRecovery = false },
                            label = { Text("云端邮箱找回") }
                        )
                        FilterChip(
                            selected = useLocalRecovery,
                            onClick = { useLocalRecovery = true },
                            label = { Text("本地恢复码") }
                        )
                    }
                }
                if (!useLocalRecovery) {
                    Text(
                        "输入账号后发送验证码至绑定邮箱，校验通过即刻重置密码并吊销全部旧会话。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = targetUsername,
                            onValueChange = { targetUsername = it },
                            label = { Text("账号名") },
                            singleLine = true,
                            enabled = !state.resetBusy && !state.resetCompleted,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedButton(
                            onClick = { onRequestServerReset(targetUsername) },
                            enabled = !state.resetBusy && targetUsername.isNotBlank() && !state.resetCompleted
                        ) { Text("发码") }
                    }
                    if (!state.resetCompleted) {
                        OutlinedTextField(
                            value = emailCode,
                            onValueChange = { emailCode = it },
                            label = { Text("邮箱 6 位验证码") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = newPassword,
                            onValueChange = { newPassword = it },
                            label = { Text("新密码（至少 8 位）") },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = confirmPassword,
                            onValueChange = { confirmPassword = it },
                            label = { Text("确认新密码") },
                            visualTransformation = PasswordVisualTransformation(),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    state.resetStatusMessage?.let { msg ->
                        Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    }
                    state.resetErrorMessage?.let { err ->
                        Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                } else {
                    Text(
                        "警告：通过恢复码重置主密码会同步清空已加密存储的五服务 Token，重置成功后需重新填入各服务独立 Token。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                    OutlinedTextField(
                        value = recoveryCode,
                        onValueChange = { recoveryCode = it },
                        label = { Text("24 位恢复码") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = newPassword,
                        onValueChange = { newPassword = it },
                        label = { Text("新主密码（至少 8 位）") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = confirmPassword,
                        onValueChange = { confirmPassword = it },
                        label = { Text("确认新主密码") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (!state.errorMessage.isNullOrBlank()) {
                        Text(state.errorMessage, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        },
        confirmButton = {
            if (!useLocalRecovery && state.resetCompleted) {
                Button(onClick = onDismiss) { Text("完成") }
            } else {
                Button(
                    onClick = {
                        if (useLocalRecovery) {
                            onLocalReset(recoveryCode, newPassword, confirmPassword)
                        } else {
                            onConfirmServerReset(targetUsername, emailCode, newPassword, confirmPassword)
                        }
                    },
                    enabled = !state.resetBusy
                ) { Text("确认重置") }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

@Composable
private fun FirstTimeServiceTokenWizard(
    initialTokens: HubServiceTokens,
    state: HubAuthUiState,
    darkTheme: Boolean,
    onSaveAndVerify: (HubServiceTokens, finishWizard: Boolean) -> Unit,
    onSkip: () -> Unit
) {
    var vikunjaToken by remember { mutableStateOf(initialTokens.vikunjaToken) }
    var memosToken by remember { mutableStateOf(initialTokens.memosToken) }
    var vanblogToken by remember { mutableStateOf(initialTokens.vanblogToken) }
    var aiGatewayKey by remember { mutableStateOf(initialTokens.aiGatewayKey) }

    val bgColor = if (darkTheme) Color(0xFF0A0C10) else Color(0xFFF3F5FA)
    val cardColor = if (darkTheme) Color(0xFF171C26) else Color.White

    fun buildBundle() = initialTokens.copy(
        vikunjaToken = vikunjaToken.trim(),
        memosToken = memosToken.trim(),
        vanblogToken = vanblogToken.trim(),
        aiGatewayKey = aiGatewayKey.trim()
    )

    Surface(modifier = Modifier.fillMaxSize().background(bgColor), color = bgColor) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = "配置五服务独立 Token",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold
                )
            Text(
                text = "所有 Token 仅使用您的主密码派生密钥加密保存于本机，不写入代码或云端；可随时在设置中单独吊销替换。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Surface(
                color = cardColor,
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    TokenSetupInputRow(
                        label = "待办凭据en (tk_...)",
                        value = vikunjaToken,
                        onValueChange = { vikunjaToken = it },
                        status = state.serviceStatuses[HubServiceKind.VIKUNJA]
                    )
                    TokenSetupInputRow(
                        label = "日记 PAT (memos_pat_...)",
                        value = memosToken,
                        onValueChange = { memosToken = it },
                        status = state.serviceStatuses[HubServiceKind.MEMOS]
                    )
                    TokenSetupInputRow(
                        label = "博客 Token (写文章/草稿/评论审核)",
                        value = vanblogToken,
                        onValueChange = { vanblogToken = it },
                        status = state.serviceStatuses[HubServiceKind.VANBLOG]
                    )
                    TokenSetupInputRow(
                        label = "ai-gateway Key (sk-example-key-...)",
                        value = aiGatewayKey,
                        onValueChange = { aiGatewayKey = it },
                        status = state.serviceStatuses[HubServiceKind.AI_GATEWAY]
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = { onSaveAndVerify(buildBundle(), false) },
                    enabled = !state.isTestingServices,
                    modifier = Modifier.weight(1f)
                ) {
                    if (state.isTestingServices) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Text("即时验证")
                    }
                }
                Button(
                    onClick = { onSaveAndVerify(buildBundle(), true) },
                    enabled = !state.isTestingServices,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("保存并进入首页")
                }
            }

            TextButton(
                onClick = onSkip,
                modifier = Modifier.align(Alignment.CenterHorizontally)
            ) {
                Text("暂跳过，稍后在「设置 → 服务配置与凭据」补填")
            }
            }
        }
    }
}

@Composable
private fun TokenSetupInputRow(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    status: online.liukoushuiblog.hub.core.security.ServiceStatusItem?
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            label = { Text(label) },
            singleLine = true,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth()
        )
        if (status != null) {
            val statusColor = when (status.state) {
                ServiceConnectionState.CONNECTED -> Color(0xFF4CAF50)
                ServiceConnectionState.UNAUTHORIZED_EXPIRED, ServiceConnectionState.ERROR -> MaterialTheme.colorScheme.error
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                if (status.state == ServiceConnectionState.CONNECTED) {
                    Icon(Icons.Default.CheckCircle, contentDescription = null, tint = statusColor, modifier = Modifier.size(14.dp))
                } else if (status.state == ServiceConnectionState.UNAUTHORIZED_EXPIRED || status.state == ServiceConnectionState.ERROR) {
                    Icon(Icons.Default.ErrorOutline, contentDescription = null, tint = statusColor, modifier = Modifier.size(14.dp))
                }
                Text(status.detail, fontSize = 11.5.sp, color = statusColor)
            }
        }
    }
}
