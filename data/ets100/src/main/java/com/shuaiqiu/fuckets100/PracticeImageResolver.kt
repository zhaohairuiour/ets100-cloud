package com.shuaiqiu.fuckets100

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.net.URL

/**
 * 云端做题页的配图定位：content.json 的 info.image 指向 material/ 下的图片。
 * 短文复述等题型没有配图时返回 null，不伪造占位图。
 */
object PracticeImageResolver {

    private val IMAGE_KEYS = listOf("image", "img", "picture", "pic", "cover")
    private val IMAGE_EXTENSIONS = setOf("png", "jpg", "jpeg", "webp", "gif")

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
            val info = readInfo(dir) ?: return@forEach

            val value = clean(info.optString("value", ""))
            val title = clean(info.optString("title", ""))
            val subTexts = readSubTexts(info)
            val materialMatch = when {
                expected.isNotEmpty() -> value == expected
                readText.isNotEmpty() -> value == readText || subTexts.any { it == readText }
                groupName.isNotBlank() -> content.groupName == groupName && (title.isBlank() || title == groupName)
                else -> true
            }
            if (!materialMatch) return@forEach

            val image = findImage(cacheDir, dir, info)
            if (image != null) {
                matched = image
                matchCount++
            }
        }
        return if (matchCount == 1) matched else null
    }

    private fun findImage(cacheDir: File, dir: File, info: JSONObject): File? {
        for (key in IMAGE_KEYS) {
            val raw = info.optString(key, "").trim()
            if (raw.isBlank()) continue
            if (raw.startsWith("http://") || raw.startsWith("https://")) {
                return downloadRemote(cacheDir, raw)
            }
            val name = raw.substringAfterLast('/')
            val file = File(dir, "material/$name")
            if (file.isFile && file.length() > 0) return file
        }
        val material = File(dir, "material")
        if (!material.isDirectory) return null
        return material.listFiles()
            ?.filter { it.isFile && it.extension.lowercase() in IMAGE_EXTENSIONS && it.length() > 0 }
            ?.sortedBy { it.name }
            ?.firstOrNull()
    }

    private fun downloadRemote(cacheDir: File, url: String): File? = runCatching {
        val ext = url.substringBefore('?').substringAfterLast('.', "jpg").lowercase()
            .takeIf { it in IMAGE_EXTENSIONS } ?: "jpg"
        val target = File(cacheDir, "practice_image_${Integer.toHexString(url.hashCode())}.$ext")
        if (target.isFile && target.length() > 0) return target
        URL(url).openConnection().apply {
            connectTimeout = 15_000
            readTimeout = 30_000
        }.getInputStream().use { input ->
            target.outputStream().use { output -> input.copyTo(output) }
        }
        target.takeIf { it.length() > 0 }
    }.getOrNull()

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
