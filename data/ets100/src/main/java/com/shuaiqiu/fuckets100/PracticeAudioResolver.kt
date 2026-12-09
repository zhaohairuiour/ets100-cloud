package com.shuaiqiu.fuckets100

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * 做题模式的听力音频定位：
 * 云端试卷解压目录里，content.json 的 info.audio 指向 material/ 下的音频文件。
 * 先按 section 原文匹配；合并卷没有原文时按 group_name / 逐句 readText 兜底。
 */
object PracticeAudioResolver {

    fun resolve(
        context: Context,
        source: PaperSource.Cloud,
        sectionText: String?,
        groupName: String = "",
        questionText: String = "",
    ): File? {
        val cacheDir = PaperSourceExporter.cloudCacheDirectory(context, source)
        if (!cacheDir.isDirectory) return null
        val expected = clean(sectionText)
        val readText = clean(questionText)

        var matched: File? = null
        var matchCount = 0

        source.contents.forEach { content ->
            val url = PaperSourceExporter.resolveCloudUrl(source.baseUrl, content.url)
            val zipName = PaperSourceExporter.cloudFileName(url)
            val dir = File(cacheDir, zipName.removeSuffix(".zip"))
            if (!dir.isDirectory) return@forEach

            val info = readInfo(dir)
            val value = clean(info?.optString("value", ""))
            val title = clean(info?.optString("title", ""))
            val subTexts = readSubTexts(info)

            val materialMatch = when {
                expected.isNotEmpty() -> value == expected
                readText.isNotEmpty() -> value == readText || subTexts.any { it == readText }
                groupName.isNotBlank() -> content.groupName == groupName && (title.isBlank() || title == groupName)
                else -> true
            }
            if (!materialMatch) return@forEach

            val audioName = info?.optString("audio", "").orEmpty()
            val audio = when {
                audioName.isBlank() -> File(dir, "material/content.mp3")
                audioName.startsWith("http") -> null
                else -> File(dir, "material/${audioName.substringAfterLast('/')}")
            }
            if (audio != null && audio.isFile && audio.length() > 0) {
                matched = audio
                matchCount++
            }
        }

        // 多个包命中同一段材料时不猜，宁可不放音频。
        return if (matchCount == 1) matched else null
    }

    private fun readInfo(dir: File): JSONObject? = runCatching {
        JSONObject(File(dir, "content.json").readText(Charsets.UTF_8)).optJSONObject("info")
    }.getOrNull()

    private fun readSubTexts(info: JSONObject?): List<String> {
        val list = info?.optJSONArray("sublist") ?: return emptyList()
        return (0 until list.length()).mapNotNull { index ->
            clean(list.optJSONObject(index)?.optString("text", ""))
        }
    }

    private fun clean(value: String?): String =
        value.orEmpty().replace(Regex("<[^>]*>"), "").trim()
}
