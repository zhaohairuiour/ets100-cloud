package com.shuaiqiu.fuckets100

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.vosk.Model
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

/**
 * 离线 Vosk 英文模型加载器。
 *
 * 模型不打包进 APK，首次进入做题页时后台下载到 filesDir；下载支持 GitHub 直连与
 * ghproxy/ghfast 代理回退。下载完成后解压并复用，避免每次启动复制 68MB。
 */
object VoskModelProvider {

    private const val MODEL_VERSION = "2"
    private const val MODEL_FILE_NAME = "vosk-model-small-en-us-0.15.zip"
    private const val MODEL_ASSET_URL =
        "https://github.com/zhaohairuiour/ets100-cloud/releases/download/model-v1/vosk-model-small-en-us-0.15.zip"
    private const val MODEL_PAGES_URL =
        "https://zhaohairuiour.github.io/ets100-cloud/models/vosk-model-small-en-us-0.15.zip"
    private const val MODEL_JSDELIVR_URL =
        "https://fastly.jsdelivr.net/gh/zhaohairuiour/ets100-cloud@main/docs/models/vosk-model-small-en-us-0.15.zip"
    private val DOWNLOAD_URLS = listOf(
        MODEL_JSDELIVR_URL,
        MODEL_ASSET_URL,
        MODEL_PAGES_URL,
        "https://ghproxy.net/$MODEL_ASSET_URL",
        "https://ghfast.top/$MODEL_ASSET_URL",
    )
    private const val MIN_MODEL_ZIP_BYTES = 30L * 1024L * 1024L

    private val mutex = Mutex()

    @Volatile
    private var cachedModel: Model? = null

    fun isReady(context: Context): Boolean {
        val modelDir = modelDir(context)
        val marker = File(modelDir, ".ready")
        return marker.isFile &&
            marker.readText().trim() == MODEL_VERSION &&
            File(modelDir, "am/final.mdl").isFile
    }

    suspend fun prepare(
        context: Context,
        onProgress: ((downloadedBytes: Long, totalBytes: Long) -> Unit)? = null,
    ): Unit = withContext(Dispatchers.IO) {
        if (cachedModel != null) return@withContext
        mutex.withLock {
            if (cachedModel != null) return@withLock
            val modelDir = ensureInstalled(context, onProgress)
            cachedModel = Model(modelDir.absolutePath)
        }
    }

    suspend fun get(
        context: Context,
        onProgress: ((downloadedBytes: Long, totalBytes: Long) -> Unit)? = null,
    ): Model {
        prepare(context, onProgress)
        return cachedModel ?: error("Vosk 模型未就绪")
    }

    private fun modelDir(context: Context): File = File(File(context.filesDir, "vosk"), "model-en-us")

    private fun ensureInstalled(
        context: Context,
        onProgress: ((Long, Long) -> Unit)?,
    ): File {
        val root = File(context.filesDir, "vosk").apply { mkdirs() }
        val modelDir = modelDir(context)
        val marker = File(modelDir, ".ready")
        if (marker.isFile && marker.readText().trim() == MODEL_VERSION &&
            File(modelDir, "am/final.mdl").isFile
        ) return modelDir

        if (modelDir.exists()) modelDir.deleteRecursively()
        val zipFile = File(root, MODEL_FILE_NAME)
        if (!isUsableZip(zipFile)) {
            zipFile.delete()
            downloadModel(root, zipFile, onProgress)
        }
        require(isUsableZip(zipFile)) { "离线模型包不完整，请重试下载" }

        val temp = File(root, "model-en-us.part")
        if (temp.exists()) temp.deleteRecursively()
        temp.mkdirs()
        try {
            ZipInputStream(zipFile.inputStream().buffered(64 * 1024)).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val name = entry.name.replace('\\', '/')
                    val relative = name.substringAfter('/', "")
                    if (relative.isNotBlank() && !entry.isDirectory && ".." !in relative.split('/')) {
                        val out = File(temp, relative)
                        out.parentFile?.mkdirs()
                        out.outputStream().buffered(64 * 1024).use { output ->
                            zip.copyTo(output, 64 * 1024)
                        }
                    }
                    zip.closeEntry()
                }
            }
            if (temp.renameTo(modelDir).not() && !modelDir.exists()) {
                temp.copyRecursively(modelDir, overwrite = true)
                temp.deleteRecursively()
            }
            if (!File(modelDir, "am/final.mdl").isFile) {
                throw IllegalStateException("Vosk 模型解压不完整")
            }
            File(modelDir, ".ready").writeText(MODEL_VERSION)
            zipFile.delete()
            return modelDir
        } catch (e: Exception) {
            temp.deleteRecursively()
            modelDir.deleteRecursively()
            throw e
        }
    }

    private fun downloadModel(
        root: File,
        target: File,
        onProgress: ((Long, Long) -> Unit)?,
    ) {
        val part = File(root, "$MODEL_FILE_NAME.part")
        var lastError: String? = null
        for (url in DOWNLOAD_URLS) {
            part.delete()
            val result = runCatching {
                downloadUrl(url, part, onProgress)
                require(isUsableZip(part)) { "下载结果不是完整模型 ZIP" }
                if (!part.renameTo(target)) {
                    part.copyTo(target, overwrite = true)
                }
            }
            if (result.isSuccess) {
                part.delete()
                return
            }
            lastError = result.exceptionOrNull()?.message
            part.delete()
        }
        throw IllegalStateException("离线模型下载失败：${lastError ?: "网络不可用"}")
    }

    private fun downloadUrl(
        url: String,
        target: File,
        onProgress: ((Long, Long) -> Unit)?,
    ) {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15_000
            readTimeout = 60_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Mozilla/5.0 ETS100")
            setRequestProperty("Accept", "application/octet-stream")
            setRequestProperty("Accept-Encoding", "identity")
            setRequestProperty("Cache-Control", "no-cache")
        }
        try {
            val code = connection.responseCode
            if (code !in 200..299) {
                throw IllegalException("模型下载 HTTP $code（${url.substringAfter("://").substringBefore("/")}）")
            }
            val total = connection.contentLengthLong.takeIf { it > 0 } ?: -1L
            var downloaded = 0L
            connection.inputStream.use { input ->
                FileOutputStream(target).buffered(64 * 1024).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        onProgress?.invoke(downloaded, total)
                    }
                }
            }
            if (total > 0 && downloaded < total) throw IllegalException("模型下载不完整")
        } finally {
            connection.disconnect()
        }
    }

    private fun isUsableZip(file: File): Boolean {
        if (!file.isFile || file.length() < MIN_MODEL_ZIP_BYTES) return false
        val header = ByteArray(4)
        runCatching {
            file.inputStream().use { it.read(header) }
        }.getOrElse { return false }
        return header[0] == 0x50.toByte() && header[1] == 0x4B.toByte()
    }

    private fun IllegalException(message: String): IllegalStateException = IllegalStateException(message)
}
