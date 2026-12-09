package com.shuaiqiu.fuckets100

/** 单个词的声学对齐结果，用于本地评分 XML 与 UI 诊断。 */
data class LocalWordTiming(
    val word: String,
    val startMs: Long,
    val endMs: Long,
    val similarity: Double,
)

/**
 * 本地声学评测结果。
 *
 * 分数为 0..5 的声学估计，不是讯飞 ISE 原分；[realScore] 是归一化到 0..1 的展示值。
 * 上传 ETS100 时使用 [standardScore] 作为 `score` 字段，并在 `mark_trace_id` 标注 local。
 */
data class LocalSpeechScore(
    val targetText: String,
    val recognizedText: String,
    val accuracyScore: Double,
    val fluencyScore: Double,
    val integrityScore: Double,
    val stressScore: Double,
    val standardScore: Double,
    val totalScore: Double,
    val realScore: Double,
    val wordCount: Int,
    val wordsPerMinute: Int,
    val durationSeconds: Double,
    val voicedSeconds: Double,
    val category: String,
    val wordTimings: List<LocalWordTiming>,
    val xml: String,
    val detailJson: String,
) {
    val isEmpty: Boolean get() = wordCount == 0 || voicedSeconds < 0.25
}

/** 题目级提交信息；globalIndex 与试卷题目顺序一致。 */
data class PracticeAnswer(
    val globalIndex: Int,
    val targetText: String,
    val audioPath: String,
    val useTimeSeconds: Int,
    val score: LocalSpeechScore,
)

data class PracticeSubmitResult(
    val homeworkPoint: Double,
    val averageRealScore: Double,
    val uploadedCount: Int,
    val reportAccepted: Boolean,
)
