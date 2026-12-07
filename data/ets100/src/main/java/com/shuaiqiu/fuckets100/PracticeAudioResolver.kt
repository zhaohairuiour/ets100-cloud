package com.shuaiqiu.fuckets100

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * 做题模式的听力音频定位：
 * 云端试卷解压目录里，content.json 的 info.audio 指向 material/ 下的音频文件。
 * 这里按 section 的 `info.value` 原文做唯一匹配，避免把别的包音频配错。
 */
object PracticeAudioResolver {

    fun resolve(
        context: Context,
        source: PaperSource.Cloud,
        sectionText: String?,
    ): File? {
        val cacheDir = PaperSourceExporter.cloudCacheDirectory(context, source)
        if (!cacheDir.isDirectory) return null

        val expected = sectionText
            ?.replace(Regex("<[^>]*>"), "")
            ?.trim()
            .orEmpty()

        var matched: File? = null
        var matchCount = 0

        source.contents.forEach { content ->
            val url = PaperSourceExporter.resolveCloudUrl(source.baseUrl, content.url)
            val zipName = PaperSourceExporter.cloudFileName(url)
            val dir = File(cacheDir, zipName.removeSuffix(".zip"))
            if (!dir.isDirectory) return@forEach

            val info = runCatching {
                JSONObject(File(dir, "content.json").readText(Charsets.UTF_8))
                    .optJSONObject("info")
            }.getOrNull()

            if (expected.isNotEmpty() && info != null) {
                val value = info.optString("value", "")
                    .replace(Regex("<[^>]*>"), "")
                    .trim()
                if (value != expected) return@forEach
            }

            val audioName = info?.optString("audio", "").orEmpty()
            val audio = if (audioName.isNotBlank()) {
                File(dir, "material/$audioName")
            } else {
                File(dir, "material/content.mp3")
            }

            if (audio.isFile && audio.length() > 0) {
                matched = audio
                matchCount++
            }
        }

        // 多个包命中同一段材料时不猜，宁可不放音频。
        return if (matchCount == 1) matched else null
    }
}
