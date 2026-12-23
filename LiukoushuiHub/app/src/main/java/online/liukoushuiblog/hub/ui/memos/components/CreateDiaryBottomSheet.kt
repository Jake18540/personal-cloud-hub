package online.liukoushuiblog.hub.ui.memos.components

import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MyLocation
import online.liukoushuiblog.hub.core.util.rememberVoiceCaptureLauncher
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import coil3.compose.AsyncImage
import online.liukoushuiblog.hub.core.util.rememberVoiceCaptureLauncher
import online.liukoushuiblog.hub.data.model.MemoDto
import online.liukoushuiblog.hub.data.repository.WeatherRepository
import online.liukoushuiblog.hub.ui.memos.applyManualWeatherSelection
import online.liukoushuiblog.hub.ui.memos.cleanupUnusedCameraPhotos
import online.liukoushuiblog.hub.ui.memos.resolveDiaryWeatherState
import java.io.File
import java.time.LocalDate
import java.time.format.DateTimeFormatter

internal data class RelatedMemoMatch(
    val memo: MemoDto,
    val date: LocalDate,
    val preview: String,
    val score: Int
)

/**
 * 写日记时以零网络开销匹配 7 天前的历史关联记忆（支持 #标签 同源与双字片段重叠）
 */
internal fun findRelatedHistoricalMemos(
    draftText: String,
    allMemos: List<MemoDto>,
    today: LocalDate = LocalDate.now(),
    minAgeDays: Long = 7L,
    limit: Int = 2
): List<RelatedMemoMatch> {
    val cleanDraft = draftText.trim()
    if (cleanDraft.length < 4 || allMemos.isEmpty()) return emptyList()

    val draftTags = Regex("""#([^\s#]+)""").findAll(cleanDraft)
        .map { it.groupValues[1].lowercase() }
        .toSet()
    val normalizedDraft = cleanDraft.lowercase()
        .replace(Regex("""#[^\s#]+"""), " ")
        .replace(Regex("""[\s，。？！、,.?!]+"""), "")
    val bigrams = buildSet {
        for (i in 0 until normalizedDraft.length - 1) {
            add(normalizedDraft.substring(i, i + 2))
        }
    }
    if (draftTags.isEmpty() && bigrams.isEmpty()) return emptyList()

    val cutoffDate = today.minusDays(minAgeDays.coerceAtLeast(1L))
    return allMemos.mapNotNull { memo ->
        val memoDate = parseMemoLocalDate(memo) ?: return@mapNotNull null
        if (memoDate.isAfter(cutoffDate)) return@mapNotNull null
        val body = memo.displayContent
            .replace(Regex("""<!--[\s\S]*?-->"""), "")
            .replace(Regex("""!\[.*?\]\([^\)]+\)"""), "")
            .lines()
            .filter { !it.trim().startsWith("📅") }
            .joinToString(" ")
            .trim()
        if (body.isBlank()) return@mapNotNull null

        val lowerBody = body.lowercase()
        val tagHits = memo.tags.count { it.removePrefix("#").lowercase() in draftTags }
        val bigramHits = bigrams.count { lowerBody.contains(it) }
        val score = tagHits * 10 + bigramHits
        if (score < 2) return@mapNotNull null

        RelatedMemoMatch(
            memo = memo,
            date = memoDate,
            preview = body.take(48),
            score = score
        )
    }
        .sortedWith(compareByDescending<RelatedMemoMatch> { it.score }.thenByDescending { it.date })
        .take(limit)
}

/**
 * 快速创建小型日记的底部弹出层（支持自动日期、实时天气与照片选择上传）
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CreateDiaryBottomSheet(
    todayDate: String,
    initialWeather: String,
    isFetchingWeather: Boolean,
    hasLocationPermission: Boolean,
    allDiaryMemos: List<MemoDto> = emptyList(),
    isCloudLoggedIn: Boolean = false,
    onRequireLogin: () -> Unit = {},
    isUploading: Boolean = false,
    uploadProgressText: String? = null,
    onRequestLocationPermission: () -> Unit,
    onRefreshWeather: () -> Unit,
    onDismiss: () -> Unit,
    onSubmit: (content: String, imageUris: List<Uri>, includeDateWeather: Boolean, weather: String, visibility: String) -> Unit
) {
    val context = LocalContext.current
    val cameraDir = remember(context) { File(context.cacheDir, "camera_photos") }
    var content by rememberSaveable { mutableStateOf("") }
    var selectedImageUris by rememberSaveable(
        stateSaver = listSaver(
            save = { list -> list.map { it.toString() } },
            restore = { saved -> saved.map { Uri.parse(it) } }
        )
    ) { mutableStateOf<List<Uri>>(emptyList()) }
    var visibility by rememberSaveable { mutableStateOf("PRIVATE") }
    var selectedWeather by rememberSaveable { mutableStateOf(initialWeather) }
    var weatherTouched by rememberSaveable { mutableStateOf(false) }
    var includeDateWeather by rememberSaveable { mutableStateOf(true) }

    val launchDiaryVoiceCapture = rememberVoiceCaptureLauncher(
        context = context,
        prompt = "请说出随手日记内容",
        onRecognized = { spoken ->
            content = if (content.isBlank()) spoken else "${content.trimEnd()}\n$spoken"
        }
    )

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 9)
    ) { uris ->
        if (uris.isNotEmpty()) {
            selectedImageUris = (selectedImageUris + uris).distinct().take(9)
        }
    }

    val openImagePicker = {
        try {
            photoPickerLauncher.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
            )
        } catch (e: Exception) {
            Toast.makeText(context, "启动系统相册选择器失败: ${e.localizedMessage ?: "未知错误"}", Toast.LENGTH_SHORT).show()
        }
    }

    var tempCameraUriStr by rememberSaveable { mutableStateOf<String?>(null) }
    var tempCameraFilePath by rememberSaveable { mutableStateOf<String?>(null) }

    val takePictureLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture()
    ) { success ->
        val uri = tempCameraUriStr?.let { Uri.parse(it) }
        val filePath = tempCameraFilePath
        tempCameraUriStr = null
        tempCameraFilePath = null
        if (success && uri != null) {
            selectedImageUris = (selectedImageUris + uri).distinct().take(9)
        } else if (!filePath.isNullOrBlank()) {
            try {
                File(filePath).delete()
            } catch (_: Exception) {
            }
        }
    }

    val openCamera = {
        try {
            if (!cameraDir.exists()) cameraDir.mkdirs()
            cleanupUnusedCameraPhotos(cameraDir, selectedImageUris.map { it.toString() }.toSet())
            val photoFile = File(cameraDir, "camera_${System.currentTimeMillis()}.jpg")
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                photoFile
            )
            tempCameraUriStr = uri.toString()
            tempCameraFilePath = photoFile.absolutePath
            takePictureLauncher.launch(uri)
        } catch (e: Exception) {
            Toast.makeText(context, "启动系统相机拍摄失败: ${e.localizedMessage ?: "未知错误"}", Toast.LENGTH_SHORT).show()
        }
    }

    LaunchedEffect(initialWeather) {
        selectedWeather = resolveDiaryWeatherState(
            currentSelected = selectedWeather,
            incomingAutoWeather = initialWeather,
            weatherManuallyTouched = weatherTouched
        )
    }

    ModalBottomSheet(
        onDismissRequest = {
            if (!isUploading) {
                cleanupUnusedCameraPhotos(cameraDir, emptySet())
                onDismiss()
            }
        },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "撰写日记",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )

                Row(verticalAlignment = Alignment.CenterVertically) {
                    listOf("PRIVATE" to "私密", "PROTECTED" to "成员", "PUBLIC" to "公开").forEach { (key, label) ->
                        FilterChip(
                            selected = visibility == key,
                            onClick = { if (!isUploading) visibility = key },
                            label = { Text(label, fontSize = 12.sp) },
                            modifier = Modifier.padding(start = 4.dp),
                            enabled = !isUploading
                        )
                    }
                }
            }

            if (!isCloudLoggedIn) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.5f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp)
                        .clickable { onRequireLogin() }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Default.Lock,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "本地单机模式：日记保存在本机。点此登录独立账号开启照片与多端云同步",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            Card(
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = todayDate,
                                fontWeight = FontWeight.Bold,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }

                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.primaryContainer,
                                modifier = Modifier.padding(end = 4.dp)
                            ) {
                                Text(
                                    text = selectedWeather,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }

                            IconButton(
                                onClick = { onRefreshWeather() },
                                modifier = Modifier.size(24.dp),
                                enabled = !isUploading
                            ) {
                                if (isFetchingWeather) {
                                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                                } else {
                                    Icon(Icons.Default.Refresh, contentDescription = "刷新实时天气", modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }

                    if (!hasLocationPermission) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = !isUploading) { onRequestLocationPermission() }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = Icons.Default.MyLocation,
                                        contentDescription = null,
                                        modifier = Modifier.size(14.dp),
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = "获取手机定位权限，按所在城市识别天气",
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                                Text(
                                    text = "立即开启",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    } else {
                        Spacer(modifier = Modifier.height(4.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.LocationOn,
                                contentDescription = null,
                                modifier = Modifier.size(12.dp),
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.width(3.dp))
                            Text(
                                text = "已开启手机定位，实时识别所在城市与精准天气",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "微调天气:",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        WeatherRepository.DEFAULT_WEATHER_LIST.forEach { item ->
                            val isSelected = selectedWeather.contains(item.take(2))
                            FilterChip(
                                selected = isSelected,
                                onClick = {
                                    if (!isUploading) {
                                        weatherTouched = true
                                        selectedWeather = applyManualWeatherSelection(selectedWeather, item)
                                    }
                                },
                                label = { Text(item, fontSize = 11.sp) },
                                modifier = Modifier.height(28.dp),
                                enabled = !isUploading
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            OutlinedTextField(
                value = content,
                onValueChange = { content = it },
                placeholder = { Text("写下此时此刻的心情、所见所感、闪念灵感或小确幸...") },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 120.dp, max = 220.dp),
                shape = RoundedCornerShape(12.dp),
                enabled = !isUploading
            )

            Spacer(modifier = Modifier.height(10.dp))

            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedButton(
                            onClick = { openImagePicker() },
                            shape = RoundedCornerShape(8.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            modifier = Modifier.height(34.dp),
                            enabled = !isUploading && selectedImageUris.size < 9
                        ) {
                            Icon(
                                imageVector = Icons.Default.AddPhotoAlternate,
                                contentDescription = "相册选图",
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = if (selectedImageUris.isEmpty()) "相册" else "相册 (${selectedImageUris.size}/9)",
                                fontSize = 12.sp
                            )
                        }

                        OutlinedButton(
                            onClick = { openCamera() },
                            shape = RoundedCornerShape(8.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            modifier = Modifier.height(34.dp),
                            enabled = !isUploading && selectedImageUris.size < 9
                        ) {
                            Icon(
                                imageVector = Icons.Default.PhotoCamera,
                                contentDescription = "拍照",
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(text = "拍照", fontSize = 12.sp)
                        }

                        OutlinedButton(
                            onClick = { launchDiaryVoiceCapture() },
                            shape = RoundedCornerShape(8.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            modifier = Modifier.height(34.dp),
                            enabled = !isUploading
                        ) {
                            Icon(
                                imageVector = Icons.Default.Mic,
                                contentDescription = "语音输入",
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(text = "语音", fontSize = 12.sp)
                        }
                    }

                    if (selectedImageUris.isNotEmpty()) {
                        TextButton(
                            onClick = {
                                selectedImageUris = emptyList()
                                cleanupUnusedCameraPhotos(cameraDir, emptySet())
                            },
                            modifier = Modifier.height(34.dp),
                            enabled = !isUploading
                        ) {
                            Text("清空照片", fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                        }
                    }
                }

                if (selectedImageUris.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    LazyRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        items(
                            items = selectedImageUris,
                            key = { it.toString() }
                        ) { uri ->
                            Box(
                                modifier = Modifier
                                    .size(76.dp)
                                    .clip(RoundedCornerShape(8.dp))
                            ) {
                                AsyncImage(
                                    model = uri,
                                    contentDescription = "选中的照片",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                                if (!isUploading) {
                                    IconButton(
                                        onClick = {
                                            val remaining = selectedImageUris.filter { it != uri }
                                            selectedImageUris = remaining
                                            cleanupUnusedCameraPhotos(cameraDir, remaining.map { it.toString() }.toSet())
                                        },
                                        modifier = Modifier
                                            .align(Alignment.TopEnd)
                                            .padding(3.dp)
                                            .size(20.dp)
                                            .background(Color(0x99000000), CircleShape)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Close,
                                            contentDescription = "移除照片",
                                            tint = Color.White,
                                            modifier = Modifier.size(12.dp)
                                        )
                                    }
                                }
                            }
                        }

                        if (selectedImageUris.size < 9 && !isUploading) {
                            item {
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                                    modifier = Modifier
                                        .size(76.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable { openImagePicker() }
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                            Icon(
                                                imageVector = Icons.Default.Add,
                                                contentDescription = "添加更多",
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(20.dp)
                                            )
                                            Spacer(modifier = Modifier.height(2.dp))
                                            Text(
                                                text = "${selectedImageUris.size}/9",
                                                fontSize = 11.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "常用标签:",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                listOf("日记", "生活", "随想", "学习", "工作", "灵感").forEach { quickTag ->
                    SuggestionChip(
                        onClick = {
                            if (!isUploading) {
                                val tagText = "#$quickTag "
                                if (!content.contains(tagText.trim())) {
                                    content = if (content.isBlank()) tagText else "$content\n$tagText"
                                }
                            }
                        },
                        label = { Text("#$quickTag") },
                        enabled = !isUploading
                    )
                }
            }

            val relatedMemories = remember(content, allDiaryMemos) {
                findRelatedHistoricalMemos(content, allDiaryMemos)
            }
            if (relatedMemories.isNotEmpty()) {
                Spacer(modifier = Modifier.height(8.dp))
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.4f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.History,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Text(
                                text = "历史关联记忆（7天前）",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        relatedMemories.forEach { rel ->
                            val dateStr = rel.date.format(DateTimeFormatter.ofPattern("yyyy-MM-dd"))
                            Text(
                                text = "• [$dateStr] ${rel.preview}",
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            Button(
                onClick = {
                    onSubmit(content, selectedImageUris, includeDateWeather, selectedWeather, visibility)
                },
                enabled = (content.isNotBlank() || selectedImageUris.isNotEmpty()) && !isUploading,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp)
            ) {
                if (isUploading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        color = MaterialTheme.colorScheme.onPrimary,
                        strokeWidth = 2.dp
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(uploadProgressText ?: "正在上传与保存...", fontWeight = FontWeight.SemiBold)
                } else {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (selectedImageUris.isNotEmpty()) "保存日记 (${selectedImageUris.size}张照片)" else "保存小日记",
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}
