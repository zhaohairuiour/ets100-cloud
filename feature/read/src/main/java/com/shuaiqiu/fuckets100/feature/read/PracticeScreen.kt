package com.shuaiqiu.fuckets100.feature.read

import android.Manifest
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.shuaiqiu.fuckets100.ETS100AnswerReader
import com.shuaiqiu.fuckets100.PaperSource
import com.shuaiqiu.fuckets100.PracticeAudioResolver
import com.shuaiqiu.fuckets100.core.designsystem.ExpressiveScaffold
import com.shuaiqiu.fuckets100.core.designsystem.FeThinDivider
import com.shuaiqiu.fuckets100.core.designsystem.TonalCard
import com.shuaiqiu.fuckets100.core.designsystem.TopBarBackButton
import com.shuaiqiu.fuckets100.core.designsystem.expressiveTopAppBarColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

private const val MAX_RECORD_SECONDS = 90
private const val MIN_RECORD_BYTES = 2_000L

private data class PracticeEntry(
    val section: ETS100AnswerReader.Section,
    val question: ETS100AnswerReader.Question,
)

/**
 * 做题页：逐题呈现题干/选项，支持听力播放、真实录音与回放。
 * 不展示标准答案；录音只落在应用私有目录。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PracticeScreen(
    paper: ETS100AnswerReader.Paper,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val entries = remember(paper) {
        paper.sections.flatMap { section ->
            section.questions.map { question -> PracticeEntry(section, question) }
        }
    }
    if (entries.isEmpty()) {
        EmptyPracticeScreen(onBack)
        return
    }

    val cloudSource = paper.source as? PaperSource.Cloud
    var index by remember { mutableStateOf(0) }
    var recordingIndex by remember { mutableStateOf(-1) }
    var elapsedSeconds by remember { mutableStateOf(0) }
    var pendingStart by remember { mutableStateOf(false) }
    var playingKey by remember { mutableStateOf<String?>(null) }
    var showSummary by remember { mutableStateOf(false) }
    var recorder by remember { mutableStateOf<MediaRecorder?>(null) }
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    val selections = remember { mutableStateMapOf<String, Int>() }
    val recordings = remember { mutableStateMapOf<Int, String>() }

    fun recordingFile(entryIndex: Int): File {
        val folder = File(
            context.filesDir,
            "practice/${paper.paperId}_${paper.title.hashCode()}"
        )
        return File(folder, "q$entryIndex.m4a")
    }

    fun stopPlayback() {
        runCatching { player?.stop() }
        player?.release()
        player = null
        playingKey = null
    }

    fun play(file: File, key: String) {
        stopPlayback()
        val mp = MediaPlayer()
        runCatching {
            mp.setDataSource(file.absolutePath)
            mp.setOnCompletionListener {
                playingKey = null
                it.release()
                if (player === it) player = null
            }
            mp.prepare()
            mp.start()
        }.onSuccess {
            player = mp
            playingKey = key
        }.onFailure {
            mp.release()
            Toast.makeText(context, "音频无法播放", Toast.LENGTH_SHORT).show()
        }
    }

    fun stopRecording() {
        val rec = recorder ?: return
        val entryIndex = recordingIndex
        runCatching { rec.stop() }
        rec.release()
        recorder = null
        recordingIndex = -1
        elapsedSeconds = 0
        if (entryIndex >= 0) {
            val file = recordingFile(entryIndex)
            if (file.isFile && file.length() > MIN_RECORD_BYTES) {
                recordings[entryIndex] = file.absolutePath
            } else {
                file.delete()
                Toast.makeText(context, "录音过短，请重试", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun startRecording(entryIndex: Int) {
        if (recordingIndex >= 0) stopRecording()
        stopPlayback()
        val file = recordingFile(entryIndex)
        file.parentFile?.mkdirs()
        file.delete()

        @Suppress("DEPRECATION")
        val rec = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(context)
        } else {
            MediaRecorder()
        }
        val ok = runCatching {
            rec.setAudioSource(MediaRecorder.AudioSource.MIC)
            rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            rec.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            rec.setAudioSamplingRate(44_100)
            rec.setAudioEncodingBitRate(128_000)
            rec.setOutputFile(file.absolutePath)
            rec.prepare()
            rec.start()
        }.isSuccess

        if (!ok) {
            rec.release()
            Toast.makeText(context, "无法启动录音，请检查麦克风权限", Toast.LENGTH_SHORT).show()
            return
        }
        recorder = rec
        recordingIndex = entryIndex
        elapsedSeconds = 0
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted && pendingStart) {
            pendingStart = false
            startRecording(index)
        } else if (!granted) {
            pendingStart = false
            Toast.makeText(context, "需要麦克风权限才能录音", Toast.LENGTH_LONG).show()
        }
    }

    fun requestRecording(entryIndex: Int) {
        val granted = ContextCompat.checkSelfPermission(
            context, Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            startRecording(entryIndex)
        } else {
            pendingStart = true
            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    LaunchedEffect(recordingIndex) {
        if (recordingIndex < 0) return@LaunchedEffect
        elapsedSeconds = 0
        while (recordingIndex >= 0 && elapsedSeconds < MAX_RECORD_SECONDS) {
            delay(1_000)
            elapsedSeconds += 1
        }
        if (recordingIndex >= 0) stopRecording()
    }

    LaunchedEffect(Unit) {
        entries.indices.forEach { entryIndex ->
            val file = recordingFile(entryIndex)
            if (file.isFile && file.length() > MIN_RECORD_BYTES) {
                recordings[entryIndex] = file.absolutePath
            }
        }
    }

    BackHandler {
        if (recordingIndex >= 0) stopRecording()
        stopPlayback()
        onBack()
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { recorder?.stop() }
            recorder?.release()
            player?.release()
        }
    }

    val entry = entries[index]
    val promptAudio by produceState<File?>(initialValue = null, cloudSource, entry.section) {
        value = withContext(Dispatchers.IO) {
            cloudSource?.let {
                PracticeAudioResolver.resolve(context, it, entry.section.originalContent)
            }
        }
    }

    ExpressiveScaffold(
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        contentWindowInsets = WindowInsets.safeDrawing.only(
            WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom
        ),
        topBar = {
            TopAppBar(
                title = { Text("做题", maxLines = 1) },
                navigationIcon = {
                    TopBarBackButton(
                        onClick = {
                            if (recordingIndex >= 0) stopRecording()
                            stopPlayback()
                            onBack()
                        }
                    )
                },
                actions = {
                    Text(
                        text = "${index + 1} / ${entries.size}",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(end = 16.dp)
                    )
                },
                colors = expressiveTopAppBarColors(),
                windowInsets = WindowInsets.safeDrawing.only(
                    WindowInsetsSides.Top + WindowInsetsSides.Horizontal
                ),
            )
        },
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            LinearProgressIndicator(
                progress = { (index + 1f) / entries.size },
                modifier = Modifier.fillMaxWidth(),
            )

            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = MaterialTheme.colorScheme.primaryContainer,
                ) {
                    Text(
                        text = entry.section.typeName.ifBlank {
                            entry.section.category.ifBlank { "口语题" }
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    text = entry.section.title,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
                Spacer(Modifier.weight(1f))
                entry.question.score?.let { score ->
                    Text(
                        text = "${formatScore(score)} 分",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (promptAudio != null) {
                PromptAudioCard(
                    playing = playingKey == "prompt",
                    onToggle = {
                        if (playingKey == "prompt") stopPlayback()
                        else promptAudio?.let { play(it, "prompt") }
                    },
                )
            }

            TonalCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "第 ${index + 1} 题",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    QuestionBody(
                        entry = entry,
                        entryIndex = index,
                        selections = selections,
                        enabled = recordingIndex < 0,
                    )
                    if (entry.question.formattedOriginalText.isNotBlank() &&
                        entry.question.formattedOriginalText != entry.question.question
                    ) {
                        FeThinDivider(Modifier.padding(vertical = 4.dp))
                        Text(
                            text = "材料",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = entry.question.formattedOriginalText,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }

            RecordingCard(
                isRecording = recordingIndex == index,
                hasRecording = recordings.containsKey(index),
                isPlaying = playingKey == "record",
                elapsedSeconds = elapsedSeconds,
                onStart = { requestRecording(index) },
                onStop = { stopRecording() },
                onPlay = {
                    if (playingKey == "record") {
                        stopPlayback()
                    } else {
                        recordings[index]?.let { play(File(it), "record") }
                    }
                },
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        if (recordingIndex >= 0) stopRecording()
                        stopPlayback()
                        index -= 1
                    },
                    enabled = index > 0 && recordingIndex < 0,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("上一题")
                }
                Button(
                    onClick = {
                        if (recordingIndex >= 0) stopRecording()
                        stopPlayback()
                        if (index >= entries.lastIndex) {
                            showSummary = true
                        } else {
                            index += 1
                        }
                    },
                    enabled = recordingIndex < 0,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (index >= entries.lastIndex) "完成" else "下一题")
                }
            }

            Text(
                text = "录音保存在本机，可逐题回放核对；本页不显示标准答案。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                textAlign = TextAlign.Center,
            )
        }
    }

    if (showSummary) {
        val answered = entries.indices.count { entryIndex ->
            recordings.containsKey(entryIndex) ||
                selections.keys.any { it.startsWith("$entryIndex:") }
        }
        AlertDialog(
            onDismissRequest = { showSummary = false },
            title = { Text("本次做题完成") },
            text = {
                Text(
                    "共 ${entries.size} 题，已作答 $answered 题，录音 ${recordings.size} 条。\n\n" +
                        "录音保存在应用私有目录，可继续逐题回放核对。本模式不向 ETS100 提交作业。"
                )
            },
            confirmButton = {
                TextButton(onClick = { showSummary = false }) { Text("继续检查") }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showSummary = false
                        stopPlayback()
                        onBack()
                    }
                ) { Text("退出") }
            },
        )
    }
}

@Composable
private fun QuestionBody(
    entry: PracticeEntry,
    entryIndex: Int,
    selections: MutableMap<String, Int>,
    enabled: Boolean,
) {
    val question = entry.question
    Text(
        text = question.question.ifBlank { entry.section.title.ifBlank { "第 ${entryIndex + 1} 题" } },
        style = MaterialTheme.typography.bodyLarge,
        fontWeight = FontWeight.Medium,
    )

    when (val content = question.content) {
        is ETS100AnswerReader.AnswerContent.Choice -> {
            content.items.forEachIndexed { itemIndex, item ->
                if (item.question.isNotBlank()) {
                    Text(
                        text = item.question,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                item.options.forEachIndexed { optionIndex, option ->
                    val key = "$entryIndex:$itemIndex"
                    val selected = selections[key] == optionIndex
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = enabled) { selections[key] = optionIndex },
                        shape = MaterialTheme.shapes.medium,
                        color = if (selected) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        },
                        border = BorderStroke(
                            1.dp,
                            if (selected) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.outlineVariant
                        ),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = ('A'.code + optionIndex).toChar().toString(),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(
                                text = option,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }
            }
        }

        is ETS100AnswerReader.AnswerContent.QATuple -> {
            content.pairs.forEach { pair ->
                if (pair.question.isNotBlank()) {
                    Text(
                        text = pair.question,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }

        is ETS100AnswerReader.AnswerContent.Reading -> Unit
    }
}

@Composable
private fun PromptAudioCard(
    playing: Boolean,
    onToggle: () -> Unit,
) {
    TonalCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Default.VolumeUp,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text("听力音频", style = MaterialTheme.typography.titleSmall)
                Text(
                    "来自题目资源包",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            TextButton(onClick = onToggle) {
                Text(if (playing) "停止" else "播放")
            }
        }
    }
}

@Composable
private fun RecordingCard(
    isRecording: Boolean,
    hasRecording: Boolean,
    isPlaying: Boolean,
    elapsedSeconds: Int,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onPlay: () -> Unit,
) {
    val transition = rememberInfiniteTransition(label = "practice_record_pulse")
    val pulse by transition.animateFloat(
        initialValue = 1f,
        targetValue = 1.12f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
        label = "practice_record_scale",
    )

    TonalCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .scale(if (isRecording) pulse else 1f)
                    .background(
                        if (isRecording) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.primaryContainer,
                        CircleShape
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (isRecording) Icons.Default.Stop else Icons.Default.Mic,
                    contentDescription = null,
                    tint = if (isRecording) MaterialTheme.colorScheme.onError
                    else MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
            Spacer(Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (isRecording) "正在录音 ${formatSeconds(elapsedSeconds)}"
                    else if (hasRecording) "已录制本题" else "点击开始录音",
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    text = if (isRecording) "再次点击可停止（最长 ${MAX_RECORD_SECONDS}s）"
                    else "使用你自己的声音作答，录音不会上传",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (isRecording) {
                TextButton(onClick = onStop) { Text("停止") }
            } else if (hasRecording) {
                TextButton(onClick = onPlay) {
                    Icon(
                        Icons.Default.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(if (isPlaying) "停止" else "回放")
                }
            } else {
                TextButton(onClick = onStart) { Text("录音") }
            }
        }
    }
}

@Composable
private fun EmptyPracticeScreen(onBack: () -> Unit) {
    ExpressiveScaffold(
        topBar = {
            TopAppBar(
                title = { Text("做题") },
                navigationIcon = { TopBarBackButton(onClick = onBack) },
                colors = expressiveTopAppBarColors(),
            )
        },
    ) { paddingValues ->
        Box(
            modifier = Modifier.fillMaxSize().padding(paddingValues),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "这份试卷没有可作答的题目",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun formatSeconds(seconds: Int): String {
    val minutes = seconds / 60
    val rest = seconds % 60
    return "%02d:%02d".format(minutes, rest)
}

private fun formatScore(score: Double): String =
    if (score % 1.0 == 0.0) score.toInt().toString() else "%.1f".format(score)
