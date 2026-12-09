package com.shuaiqiu.fuckets100

import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * 生成与 ETS100 历史评分 XML 同构的本地结果。
 *
 * 仅写入本地声学评测得到的句子/词级分数；不伪造音素级后验、不复制历史分数。
 */
object ScoreXmlBuilder {

    fun build(score: LocalSpeechScore, targetText: String): String {
        val category = score.category.ifBlank { if (score.wordCount <= 2) "read_word" else "read_sentence" }
        val targetWords = SpeechTextAligner.normalize(targetText)
        val timings = targetWords.mapIndexed { index, word ->
            score.wordTimings.firstOrNull { it.word.equals(word, ignoreCase = true) }
                ?: fallbackTiming(index, targetWords.size, score.durationSeconds)
        }
        val xml = StringBuilder(4096)
        xml.append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"no\" ?>\n")
        xml.append("<xml_result>\n")
        xml.append("  <").append(category).append(" lan=\"en\" type=\"study\" version=\"V4.2.0R6.62.46.9M4.62.46.9\">\n")
        xml.append("    <rec_paper>\n")
        xml.append("      <read_chapter")
            .append(" accuracy_score=\"").append(fmt(score.accuracyScore)).append('"')
            .append(" beg_pos=\"0\"")
            .append(" content=\"").append(escape(targetText)).append('"')
            .append(" end_pos=\"").append((score.durationSeconds * 1000).toLong()).append('"')
            .append(" fluency_score=\"").append(fmt(score.fluencyScore)).append('"')
            .append(" integrity_score=\"").append(fmt(score.integrityScore)).append('"')
            .append(" is_rejected=\"false\"")
            .append(" standard_score=\"").append(fmt(score.standardScore)).append('"')
            .append(" stress_score=\"").append(fmt(score.stressScore)).append('"')
            .append(" total_score=\"").append(fmt(score.totalScore)).append('"')
            .append(" word_count=\"").append(score.wordCount).append('"')
            .append(" words_per_min=\"").append(score.wordsPerMinute).append("\">\n")
        xml.append("        <sentence")
            .append(" accuracy_score=\"").append(fmt(score.accuracyScore)).append('"')
            .append(" beg_pos=\"0\"")
            .append(" content=\"").append(escape(targetText)).append('"')
            .append(" end_pos=\"").append((score.durationSeconds * 1000).toLong()).append('"')
            .append(" fluency_score=\"").append(fmt(score.fluencyScore)).append('"')
            .append(" index=\"0\"")
            .append(" standard_score=\"").append(fmt(score.standardScore)).append('"')
            .append(" total_score=\"").append(fmt(score.totalScore)).append('"')
            .append(" word_count=\"").append(score.wordCount).append("\">\n")

        targetWords.forEachIndexed { index, word ->
            val timing = timings[index]
            val wordScore = score.standardScore * when {
                index < score.wordTimings.size -> max(0.55, score.wordTimings[index].similarity)
                else -> 1.0
            }
            xml.append("          <word")
                .append(" beg_pos=\"").append(timing.startMs).append('"')
                .append(" content=\"").append(escape(word)).append('"')
                .append(" dp_message=\"0\"")
                .append(" end_pos=\"").append(timing.endMs).append('"')
                .append(" global_index=\"").append(index).append('"')
                .append(" index=\"").append(index).append('"')
                .append(" property=\"0\"")
                .append(" total_score=\"").append(fmt(min(5.0, wordScore))).append('"')
                .append(" werr_msg=\"0\" werr_msg_multi=\"0\"")
                .append(">\n")
            xml.append("          </word>\n")
        }
        xml.append("        </sentence>\n")
        xml.append("      </read_chapter>\n")
        xml.append("    </rec_paper>\n")
        xml.append("  </").append(category).append(">\n")
        xml.append("</xml_result>\n")
        return xml.toString()
    }

    private fun fallbackTiming(index: Int, total: Int, duration: Double): LocalWordTiming {
        val step = duration * 1000.0 / max(1, total)
        return LocalWordTiming("", (index * step).toLong(), ((index + 1) * step).toLong(), 0.0)
    }

    private fun fmt(value: Double): String = String.format(Locale.US, "%.2f", value)

    private fun escape(value: String): String = value
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")
}
