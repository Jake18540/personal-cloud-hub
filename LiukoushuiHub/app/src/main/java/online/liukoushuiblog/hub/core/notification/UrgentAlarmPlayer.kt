package online.liukoushuiblog.hub.core.notification

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.Ringtone
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 紧急Vikunja强提醒专用振铃与振动引擎
 * 支持循环闹钟音频、高频脉冲振动与 60 秒自动超时熔断保护
 */
object UrgentAlarmPlayer {

    private const val TAG = "UrgentAlarmPlayer"
    private const val DEFAULT_TIMEOUT_SECONDS = 60

    private val playerScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var mediaPlayer: MediaPlayer? = null
    private var ringtone: Ringtone? = null
    private var vibrator: Vibrator? = null
    private var timeoutJob: Job? = null
    private var onTimeoutCallback: (() -> Unit)? = null
    private var currentSessionToken: Long = 0L

    @Volatile
    var isAlerting: Boolean = false
        private set

    @Volatile
    var activeTodoId: Long = -1L
        private set

    private val _remainingSeconds = MutableStateFlow(0)
    val remainingSecondsFlow: StateFlow<Int> = _remainingSeconds.asStateFlow()

    internal class AlarmSessionCoordinator {
        var sessionToken: Long = 0L
            private set
        var isAlerting: Boolean = false
            private set
        var activeTodoId: Long = -1L
            private set
        var audioOwnerTodoId: Long = -1L
            private set

        fun onStartRequested(
            requestedTodoId: Long,
            hasActiveAudioHandle: Boolean,
            stopPreviousSession: () -> Unit
        ): Boolean {
            if (isAlerting && hasActiveAudioHandle && (requestedTodoId == -1L || activeTodoId == requestedTodoId)) {
                return false
            }
            if (isAlerting || hasActiveAudioHandle) {
                stopPreviousSession()
            }
            sessionToken++
            isAlerting = true
            activeTodoId = if (requestedTodoId != -1L) requestedTodoId else activeTodoId
            audioOwnerTodoId = activeTodoId
            return true
        }

        fun stopIfActiveFor(todoId: Long, performStop: () -> Unit): Boolean {
            if (todoId != -1L && isAlerting && (activeTodoId == todoId || activeTodoId == -1L)) {
                performStop()
                return true
            }
            return false
        }

        fun onStopped(): Long {
            sessionToken++
            isAlerting = false
            activeTodoId = -1L
            audioOwnerTodoId = -1L
            return sessionToken
        }
    }

    private val sessionCoordinator = AlarmSessionCoordinator()

    fun isAlertingFor(todoId: Long): Boolean = isAlerting && (activeTodoId == todoId || todoId == -1L)

    @Synchronized
    fun attachTimeoutCallback(todoId: Long, onTimeout: () -> Unit): Boolean {
        if (isAlerting && activeTodoId == todoId && (mediaPlayer != null || ringtone != null)) {
            onTimeoutCallback = onTimeout
            return true
        }
        return false
    }

    internal fun shouldStopOnActivityDestroy(isChangingConfigurations: Boolean): Boolean = !isChangingConfigurations

    internal fun shouldAcceptAsyncPlayerCallback(
        callbackSession: Long,
        activeSession: Long,
        isCurrentPlayer: Boolean,
        alerting: Boolean
    ): Boolean = alerting && callbackSession == activeSession && isCurrentPlayer

    internal fun releaseMediaPlayerSafely(
        stopFn: () -> Unit,
        resetFn: () -> Unit,
        releaseFn: () -> Unit
    ) {
        try {
            stopFn()
        } catch (e: Exception) {
            Log.w(TAG, "Ignoring MediaPlayer.stop() error (e.g. Preparing state)", e)
        }
        try {
            resetFn()
        } catch (e: Exception) {
            Log.w(TAG, "Ignoring MediaPlayer.reset() error", e)
        }
        try {
            releaseFn()
        } catch (e: Exception) {
            Log.w(TAG, "Error releasing MediaPlayer", e)
        }
    }

    /**
     * 启动全屏强提醒（高音量警报响铃 + 循环强振动 + 60s 倒计时熔断）
     *
     * @param context 应用程序上下文
     * @param timeoutSeconds 超时自动静音秒数，默认 60 秒
     * @param todoId 关联Vikunja ID（用于在应用内完成/删除时精确停铃）
     * @param onTimeout 60 秒超时后的回调（如通知 Activity 自行关闭）
     */
    @Synchronized
    fun start(
        context: Context,
        timeoutSeconds: Int = DEFAULT_TIMEOUT_SECONDS,
        todoId: Long = -1L,
        onTimeout: (() -> Unit)? = null
    ) {
        val hasAudioHandle = (mediaPlayer != null || ringtone != null)
        val shouldStartNewAudio = sessionCoordinator.onStartRequested(
            requestedTodoId = todoId,
            hasActiveAudioHandle = hasAudioHandle,
            stopPreviousSession = {
                timeoutJob?.cancel()
                timeoutJob = null
                _remainingSeconds.value = 0
                stopAudioAndVibrationInternal()
            }
        )
        if (onTimeout != null) {
            this.onTimeoutCallback = onTimeout
        }
        currentSessionToken = sessionCoordinator.sessionToken
        isAlerting = sessionCoordinator.isAlerting
        activeTodoId = sessionCoordinator.activeTodoId

        if (!shouldStartNewAudio) {
            Log.i(TAG, "UrgentAlarmPlayer is already alerting for todo=$activeTodoId, renewing timeout timer for $timeoutSeconds s")
            launchTimeoutCountdownLocked(timeoutSeconds)
            return
        }

        val appContext = context.applicationContext
        val sessionToken = currentSessionToken

        // 1. 若当前闹钟音量为 0 或静音，适度提升音量确保强提醒能发出警报
        try {
            val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            if (audioManager != null) {
                val currentVol = audioManager.getStreamVolume(AudioManager.STREAM_ALARM)
                val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_ALARM)
                if (currentVol == 0 && maxVol > 0) {
                    val targetVol = (maxVol * 0.8f).toInt().coerceAtLeast(1)
                    audioManager.setStreamVolume(AudioManager.STREAM_ALARM, targetVol, 0)
                    Log.i(TAG, "Unmuted STREAM_ALARM from 0 to $targetVol")
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to adjust STREAM_ALARM volume", e)
        }

        // 2. 启动循环高频脉冲振动（指定 USAGE_ALARM 穿透系统免打扰与静音模式）
        try {
            vibrator = getVibrator(appContext)
            val vibrationPattern = longArrayOf(0, 800, 300, 800, 300)
            val audioAttributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val vibrationEffect = VibrationEffect.createWaveform(vibrationPattern, 0)
                vibrator?.vibrate(vibrationEffect, audioAttributes)
            } else {
                @Suppress("DEPRECATION")
                vibrator?.vibrate(vibrationPattern, 0)
            }
            Log.i(TAG, "Urgent alarm vibration started")
        } catch (e: Exception) {
            Log.w(TAG, "Failed to start vibration for urgent alarm", e)
        }

        // 3. 启动系统闹钟音频播放（使用 USAGE_ALARM 穿透免打扰与静音）
        try {
            val alarmUri: Uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
                ?: Settings.System.DEFAULT_ALARM_ALERT_URI

            try {
                mediaPlayer = MediaPlayer().apply {
                    setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ALARM)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    setDataSource(appContext, alarmUri)
                    isLooping = true
                    setOnPreparedListener { player ->
                        val accepted = synchronized(this@UrgentAlarmPlayer) {
                            shouldAcceptAsyncPlayerCallback(
                                callbackSession = sessionToken,
                                activeSession = currentSessionToken,
                                isCurrentPlayer = mediaPlayer === player,
                                alerting = isAlerting
                            )
                        }
                        if (!accepted) {
                            Log.w(TAG, "Discarding stale MediaPlayer in onPrepared (session=$sessionToken)")
                            releaseMediaPlayerSafely(stopFn = {}, resetFn = { player.reset() }, releaseFn = { player.release() })
                            return@setOnPreparedListener
                        }
                        try {
                            player.start()
                            Log.i(TAG, "MediaPlayer started asynchronously")
                        } catch (pEx: Exception) {
                            Log.w(TAG, "Failed to start MediaPlayer on prepared, falling back to Ringtone", pEx)
                            playRingtoneFallback(appContext, alarmUri, sessionToken)
                        }
                    }
                    setOnErrorListener { player, what, extra ->
                        // 修复 W5 / W2: 仅当前活动会话实例允许触发备用兜底，过期实例直接释放
                        val accepted = synchronized(this@UrgentAlarmPlayer) {
                            shouldAcceptAsyncPlayerCallback(
                                callbackSession = sessionToken,
                                activeSession = currentSessionToken,
                                isCurrentPlayer = mediaPlayer === player,
                                alerting = isAlerting
                            )
                        }
                        if (!accepted) {
                            releaseMediaPlayerSafely(stopFn = {}, resetFn = { player.reset() }, releaseFn = { player.release() })
                            return@setOnErrorListener true
                        }
                        Log.w(TAG, "MediaPlayer asynchronous error (what=$what, extra=$extra), triggering Ringtone fallback")
                        playRingtoneFallback(appContext, alarmUri, sessionToken)
                        true
                    }
                    prepareAsync()
                }
                Log.i(TAG, "MediaPlayer prepareAsync initiated with alarm URI: $alarmUri")
            } catch (mediaEx: Exception) {
                Log.w(TAG, "MediaPlayer synchronous setup failed with alarmUri, attempting Ringtone fallback", mediaEx)
                playRingtoneFallback(appContext, alarmUri, sessionToken)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Complete audio playback setup failed", e)
        }

        // 4. 启动单一计时源 60 秒自动超时熔断定时器（同步驱动 UI 倒计时与音频停止，问题 207）
        launchTimeoutCountdownLocked(timeoutSeconds)
    }

    private fun launchTimeoutCountdownLocked(timeoutSeconds: Int) {
        timeoutJob?.cancel()
        val safeSeconds = timeoutSeconds.coerceAtLeast(1)
        _remainingSeconds.value = safeSeconds
        timeoutJob = playerScope.launch {
            for (sec in safeSeconds downTo 1) {
                _remainingSeconds.value = sec
                delay(1000L)
            }
            _remainingSeconds.value = 0
            Log.i(TAG, "Urgent alarm reached timeout (${safeSeconds}s), stopping automatically")
            handleTimeout()
        }
    }

    /**
     * 修复 W2: 超时熔断退出处理
     * 不在自身协程内取消当前 job，同步提取回调引用并释放硬件播放资源，
     * 在主线程同步派发 Activity.finish()，彻底消除协程挂起点抛出 JobCancellationException 导致回调无法执行的缺陷
     */
    private fun handleTimeout() {
        val cb: (() -> Unit)?
        synchronized(this) {
            cb = onTimeoutCallback
            onTimeoutCallback = null
            timeoutJob = null
            currentSessionToken = sessionCoordinator.onStopped()
            isAlerting = sessionCoordinator.isAlerting
            activeTodoId = sessionCoordinator.activeTodoId
            _remainingSeconds.value = 0
            stopAudioAndVibrationInternal()
        }
        try {
            cb?.invoke()
        } catch (e: Exception) {
            Log.w(TAG, "Error executing onTimeout callback", e)
        }
    }

    /**
     * 修复 W5: 系统 Ringtone 强力多级兜底
     * 当 MediaPlayer 同步构建失败或异步报错时自动调用，支持从 ALARM -> NOTIFICATION -> RINGTONE 逐级备用尝试
     */
    private fun playRingtoneFallback(context: Context, preferredUri: Uri?, sessionToken: Long) {
        try {
            synchronized(this) {
                if (!isAlerting || sessionToken != currentSessionToken) {
                    return
                }
                try {
                    mediaPlayer?.release()
                } catch (_: Exception) {}
                mediaPlayer = null

                val candidateUris = listOfNotNull(
                    preferredUri,
                    RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
                    RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
                    RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE),
                    Settings.System.DEFAULT_ALARM_ALERT_URI
                ).distinct()

                var ringtoneStarted = false
                for (uri in candidateUris) {
                    try {
                        val rt = RingtoneManager.getRingtone(context, uri)
                        if (rt != null) {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                                rt.isLooping = true
                            }
                            rt.audioAttributes = AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_ALARM)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                                .build()
                            rt.play()
                            ringtone = rt
                            ringtoneStarted = true
                            Log.i(TAG, "Ringtone fallback started successfully with URI: $uri")
                            break
                        }
                    } catch (rEx: Exception) {
                        Log.w(TAG, "Ringtone attempt failed for URI: $uri", rEx)
                    }
                }
                if (!ringtoneStarted) {
                    Log.e(TAG, "All candidate ringtone fallback URIs failed")
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Ringtone fallback completely failed", e)
        }
    }

    /**
     * 安全停止振铃与振动，并释放所有音视频与协程资源
     */
    @Synchronized
    fun stop() {
        timeoutJob?.cancel()
        timeoutJob = null
        onTimeoutCallback = null
        currentSessionToken = sessionCoordinator.onStopped()
        isAlerting = sessionCoordinator.isAlerting
        activeTodoId = sessionCoordinator.activeTodoId
        _remainingSeconds.value = 0
        stopAudioAndVibrationInternal()
    }

    @Synchronized
    fun stopIfActiveFor(todoId: Long) {
        sessionCoordinator.stopIfActiveFor(todoId) {
            stop()
        }
    }

    private fun stopAudioAndVibrationInternal() {
        val mp = mediaPlayer
        mediaPlayer = null
        if (mp != null) {
            releaseMediaPlayerSafely(
                stopFn = {
                    if (mp.isPlaying) {
                        mp.stop()
                    }
                },
                resetFn = { mp.reset() },
                releaseFn = { mp.release() }
            )
        }

        try {
            ringtone?.let { r ->
                if (r.isPlaying) {
                    r.stop()
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error stopping Ringtone", e)
        } finally {
            ringtone = null
        }

        try {
            vibrator?.cancel()
        } catch (e: Exception) {
            Log.w(TAG, "Error cancelling Vibrator", e)
        } finally {
            vibrator = null
        }
    }

    private fun getVibrator(context: Context): Vibrator? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vibratorManager = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
            vibratorManager?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }
}
