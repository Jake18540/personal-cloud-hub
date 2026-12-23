package online.liukoushuiblog.hub.core.util

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.speech.RecognizerIntent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState

object VoiceCaptureHelper {

    fun buildSpeechRecognizerIntent(prompt: String = "请说出待办或随手记内容"): Intent {
        return Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-CN")
            putExtra(RecognizerIntent.EXTRA_PROMPT, prompt)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }
    }

    fun extractRecognizedText(resultCode: Int, data: Intent?): String? {
        if (resultCode != Activity.RESULT_OK || data == null) return null
        val results = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS) ?: return null
        return results.firstOrNull { it.isNotBlank() }?.trim()
    }
}

@Composable
fun rememberVoiceCaptureLauncher(
    context: Context,
    prompt: String = "请说出待办或随手记内容",
    onRecognized: (String) -> Unit
): () -> Unit {
    val latestOnRecognized by rememberUpdatedState(onRecognized)
    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val spoken = VoiceCaptureHelper.extractRecognizedText(result.resultCode, result.data)
        if (!spoken.isNullOrBlank()) {
            latestOnRecognized(spoken)
        }
    }

    return {
        try {
            launcher.launch(VoiceCaptureHelper.buildSpeechRecognizerIntent(prompt))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(
                context,
                "当前设备未提供系统语音识别服务，可直接使用键盘语音输入",
                Toast.LENGTH_SHORT
            ).show()
        } catch (e: Exception) {
            Toast.makeText(
                context,
                "无法启动语音识别: ${e.localizedMessage ?: "未知错误"}",
                Toast.LENGTH_SHORT
            ).show()
        }
    }
}
