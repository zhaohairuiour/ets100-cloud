package com.shuaiqiu.fuckets100

import kotlin.math.max
import kotlin.math.min

/**
 * 目标文本与离线识别结果的对齐器。
 *
 * 只做词级字符相似度 + 动态规划对齐，不依赖云端，也不生成"标准答案"。
 * 输出 contentScore（0..1）和 coverage（命中目标词比例）。
 */
object SpeechTextAligner {

    data class WordMatch(
        val targetIndex: Int,
        val recognizedIndex: Int,
        val similarity: Double,
    )

    data class Result(
        val contentScore: Double,
        val coverage: Double,
        val matches: List<WordMatch>,
    )

    private val contractionMap = mapOf(
        "don't" to "do not", "doesn't" to "does not", "didn't" to "did not",
        "can't" to "can not", "couldn't" to "could not", "won't" to "will not",
        "wouldn't" to "would not", "isn't" to "is not", "aren't" to "are not",
        "wasn't" to "was not", "weren't" to "were not", "haven't" to "have not",
        "hasn't" to "has not", "hadn't" to "had not", "i'm" to "i am",
        "you're" to "you are", "we're" to "we are", "they're" to "they are",
        "i've" to "i have", "you've" to "you have", "we've" to "we have",
        "they've" to "they have", "i'll" to "i will", "you'll" to "you will",
        "we'll" to "we will", "they'll" to "they will", "i'd" to "i would",
        "you'd" to "you would", "we'd" to "we would", "they'd" to "they would",
        "it's" to "it is", "that's" to "that is", "he's" to "he is",
        "she's" to "she is", "there's" to "there is", "here's" to "here is",
        "what's" to "what is", "let's" to "let us",
    )

    fun normalize(text: String): List<String> {
        val cleaned = text.lowercase()
            .replace('’', '\'')
            .replace(Regex("[^a-z0-9' ]"), " ")
            .trim()
        if (cleaned.isEmpty()) return emptyList()
        return cleaned.split(Regex("\\s+")).flatMap { raw ->
            contractionMap[raw]?.split(' ') ?: listOf(raw)
        }.filter { it.isNotBlank() }
    }

    fun evaluate(target: List<String>, recognized: List<String>): Result {
        if (target.isEmpty()) return Result(0.0, 0.0, emptyList())
        if (recognized.isEmpty()) return Result(0.0, 0.0, emptyList())

        val n = target.size
        val m = recognized.size
        val dp = Array(n + 1) { DoubleArray(m + 1) }
        val op = Array(n + 1) { IntArray(m + 1) } // 0 match, 1 delete target, 2 insert recognized
        for (i in 1..n) {
            dp[i][0] = dp[i - 1][0] - 0.65
            op[i][0] = 1
        }
        for (j in 1..m) {
            dp[0][j] = dp[0][j - 1] - 0.65
            op[0][j] = 2
        }
        for (i in 1..n) {
            for (j in 1..m) {
                val sim = wordSimilarity(target[i - 1], recognized[j - 1])
                val match = dp[i - 1][j - 1] + sim
                val delete = dp[i - 1][j] - 0.65
                val insert = dp[i][j - 1] - 0.65
                when {
                    match >= delete && match >= insert -> {
                        dp[i][j] = match; op[i][j] = 0
                    }
                    delete >= insert -> {
                        dp[i][j] = delete; op[i][j] = 1
                    }
                    else -> {
                        dp[i][j] = insert; op[i][j] = 2
                    }
                }
            }
        }

        var i = n
        var j = m
        val matches = mutableListOf<WordMatch>()
        while (i > 0 || j > 0) {
            when (op[i][j]) {
                0 -> {
                    val sim = wordSimilarity(target[i - 1], recognized[j - 1])
                    if (sim >= 0.55) matches.add(WordMatch(i - 1, j - 1, sim))
                    i -= 1; j -= 1
                }
                1 -> i -= 1
                else -> j -= 1
            }
        }
        matches.reverse()
        val total = matches.sumOf { it.similarity }
        return Result(
            contentScore = max(0.0, min(1.0, total / n)),
            coverage = matches.size.toDouble() / n,
            matches = matches,
        )
    }

    fun wordSimilarity(a: String, b: String): Double {
        if (a == b) return 1.0
        if (a.isBlank() || b.isBlank()) return 0.0
        val common = longestCommonPrefix(a, b)
        val aNorm = a.removePrefix(common)
        val bNorm = b.removePrefix(common)
        val suffix = longestCommonSuffix(aNorm, bNorm)
        val aCore = aNorm.removeSuffix(suffix)
        val bCore = bNorm.removeSuffix(suffix)
        val coreSim = if (aCore.isEmpty() && bCore.isEmpty()) 1.0 else
            charSimilarity(aCore, bCore)
        val prefixWeight = common.toDouble() / max(a.length, b.length)
        val suffixWeight = suffix.toDouble() / max(a.length, b.length)
        return max(charSimilarity(a, b), min(1.0, coreSim * 0.75 + prefixWeight * 0.15 + suffixWeight * 0.10))
    }

    private fun longestCommonPrefix(a: String, b: String): String {
        val end = min(a.length, b.length)
        var i = 0
        while (i < end && a[i] == b[i]) i += 1
        return a.substring(0, i)
    }

    private fun longestCommonSuffix(a: String, b: String): String {
        val end = min(a.length, b.length)
        var i = 0
        while (i < end && a[a.length - 1 - i] == b[b.length - 1 - i]) i += 1
        return if (i == 0) "" else a.substring(a.length - i)
    }

    private fun charSimilarity(a: String, b: String): Double {
        if (a == b) return 1.0
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val distance = levenshtein(a, b)
        return max(0.0, 1.0 - distance.toDouble() / max(a.length, b.length))
    }

    private fun levenshtein(a: String, b: String): Int {
        val dp = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = dp[0]
            dp[0] = i
            for (j in 1..b.length) {
                val temp = dp[j]
                dp[j] = min(
                    min(dp[j] + 1, dp[j - 1] + 1),
                    prev + if (a[i - 1] == b[j - 1]) 0 else 1,
                )
                prev = temp
            }
        }
        return dp[b.length]
    }
}
