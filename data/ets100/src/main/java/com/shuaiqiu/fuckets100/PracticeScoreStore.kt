package com.shuaiqiu.fuckets100

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.charset.StandardCharsets

/**
 * 做题成绩本地持久化。
 *
 * 每题评分完成即写入 JSON；提交时只从 JSON 读取，不再依赖 Compose 内存变量。
 * 文件与录音放在同一目录，便于整卷清理或迁移。
 */
object PracticeScoreStore {

    private const val FILE_VERSION = 1

    fun scoreFile(context: Context, paper: ETS100AnswerReader.Paper): File =
        File(practiceDir(context, paper), "scores.json")

    fun practiceDir(context: Context, paper: ETS100AnswerReader.Paper): File =
        File(context.filesDir, "practice/${paper.paperId}_${paper.title.hashCode()}")

    fun recordingFile(context: Context, paper: ETS100AnswerReader.Paper, index: Int): File =
        File(practiceDir(context, paper), "q$index.m4a")

    fun load(context: Context, paper: ETS100AnswerReader.Paper): List<PracticeAnswer> =
        runCatching { readAnswers(scoreFile(context, paper)) }.getOrDefault(emptyList())

    fun save(context: Context, paper: ETS100AnswerReader.Paper, answers: List<PracticeAnswer>): Boolean =
        runCatching { writeAnswers(scoreFile(context, paper), paper, answers) }.getOrDefault(false)

    fun saveAnswer(
        context: Context,
        paper: ETS100AnswerReader.Paper,
        answer: PracticeAnswer,
    ): Boolean {
        val current = load(context, paper).associateBy { it.globalIndex }.toMutableMap()
        current[answer.globalIndex] = answer
        return save(context, paper, current.values.sortedBy { it.globalIndex })
    }

    fun removeAnswer(context: Context, paper: ETS100AnswerReader.Paper, index: Int): Boolean {
        val current = load(context, paper).filterNot { it.globalIndex == index }
        return save(context, paper, current)
    }

    fun readAnswers(file: File): List<PracticeAnswer> {
        if (!file.isFile) return emptyList()
        val root = JSONObject(file.readText(StandardCharsets.UTF_8))
        val array = root.optJSONArray("answers") ?: return emptyList()
        return (0 until array.length()).mapNotNull { i ->
            val item = array.optJSONObject(i) ?: return@mapNotNull null
            val score = item.optJSONObject("score") ?: return@mapNotNull null
            runCatching {
                PracticeAnswer(
                    globalIndex = item.optInt("index", -1),
                    targetText = item.optString("targetText", ""),
                    audioPath = item.optString("audioPath", ""),
                    useTimeSeconds = item.optInt("useTimeSeconds", 3),
                    score = scoreFromJson(score),
                )
            }.getOrNull()
        }.filter { it.globalIndex >= 0 && it.audioPath.isNotBlank() && !it.score.isEmpty }
    }

    private fun writeAnswers(
        file: File,
        paper: ETS100AnswerReader.Paper,
        answers: List<PracticeAnswer>,
    ): Boolean {
        file.parentFile?.mkdirs()
        val root = JSONObject()
            .put("version", FILE_VERSION)
            .put("paperId", paper.paperId)
            .put("paperTitle", paper.title)
            .put("source", (paper.source as? PaperSource.Cloud)?.homeworkId.orEmpty())
            .put("updatedAt", System.currentTimeMillis())
        val array = JSONArray()
        answers.sortedBy { it.globalIndex }.forEach { answer ->
            array.put(
                JSONObject()
                    .put("index", answer.globalIndex)
                    .put("targetText", answer.targetText)
                    .put("audioPath", answer.audioPath)
                    .put("useTimeSeconds", answer.useTimeSeconds)
                    .put("score", scoreToJson(answer.score)),
            )
        }
        root.put("answers", array)

        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(root.toString(2), StandardCharsets.UTF_8)
        if (!tmp.renameTo(file)) {
            tmp.copyTo(file, overwrite = true)
            tmp.delete()
        }
        return file.isFile && file.length() > 0
    }

    private fun scoreToJson(score: LocalSpeechScore): JSONObject = JSONObject()
        .put("targetText", score.targetText)
        .put("recognizedText", score.recognizedText)
        .put("accuracyScore", score.accuracyScore)
        .put("fluencyScore", score.fluencyScore)
        .put("integrityScore", score.integrityScore)
        .put("stressScore", score.stressScore)
        .put("standardScore", score.standardScore)
        .put("totalScore", score.totalScore)
        .put("realScore", score.realScore)
        .put("wordCount", score.wordCount)
        .put("wordsPerMinute", score.wordsPerMinute)
        .put("durationSeconds", score.durationSeconds)
        .put("voicedSeconds", score.voicedSeconds)
        .put("category", score.category)
        .put("xml", score.xml)
        .put("detailJson", score.detailJson)

    private fun scoreFromJson(json: JSONObject): LocalSpeechScore = LocalSpeechScore(
        targetText = json.optString("targetText", ""),
        recognizedText = json.optString("recognizedText", ""),
        accuracyScore = json.optDouble("accuracyScore", 0.0),
        fluencyScore = json.optDouble("fluencyScore", 0.0),
        integrityScore = json.optDouble("integrityScore", 0.0),
        stressScore = json.optDouble("stressScore", 0.0),
        standardScore = json.optDouble("standardScore", 0.0),
        totalScore = json.optDouble("totalScore", 0.0),
        realScore = json.optDouble("realScore", 0.0),
        wordCount = json.optInt("wordCount", 0),
        wordsPerMinute = json.optInt("wordsPerMinute", 0),
        durationSeconds = json.optDouble("durationSeconds", 0.0),
        voicedSeconds = json.optDouble("voicedSeconds", 0.0),
        category = json.optString("category", "read_sentence"),
        wordTimings = emptyList(),
        xml = json.optString("xml", ""),
        detailJson = json.optString("detailJson", "{}"),
    )
}
