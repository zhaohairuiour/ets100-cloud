package com.shuaiqiu.fuckets100.feature.read

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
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
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.shuaiqiu.fuckets100.ETS100AnswerReader
import com.shuaiqiu.fuckets100.ETS100PracticeSubmitter
import com.shuaiqiu.fuckets100.LocalSpeechEvaluator
import com.shuaiqiu.fuckets100.LocalSpeechScore
import com.shuaiqiu.fuckets100.PaperSource
import com.shuaiqiu.fuckets100.PracticeAnswer
import com.shuaiqiu.fuckets100.PracticeAudioResolver
import com.shuaiqiu.fuckets100.PracticeImageResolver
import com.shuaiqiu.fuckets100.PracticeScoreStore
import com.shuaiqiu.fuckets100.PracticeSubmitResult
import com.shuaiqiu.fuckets100.VoskModelProvider
import com.shuaiqiu.fuckets100.core.designsystem.ExpressiveScaffold
import com.shuaiqiu.fuckets100.core.designsystem.FeThinDivider
import com.shuaiqiu.fuckets100.core.designsystem.TonalCard
import com.shuaiqiu.fuckets100.core.designsystem.TopBarBackButton
import com.shuaiqiu.fuckets100.core.designsystem.expressiveTopAppBarColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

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
    val scores = remember { mutableStateMapOf<Int, LocalSpeechScore>() }
    val scoringEntries = remember { mutableStateMapOf<Int, Boolean>() }
    val scoreTokens = remember { mutableStateMapOf<Int, Int>() }
    val scoreFailures = remember { mutableStateMapOf<Int, Boolean>() }
    var scoringMessage by remember { mutableStateOf("") }
    var submitting by remember { mutableStateOf(false) }
    var submitMessage by remember { mutableStateOf("") }
    var submitError by remember { mutableStateOf<String?>(null) }
    var submitResult by remember { mutableStateOf<PracticeSubmitResult?>(null) }
    var showSubmitConfirm by remember { mutableStateOf(false) }
    var modelReady by remember { mutableStateOf(VoskModelProvider.isReady(context)) }
    var modelProgress by remember { mutableStateOf<Pair<Long, Long>?>(null) }
    var modelError by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    fun prepareModel() {
        if (modelReady) return
        modelError = null
        scope.launch {
            runCatching {
                VoskModelProvider.prepare(context) { downloaded, total ->
                    scope.launch { modelProgress = downloaded to total }
                }
            }.onSuccess {
                modelReady = true
                modelProgress = null
            }.onFailure {
                modelError = it.message ?: "离线模型下载失败"
                modelProgress = null
            }
        }
    }

    fun targetTextFor(entry: PracticeEntry): String {
        if (entry.question.readText.isNotBlank()) return entry.question.readText.trim()
        val text = entry.question.question.trim()
        return if (text.isNotBlank() && text != "模仿朗读原文") {
            text
        } else {
            entry.question.originalText?.trim().orEmpty()
        }
    }

    fun isReadable(entry: PracticeEntry): Boolean {
        val category = entry.section.category.lowercase()
        val typeName = entry.section.typeName
        return category.contains("read") ||
            typeName.contains("跟读") || typeName.contains("朗读") ||
            typeName.contains("模仿") || typeName.contains("单词")
    }

    fun categoryHintFor(entry: PracticeEntry, targetText: String): String {
        val words = com.shuaiqiu.fuckets100.SpeechTextAligner.normalize(targetText)
        return if (words.size <= 2 && entry.section.typeName.contains("单词")) {
            "read_word"
        } else {
            "read_sentence"
        }
    }

    fun scoreRecording(entryIndex: Int, file: File) {
        if (scoringEntries.isNotEmpty()) return
        val entry = entries[entryIndex]
        if (!isReadable(entry)) {
            Toast.makeText(context, "该题型暂不支持本地朗读评测", Toast.LENGTH_SHORT).show()
            return
        }
        val target = targetTextFor(entry)
        if (target.isBlank()) {
            Toast.makeText(context, "缺少朗读原文，无法评测", Toast.LENGTH_SHORT).show()
            return
        }
        val token = (scoreTokens[entryIndex] ?: 0) + 1
        scoreTokens[entryIndex] = token
        scoringEntries[entryIndex] = true
        scoringMessage = "正在加载本地声学模型"
        scope.launch {
            try {
                val score = LocalSpeechEvaluator.evaluate(
                    context = context,
                    audioFile = file,
                    targetText = target,
                    categoryHint = categoryHintFor(entry, target),
                    onModelProgress = { downloaded, total ->
                        scope.launch { modelProgress = downloaded to total }
                    },
                )
                if (scoreTokens[entryIndex] == token) {
                    if (score.isEmpty) {
                        scoreFailures[entryIndex] = true
                        scoringMessage = "未识别到有效语音，请重录"
                    } else {
                        scoreFailures.remove(entryIndex)
                        scores[entryIndex] = score
                        PracticeScoreStore.saveAnswer(
                            context = context,
                            paper = paper,
                            answer = PracticeAnswer(
                                globalIndex = entryIndex,
                                targetText = target,
                                audioPath = recordings[entryIndex] ?: file.absolutePath,
                                useTimeSeconds = maxOf(3, score.durationSeconds.roundToInt()),
                                score = score,
                            ),
                        )
                        scoringMessage = ""
                    }
                }
            } catch (e: Exception) {
                if (scoreTokens[entryIndex] == token) {
                    scoreFailures[entryIndex] = true
                    scoringMessage = e.message ?: "本地评测失败"
                }
            } finally {
                if (scoreTokens[entryIndex] == token) {
                    scoringEntries.remove(entryIndex)
                    if (scoringEntries.isEmpty()) scoringMessage = ""
                }
            }
        }
    }

    fun submitPractice() {
        if (submitting) return
        // 成绩唯一来源是本地 JSON，提交前重新读取，避免 Compose 状态与磁盘不一致。
        val answers = PracticeScoreStore.load(context, paper)
        if (answers.map { it.globalIndex }.toSet() != entries.indices.toSet()) {
            submitError = "仍有题目缺少本地评分，请检查后再提交"
            return
        }
        if (answers.any { !File(it.audioPath).isFile }) {
            submitError = "存在丢失的录音文件，请重新录制后再提交"
            return
        }
        submitting = true
        submitMessage = "准备提交"
        submitError = null
        scope.launch {
            val result = ETS100PracticeSubmitter.submit(
                context = context,
                paper = paper,
                onProgress = { message -> submitMessage = message },
            )
            result.onSuccess {
                submitResult = it
                submitting = false
            }.onFailure {
                submitError = it.message ?: "提交失败"
                submitting = false
            }
        }
    }

    fun recordingFile(entryIndex: Int): File =
        PracticeScoreStore.recordingFile(context, paper, entryIndex)

    fun stopPlayback() {
        runCatching { player?.stop() }
        player?.release()
        player = null
        playingKey = null
    }

    fun play(file: File, key: String, startMs: Long = 0L, endMs: Long = 0L) {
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
            if (startMs > 0) mp.seekTo(startMs.toInt())
            mp.start()
        }.onSuccess {
            player = mp
            playingKey = key
            if (endMs > startMs) {
                scope.launch {
                    while (player === mp && playingKey == key) {
                        delay(40)
                        if (mp.currentPosition >= endMs) {
                            if (player === mp) stopPlayback()
                            break
                        }
                    }
                }
            }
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
                scores.remove(entryIndex)
                scoreRecording(entryIndex, file)
            } else {
                file.delete()
                Toast.makeText(context, "录音过短，请重试", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun startRecording(entryIndex: Int) {
        if (recordingIndex >= 0) stopRecording()
        stopPlayback()
        scores.remove(entryIndex)
        PracticeScoreStore.removeAnswer(context, paper, entryIndex)
        scoreTokens[entryIndex] = (scoreTokens[entryIndex] ?: 0) + 1
        scoringEntries.remove(entryIndex)
        scoreFailures.remove(entryIndex)
        scoringMessage = ""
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
        if (!VoskModelProvider.isReady(context)) prepareModel()
        PracticeScoreStore.load(context, paper).forEach { saved ->
            if (File(saved.audioPath).isFile && File(saved.audioPath).length() > MIN_RECORD_BYTES) {
                recordings[saved.globalIndex] = saved.audioPath
                scores[saved.globalIndex] = saved.score
            }
        }
        entries.indices.forEach { entryIndex ->
            val file = recordingFile(entryIndex)
            if (file.isFile && file.length() > MIN_RECORD_BYTES) {
                recordings[entryIndex] = file.absolutePath
            }
        }
    }

    LaunchedEffect(index, recordings[index], scoringEntries[index], scoringEntries.size) {
        if (recordingIndex < 0 && scoringEntries.isEmpty() &&
            scoreFailures[index] != true
        ) {
            recordings[index]?.let { path ->
                if (scores[index] == null) scoreRecording(index, File(path))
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
    val promptAudio by produceState<File?>(
        initialValue = null,
        cloudSource,
        entry.section,
        entry.question.readText,
    ) {
        value = withContext(Dispatchers.IO) {
            cloudSource?.let {
                PracticeAudioResolver.resolve(
                    context = context,
                    source = it,
                    sectionText = entry.section.originalContent,
                    groupName = entry.section.typeName,
                    questionText = entry.question.readText,
                )
            }
        }
    }

    val promptImage by produceState<ImageBitmap?>(
        initialValue = null,
        cloudSource,
        entry.section,
    ) {
        value = withContext(Dispatchers.IO) {
            cloudSource?.let {
                PracticeImageResolver.resolve(
                    context = context,
                    source = it,
                    sectionText = entry.section.originalContent,
                    groupName = entry.section.typeName,
                    questionText = entry.question.readText,
                )?.let(::decodePracticeImage)
            }
        }
    }

    LaunchedEffect(index, promptAudio) {
        if (recordingIndex < 0) {
            stopPlayback()
            delay(220)
            promptAudio?.let {
                play(
                    file = it,
                    key = "prompt",
                    startMs = entry.question.readStartMs,
                    endMs = entry.question.readEndMs,
                )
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

            if (!modelReady) {
                ModelDownloadCard(
                    progress = modelProgress,
                    error = modelError,
                    onRetry = { prepareModel() },
                )
            }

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

            promptImage?.let { PromptImageCard(it) }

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
                    val originalText = entry.question.formattedOriginalText.ifBlank {
                        entry.question.readText.takeIf { it != entry.question.question }.orEmpty()
                    }
                    val promptShowsOriginal =
                        entry.question.question == "模仿朗读原文" || entry.question.question.isBlank()
                    if (!promptShowsOriginal && originalText.isNotBlank() &&
                        originalText != entry.question.question
                    ) {
                        FeThinDivider(Modifier.padding(vertical = 4.dp))
                        Text(
                            text = "原文",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = originalText,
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

            when {
                scoringEntries[index] == true -> {
                    TonalCard(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(22.dp))
                            Spacer(Modifier.width(12.dp))
                            Column {
                                Text("本地评测中", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    scoringMessage.ifBlank { "首次使用需解压离线模型，请稍候" },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
                scores[index] != null -> LocalScoreCard(score = scores[index]!!)
                scoringMessage.isNotBlank() -> {
                    Text(
                        text = scoringMessage,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                else -> Unit
            }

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
                text = "录音仅在本机做声学评测，点击提交才上传 ETS100；本页不显示标准答案。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                textAlign = TextAlign.Center,
            )
        }
    }

    if (showSummary) {
        val allRecorded = entries.indices.all { recordings.containsKey(it) }
        val allScored = entries.indices.all { scores[it]?.isEmpty == false }
        val allReadable = entries.indices.all { isReadable(entries[it]) }
        val scored = entries.indices.mapNotNull { scores[it] }.filter { !it.isEmpty }
        val averageStandard = if (scored.isEmpty()) 0.0 else scored.map { it.standardScore }.average()
        val averageReal = if (scored.isEmpty()) 0.0 else scored.map { it.realScore }.average()
        AlertDialog(
            onDismissRequest = { showSummary = false },
            title = { Text("本次做题完成") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("共 ${entries.size} 题；已录音 ${recordings.size} 题，已本地评测 ${scored.size} 题。")
                    if (allScored) {
                        Text(
                            "本地平均 ${formatScore(averageStandard)} / 5（折合 ${(averageReal * 100).roundToInt()}）。",
                        )
                    }
                    Text(
                        "提交会把真实录音与本地声学评分写入 ETS100，并覆盖该作业本次成绩；" +
                            "本地分不是讯飞 ISE 原分。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (!allReadable) {
                        Text(
                            "当前试卷包含非朗读题，暂不支持整卷回传。",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    } else if (!allRecorded || !allScored) {
                        Text(
                            "完成全部题目录音并等待本地评测后，才可提交整卷。",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showSummary = false
                        showSubmitConfirm = true
                    },
                    enabled = allRecorded && allScored && allReadable && !submitting,
                ) {
                    Icon(Icons.Default.Send, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("提交到 ETS100")
                }
            },
            dismissButton = {
                TextButton(onClick = { showSummary = false }) { Text("继续检查") }
            },
        )
    }

    if (showSubmitConfirm) {
        AlertDialog(
            onDismissRequest = { showSubmitConfirm = false },
            title = { Text("确认回传官方") },
            text = {
                Text(
                    "将通过你的 ETS100 登录账号上传 ${entries.size} 条真实录音和本地评分 XML，" +
                        "并终审提交本作业。该操作会覆盖此作业当前成绩，且不可在客户端撤回。",
                )
            },
            confirmButton = {
                Button(onClick = {
                    showSubmitConfirm = false
                    stopPlayback()
                    submitPractice()
                }) { Text("确认提交") }
            },
            dismissButton = {
                TextButton(onClick = { showSubmitConfirm = false }) { Text("取消") }
            },
        )
    }

    if (submitting) {
        AlertDialog(
            onDismissRequest = {},
            title = { Text("正在回传 ETS100") },
            text = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(modifier = Modifier.size(22.dp))
                    Spacer(Modifier.width(12.dp))
                    Text(submitMessage.ifBlank { "处理中" })
                }
            },
            confirmButton = {},
        )
    }

    submitError?.let { error ->
        AlertDialog(
            onDismissRequest = { submitError = null },
            title = { Text("回传失败") },
            text = { Text(error) },
            confirmButton = {
                TextButton(onClick = { submitError = null }) { Text("知道了") }
            },
        )
    }

    submitResult?.let { result ->
        AlertDialog(
            onDismissRequest = { submitResult = null; onBack() },
            title = { Text("已提交 ETS100") },
            text = {
                Text(
                    "已上传 ${result.uploadedCount} 题。官方作业分：${formatScore(result.homeworkPoint)} / 100；" +
                        "本地均分折合 ${(result.averageRealScore * 100).roundToInt()}。",
                )
            },
            confirmButton = {
                TextButton(onClick = { submitResult = null; onBack() }) { Text("完成") }
            },
        )
    }

}

@Composable
private fun ModelDownloadCard(
    progress: Pair<Long, Long>?,
    error: String?,
    onRetry: () -> Unit,
) {
    TonalCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("离线评测模型", style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.weight(1f))
                Text(
                    if (error == null) "后台下载 · 约 40MB" else "下载失败",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (error == null) MaterialTheme.colorScheme.onSurfaceVariant
                    else MaterialTheme.colorScheme.error,
                )
            }
            if (error == null) {
                val downloaded = progress?.first ?: 0L
                val total = progress?.second ?: 0L
                LinearProgressIndicator(
                    progress = {
                        if (total > 0) (downloaded.toFloat() / total).coerceIn(0f, 1f) else 0f
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    if (total > 0) {
                        "正在下载 ${(downloaded * 100 / total)}% · 首次使用自动准备"
                    } else {
                        "正在连接 GitHub 下载源（支持代理回退）"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text(
                    error,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                )
                Button(onClick = onRetry) { Text("重试下载") }
            }
        }
    }
}

@Composable
private fun PromptImageCard(bitmap: ImageBitmap) {
    TonalCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text("题目配图", style = MaterialTheme.typography.labelMedium)
            Image(
                bitmap = bitmap,
                contentDescription = "题目配图",
                modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp),
                contentScale = ContentScale.Fit,
            )
        }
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
    val promptText = if (
        question.readText.isNotBlank() &&
        (question.question == "模仿朗读原文" || question.question.isBlank())
    ) {
        question.readText
    } else {
        question.question
    }
    Text(
        text = promptText.ifBlank { entry.section.title.ifBlank { "第 ${entryIndex + 1} 题" } },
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
                Text("本题原声", style = MaterialTheme.typography.titleSmall)
                Text(
                    if (playing) "正在自动/手动播放，可随时停止" else "进入本题自动播放，也可手动重播",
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
private fun LocalScoreCard(score: LocalSpeechScore) {
    TonalCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                ) {
                    Text(
                        "本地评测",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
                Spacer(Modifier.width(8.dp))
                Text("声学对齐 + 离线识别", style = MaterialTheme.typography.labelSmall)
                Spacer(Modifier.weight(1f))
                Text(
                    "${formatScore(score.standardScore)} / 5",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            LinearProgressIndicator(
                progress = { (score.standardScore / 5.0).toFloat().coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                ScoreMetric("准确度", score.accuracyScore)
                ScoreMetric("流利度", score.fluencyScore)
                ScoreMetric("完整度", score.integrityScore)
            }
            Text(
                "折合 ${(score.realScore * 100).roundToInt()} / 100；语速 ${score.wordsPerMinute} 词/分。" +
                    "本地估计，不等同于讯飞 ISE 原分。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (score.recognizedText.isNotBlank()) {
                Text(
                    "识别：${score.recognizedText.take(120)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                )
            }
        }
    }
}

@Composable
private fun ScoreMetric(label: String, value: Double) {
    Column {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("${formatScore(value)} / 5", style = MaterialTheme.typography.bodyMedium)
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
                    else "真实录音；本地评测，提交作业时才上传官方",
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

private fun decodePracticeImage(file: File): ImageBitmap? = runCatching {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, bounds)
    var sample = 1
    while (bounds.outWidth / sample > 1200 || bounds.outHeight / sample > 1200) sample *= 2
    val options = BitmapFactory.Options().apply { inSampleSize = sample }
    BitmapFactory.decodeFile(file.absolutePath, options)?.asImageBitmap()
}.getOrNull()
