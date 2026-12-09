package com.shuaiqiu.fuckets100

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.vosk.Recognizer
import java.io.File

/**
 * 本地朗读评测入口：解码录音 -> Vosk 识别 -> 词级对齐 -> 0..5 分。
 *
 * - 句子：自由识别，保留替换/漏词信息；
 * - 单词/短语（目标词数 <= 2）：语法约束识别，降低小模型对单词的语言模型偏差。
 */
object LocalSpeechEvaluator {

    suspend fun evaluate(
        context: Context,
        audioFile: File,
        targetText: String,
        categoryHint: String = "",
        onModelProgress: ((downloadedBytes: Long, totalBytes: Long) -> Unit)? = null,
    ): LocalSpeechScore = withContext(Dispatchers.IO) {
        val pcm = AudioPcmDecoder.decodeToPcm16kMono(audioFile)
        require(pcm.isNotEmpty()) { "录音解码失败，请重新录制" }
        val model = VoskModelProvider.get(context, onModelProgress)
        val targetWords = SpeechTextAligner.normalize(targetText)
        val grammar = if (targetWords.isNotEmpty() && targetWords.size <= 2) {
            JSONArray().put(targetWords.joinToString(" ")).toString()
        } else {
            null
        }
        val recognizer = if (grammar != null) {
            Recognizer(model, 16_000f, grammar)
        } else {
            Recognizer(model, 16_000f)
        }
        try {
            recognizer.setWords(true)
            var offset = 0
            val chunkSize = 8_192
            while (offset < pcm.size) {
                val count = minOf(chunkSize, pcm.size - offset)
                val chunk = ShortArray(count)
                System.arraycopy(pcm, offset, chunk, 0, count)
                recognizer.acceptWaveForm(chunk, count)
                offset += count
            }
            val resultJson = recognizer.finalResult
            LocalSpeechScorerCore.score(
                targetText = targetText,
                resultJson = resultJson,
                audioDurationSeconds = pcm.size / 16_000.0,
                categoryHint = categoryHint.ifBlank { if (targetWords.size <= 2) "read_word" else "read_sentence" },
            )
        } finally {
            runCatching { recognizer.close() }
        }
    }
}
