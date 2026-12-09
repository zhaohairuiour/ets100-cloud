package com.shuaiqiu.fuckets100

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.vosk.Model
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicLong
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

    // 与 docs/models/model-parts.json 保持一致；64 片并行下载，单线约 1.5MB/s。
    private const val MODEL_TOTAL_BYTES = 41_205_931L
    private const val MODEL_PART_COUNT = 64
    private const val MODEL_PART_SIZE = 643_843L
    private const val MODEL_PARTS_DIR = "model-parts"
    private val MODEL_PART_BASE_URLS = listOf(
        "https://fastly.jsdelivr.net/gh/zhaohairuiour/ets100-cloud@main/docs/models/parts",
        "https://zhaohairuiour.github.io/ets100-cloud/models/parts",
        "https://raw.githubusercontent.com/zhaohairuiour/ets100-cloud/main/docs/models/parts",
    )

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

    private suspend fun ensureInstalled(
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
            runCatching {
                downloadModelParts(root, zipFile, onProgress)
            }.onFailure {
                // 分片源全部失败时退回整包源，避免用户卡死。
                downloadModel(root, zipFile, onProgress)
            }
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

    private suspend fun downloadModelParts(
        root: File,
        target: File,
        onProgress: ((Long, Long) -> Unit)?,
    ) = coroutineScope {
        val partsDir = File(root, MODEL_PARTS_DIR).apply { mkdirs() }
        val progress = AtomicLong(
            (0 until MODEL_PART_COUNT).sumOf { index ->
                val part = File(partsDir, partName(index))
                if (part.isFile && part.length() == partSize(index)) part.length() else 0L
            }
        )
        onProgress?.invoke(progress.get(), MODEL_TOTAL_BYTES)
        val bases = probePartBases()
        val permits = Semaphore(12)
        val results = (0 until MODEL_PART_COUNT).map { index ->
            async(Dispatchers.IO) {
                permits.withPermit {
                    downloadPart(partsDir, index, bases, progress, onProgress)
                }
            }
        }.awaitAll()
        results.firstOrNull { it != null }?.let { throw it as Exception }

        val assembled = File(root, "$MODEL_FILE_NAME.assembling")
        assembled.delete()
        FileOutputStream(assembled).buffered(64 * 1024).use { output ->
            for (index in 0 until MODEL_PART_COUNT) {
                val part = File(partsDir, partName(index))
                val expected = partSize(index)
                require(part.isFile && part.length() == expected) {
                    "模型分片 ${partName(index)} 大小异常"
                }
                part.inputStream().buffered(64 * 1024).use { input -> input.copyTo(output) }
            }
        }
        require(assembled.length() == MODEL_TOTAL_BYTES) {
            "模型合并大小异常：${assembled.length()} / $MODEL_TOTAL_BYTES"
        }
        require(isUsableZip(assembled)) { "模型合并结果不是完整 ZIP" }
        if (!assembled.renameTo(target)) {
            assembled.copyTo(target, overwrite = true)
            assembled.delete()
        }
        partsDir.deleteRecursively()
        onProgress?.invoke(MODEL_TOTAL_BYTES, MODEL_TOTAL_BYTES)
    }

    private suspend fun probePartBases(): List<String> = coroutineScope {
        val sampled = MODEL_PART_BASE_URLS.map { base ->
            async(Dispatchers.IO) {
                base to probePartBase(base)
            }
        }.awaitAll()
        sampled.filter { it.second > 0.0 }
            .sortedByDescending { it.second }
            .map { it.first }
            .ifEmpty { MODEL_PART_BASE_URLS }
    }

    /** 只读 64KB 抽样，按 bytes/ms 排序；避免固定顺序在慢源上依次超时。 */
    private fun probePartBase(base: String): Double {
        val started = System.currentTimeMillis()
        var bytes = 0L
        val connection = runCatching {
            (URL("$base/${partName(0)}").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 6_000
                readTimeout = 10_000
                instanceFollowRedirects = true
                setRequestProperty("Range", "bytes=0-65535")
                setRequestProperty("User-Agent", "Mozilla/5.0 ETS100")
                setRequestProperty("Accept-Encoding", "identity")
            }
        }.getOrNull() ?: return 0.0
        try {
            if (connection.responseCode !in 200..299) return 0.0
            connection.inputStream.use { input ->
                val buffer = ByteArray(16 * 1024)
                while (bytes < 64 * 1024) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    bytes += read
                }
            }
        } catch (_: Exception) {
            return 0.0
        } finally {
            connection.disconnect()
        }
        val elapsed = (System.currentTimeMillis() - started).coerceAtLeast(1L)
        return bytes.toDouble() / elapsed
    }

    private fun downloadPart(
        partsDir: File,
        index: Int,
        bases: List<String>,
        progress: AtomicLong,
        onProgress: ((Long, Long) -> Unit)?,
    ): Exception? {
        val target = File(partsDir, partName(index))
        val expected = partSize(index)
        if (target.isFile && target.length() == expected) return null
        target.delete()
        var lastError: Exception? = null

        for (base in bases) {
            val url = "$base/${partName(index)}"
            var downloadedInAttempt = 0L
            val result = runCatching {
                downloadUrl(url, target) { downloaded, _ ->
                    val delta = downloaded - downloadedInAttempt
                    if (delta > 0) {
                        downloadedInAttempt = downloaded
                        onProgress?.invoke(
                            progress.addAndGet(delta).coerceAtMost(MODEL_TOTAL_BYTES),
                            MODEL_TOTAL_BYTES,
                        )
                    }
                }
                require(target.isFile && target.length() == expected) {
                    "模型分片 ${partName(index)} 下载不完整：${target.length()} / $expected"
                }
            }
            if (result.isSuccess) return null
            lastError = result.exceptionOrNull() as? Exception
                ?: IllegalStateException(result.exceptionOrNull()?.message)
            progress.addAndGet(-downloadedInAttempt)
            target.delete()
        }
        return IllegalStateException(
            "模型分片 ${partName(index)} 下载失败：${lastError?.message ?: "网络不可用"}"
        )
    }

    private fun partName(index: Int): String = "part-%03d".format(index)

    private fun partSize(index: Int): Long = if (index == MODEL_PART_COUNT - 1) {
        MODEL_TOTAL_BYTES - MODEL_PART_SIZE * (MODEL_PART_COUNT - 1)
    } else {
        MODEL_PART_SIZE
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
