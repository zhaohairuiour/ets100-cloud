package com.shuaiqiu.fuckets100

import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** 纯函数评分核心：输入离线识别 JSON 与音频时长，输出本地声学分。 */
object LocalSpeechScorerCore {

    data class RecognizedWord(val word: String, val startSec: Double, val endSec: Double, val conf: Double)

    fun score(
        targetText: String,
        resultJson: String,
        audioDurationSeconds: Double,
        categoryHint: String = "",
    ): LocalSpeechScore {
        val targetWords = SpeechTextAligner.normalize(targetText)
        val json = runCatching { JSONObject(resultJson) }.getOrNull()
        val resultArray = json?.optJSONArray("result")
        val words = buildList {
            if (resultArray != null) {
                for (i in 0 until resultArray.length()) {
                    val item = resultArray.optJSONObject(i) ?: continue
                    val raw = item.optString("word", "").trim()
                    if (raw.isBlank() || raw == "<unk>") continue
                    add(
                        RecognizedWord(
                            word = raw,
                            startSec = item.optDouble("start", 0.0),
                            endSec = item.optDouble("end", 0.0),
                            conf = item.optDouble("conf", 0.0),
                        ),
                    )
                }
            }
        }
        val recognizedText = words.joinToString(" ") { it.word }
            .ifBlank { json?.optString("text", "").orEmpty().trim() }
        val recognizedNorm = words.map { it.word }.ifEmpty { SpeechTextAligner.normalize(recognizedText) }
        val alignment = SpeechTextAligner.evaluate(targetWords, recognizedNorm)
        val category = categoryHint.ifBlank {
            if (targetWords.size <= 2) "read_word" else "read_sentence"
        }

        if (targetWords.isEmpty() || words.isEmpty()) {
            return emptyScore(targetText, recognizedText, category, audioDurationSeconds, targetWords.size)
        }

        val voicedStart = words.minOf { it.startSec }
        val voicedEnd = words.maxOf { it.endSec }
        val voicedSeconds = max(0.0, voicedEnd - voicedStart)
        if (voicedSeconds < 0.25) {
            return emptyScore(targetText, recognizedText, category, audioDurationSeconds, targetWords.size)
        }

        val coverage = alignment.coverage
        val content = alignment.contentScore
        val avgConf = words.map { it.conf }.average().let { if (it.isFinite()) it else 0.0 }
        val clarity = ((avgConf - 0.60) / 0.40).coerceIn(0.0, 1.0)
        val accuracyNorm = (0.10 + 0.90 * content).coerceIn(0.0, 1.0) * (0.85 + 0.15 * clarity)
        val accuracy = 5.0 * accuracyNorm

        val expectedSeconds = max(0.8, targetWords.size / 2.8)
        val durationCoverage = (voicedSeconds / expectedSeconds).coerceIn(0.0, 1.0)
        val integrityNorm = (0.70 * coverage + 0.30 * durationCoverage).coerceIn(0.0, 1.0)
        val integrity = 5.0 * integrityNorm

        val rate = words.size / voicedSeconds.coerceAtLeast(0.2)
        val rateScore = (1.0 - (abs(rate - 2.3) / 2.3) * 0.60).coerceIn(0.0, 1.0)
        val gaps = words.sortedBy { it.startSec }.zipWithNext { a, b -> max(0.0, b.startSec - a.endSec) }
        val pauseSeconds = gaps.filter { it > 0.25 }.sum()
        val pauseRatio = pauseSeconds / voicedSeconds.coerceAtLeast(0.2)
        val pauseScore = (1.0 - pauseRatio * 1.5).coerceIn(0.0, 1.0)
        val fluencyNorm = (0.55 * rateScore + 0.45 * pauseScore).coerceIn(0.0, 1.0)
        val fluency = 5.0 * fluencyNorm

        val stress = (0.5 * accuracy + 0.5 * fluency).coerceIn(0.0, 5.0)
        val standard = (0.55 * accuracy + 0.25 * fluency + 0.20 * integrity).coerceIn(0.0, 5.0)
        val total = standard
        val real = (total / 5.0).coerceIn(0.0, 1.0)
        val wordsPerMinute = ((words.size / voicedSeconds) * 60.0).roundToInt().coerceAtLeast(0)
        val solidAccuracy = round2(accuracy)
        val solidFluency = round2(fluency)
        val solidIntegrity = round2(integrity)
        val solidStress = round2(stress)
        val solidStandard = round2(standard)
        val solidTotal = round2(total)
        val solidReal = round2(real)

        val timings = targetWords.mapIndexedNotNull { index, word ->
            val match = alignment.matches.firstOrNull { it.targetIndex == index }
            val recognized = match?.let { words.getOrNull(it.recognizedIndex) } ?: return@mapIndexedNotNull null
            LocalWordTiming(
                word = word,
                startMs = (recognized.startSec * 1000).toLong(),
                endMs = (recognized.endSec * 1000).toLong(),
                similarity = round2(match.similarity),
            )
        }
        val detail = JSONObject()
            .put("total_score", fmt(solidTotal))
            .put("choose", "")
            .put("fluency_score", fmt(solidFluency))
            .put("accuracy_score", fmt(solidAccuracy))
            .put("integrity_score", fmt(solidIntegrity))
            .put("standard_score", fmt(solidStandard))
            .put("category", category)
            .put("repeat_mode", if (category == "read_word") -1 else 1)
            .put("version", "3")
            .put("rate_scale", 0)
            .toString()

        val provisional = LocalSpeechScore(
            targetText = targetText,
            recognizedText = recognizedText,
            accuracyScore = solidAccuracy,
            fluencyScore = solidFluency,
            integrityScore = solidIntegrity,
            stressScore = solidStress,
            standardScore = solidStandard,
            totalScore = solidTotal,
            realScore = solidReal,
            wordCount = targetWords.size,
            wordsPerMinute = wordsPerMinute,
            durationSeconds = audioDurationSeconds,
            voicedSeconds = round2(voicedSeconds),
            category = category,
            wordTimings = timings,
            xml = "",
            detailJson = detail,
        )
        return provisional.copy(xml = ScoreXmlBuilder.build(provisional, targetText))
    }

    private fun emptyScore(
        targetText: String,
        recognizedText: String,
        category: String,
        duration: Double,
        wordCount: Int,
    ): LocalSpeechScore {
        val detail = JSONObject()
            .put("total_score", "0.00")
            .put("choose", "")
            .put("fluency_score", "0.00")
            .put("accuracy_score", "0.00")
            .put("integrity_score", "0.00")
            .put("standard_score", "0.00")
            .put("category", category)
            .put("repeat_mode", if (category == "read_word") -1 else 1)
            .put("version", "3")
            .put("rate_scale", 0)
            .toString()
        val score = LocalSpeechScore(
            targetText = targetText,
            recognizedText = recognizedText,
            accuracyScore = 0.0,
            fluencyScore = 0.0,
            integrityScore = 0.0,
            stressScore = 0.0,
            standardScore = 0.0,
            totalScore = 0.0,
            realScore = 0.0,
            wordCount = wordCount,
            wordsPerMinute = 0,
            durationSeconds = duration,
            voicedSeconds = 0.0,
            category = category,
            wordTimings = emptyList(),
            xml = "",
            detailJson = detail,
        )
        return score.copy(xml = ScoreXmlBuilder.build(score, targetText))
    }

    private fun round2(value: Double): Double = (value * 100.0).roundToInt() / 100.0
    private fun fmt(value: Double): String = String.format(Locale.US, "%.2f", value)
    private fun Double.roundToInt(): Int = kotlin.math.round(this).toInt()
}
