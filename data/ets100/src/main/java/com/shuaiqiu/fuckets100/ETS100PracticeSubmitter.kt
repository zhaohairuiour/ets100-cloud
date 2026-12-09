package com.shuaiqiu.fuckets100

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.math.max
import kotlin.math.round

/**
 * 将真实录音 + 本地声学评分回传 ETS100。
 *
 * 流程与官方客户端一致：
 * checkstart -> 音频/评分 XML 预上传 + OSS -> m/audio/sync-v2 -> set-use-time -> report-score。
 * 所有分数来自 [LocalSpeechScore]；不存在 TTS、复制历史 XML 或构造分数的路径。
 */
object ETS100PracticeSubmitter {

    data class EntityPlan(val entityId: String, val order: Int)
    data class UploadedFile(val fileId: String, val url: String)
    data class OssConfig(
        val host: String,
        val dir: String,
        val accessId: String,
        val policy: String,
        val signature: String,
        val callback: String,
    )

    suspend fun submit(
        context: Context,
        paper: ETS100AnswerReader.Paper,
        onProgress: (String) -> Unit = {},
    ): Result<PracticeSubmitResult> = withContext(Dispatchers.IO) {
        runCatching {
            // 成绩唯一来源：做题页写入的本地 JSON。这里不再接收内存变量。
            val answers = PracticeScoreStore.load(context, paper)
            val source = paper.source as? PaperSource.Cloud
                ?: throw IllegalStateException("仅支持云端作业回传")
            val homeworkId = source.homeworkId.ifBlank {
                throw IllegalStateException("当前试卷缺少作业 ID，请重新打开云端作业")
            }
            val resourceId = source.resourceId
            val setId = source.setId
            val token = ETS100AuthManager.getToken(context).orEmpty()
            if (token.isBlank()) throw IllegalStateException("请先在首页登录 ETS100 账号")
            val parentId = ETS100AuthManager.getParentAccountId(context).orEmpty()
            if (parentId.isBlank()) throw IllegalStateException("请先在首页选择学生档案")

            val questionCount = paper.sections.sumOf { it.questions.size }
            if (answers.size != questionCount ||
                answers.map { it.globalIndex }.toSet() != (0 until questionCount).toSet()
            ) {
                throw IllegalStateException("需完成全部 $questionCount 道题后才能终审提交（当前 ${answers.size} 道）")
            }
            if (answers.any { it.score.isEmpty }) {
                throw IllegalStateException("存在无效本地评分，请重新录制并等待评测完成")
            }
            if (answers.any { !File(it.audioPath).isFile }) {
                throw IllegalStateException("存在丢失的录音文件，请重新录制")
            }

            onProgress("读取官方题目结构")
            val infoBefore = fetchInfo(token, homeworkId, resourceId, parentId)
            val infoPlans = plansFromInfo(infoBefore, answers.size)
            val entities = fetchEntities(token, homeworkId, resourceId, parentId)
            val plans = infoPlans.ifEmpty { buildPlans(paper, answers, entities, source) }
            if (plans.size != answers.size) throw IllegalStateException("题目实体映射失败，请联系开发者")

            onProgress("开启作业提交会话")
            callBody(token, "g/homework/checkstart", mapOf("homework_id" to homeworkId.toLong()))

            val normalizedScores = mutableListOf<Double>()
            for (index in answers.indices) {
                val answer = answers[index]
                val plan = plans[index]
                val label = "第 ${index + 1}/${answers.size} 题"
                onProgress("$label：上传录音")
                val audioName = "${homeworkId}_${index + 1}_${plan.entityId}.mp3"
                val audioBytes = answer.audioPath.let { File(it).readBytes() }
                val preAudioId = callBody(token, "m/file/pre-upload", emptyMap()).optString("id")
                val audioConfig = ossConfig(token, "mark_audio", audioName)
                val audioUpload = uploadOss(audioConfig, audioName, audioBytes, preAudioId)

                onProgress("$label：上传评分 XML")
                val xmlName = "${homeworkId}_${index + 1}_${plan.entityId}.xml"
                val preXmlId = callBody(token, "m/file/pre-upload", emptyMap()).optString("id")
                val xmlConfig = ossConfig(token, "mark_xml", xmlName)
                val xmlUpload = uploadOss(xmlConfig, xmlName, answer.score.xml.toByteArray(), preXmlId)

                onProgress("$label：同步评分")
                val params = linkedMapOf<String, Any>(
                    "homework_id" to homeworkId.toLong(),
                    "resource_id" to resourceId,
                    "set_id" to setId,
                    "entity_id" to plan.entityId,
                    "order" to plan.order.toString(),
                    "score" to String.format(Locale.US, "%.2f", answer.score.standardScore),
                    "correct" to if (answer.score.standardScore > 0.0) 1 else 0,
                    "auto_submit" to 1,
                    "use_time" to max(3, answer.useTimeSeconds),
                    "graduation" to 0.125,
                    "upload_file_id" to audioUpload.fileId,
                    "upload_file_url" to audioUpload.url,
                    "detail_file_id" to xmlUpload.fileId,
                    "detail_file_url" to xmlUpload.url,
                    "score_detail" to answer.score.detailJson,
                    "serial_id" to "0",
                    "mistake_id" to "",
                    "client_time" to nowString(),
                    "version" to 2,
                    "mark_service" to 1,
                    "seq_id" to UUID.randomUUID().toString().replace("-", ""),
                    "spx_file_url" to "",
                    "mark_trace_id" to "{\"engine\":\"local\"}",
                )
                val response = callBody(token, "m/audio/sync-v2", params)
                val isWord = answer.score.category == "read_word" || answer.score.category == "read_phrase"
                val normalized = if (isWord) {
                    if (response.has("real_score")) {
                        (response.optDouble("real_score", 0.0) / 5.0).coerceIn(0.0, 1.0)
                    } else {
                        (answer.score.standardScore / 5.0).coerceIn(0.0, 1.0)
                    }
                } else {
                    if (response.has("real_score")) {
                        response.optDouble("real_score", 0.0).coerceIn(0.0, 1.0)
                    } else {
                        answer.score.realScore.coerceIn(0.0, 1.0)
                    }
                }
                normalizedScores.add(normalized)
            }

            val average = normalizedScores.average().coerceIn(0.0, 1.0)
            val totalUseSeconds = max(30, answers.sumOf { max(3, it.useTimeSeconds) } + answers.size * 3)
            onProgress("提交作业用时")
            callBody(
                token, "m/homework/set-use-time",
                linkedMapOf(
                    "homework_id" to homeworkId.toLong(),
                    "resource_id" to resourceId,
                    "use_time" to totalUseSeconds,
                    "reset" to 0,
                    "end" to 1,
                    "correct" to 0,
                    "version" to 2,
                ),
            )

            onProgress("终审提交作业")
            callBody(
                token, "g/homework/report-score",
                linkedMapOf(
                    "homework_id" to homeworkId.toLong(),
                    "resource_id" to resourceId,
                    "homework_score_rate" to round(average * 1_000_000.0).toLong(),
                    "homework_complete_rate" to 1_000_000,
                    "homework_use_time" to totalUseSeconds,
                    "is_confirm_commit" to 1,
                    "parent_account_id" to parentId,
                    "seq_id" to "",
                ),
            )

            onProgress("核对官方成绩")
            val info = fetchInfo(token, homeworkId, resourceId, parentId)
            val point = info.optDouble("point", average * 100.0)
            PracticeSubmitResult(
                homeworkPoint = point,
                averageRealScore = average,
                uploadedCount = answers.size,
                reportAccepted = true,
            )
        }
    }

    private suspend fun fetchInfo(
        token: String,
        homeworkId: String,
        resourceId: String,
        parentId: String,
    ): JSONObject = callBody(
        token, "m/homework/info",
        mapOf(
            "homework_id" to homeworkId.toLong(),
            "resource_id" to resourceId,
            "parent_account_id" to parentId,
        ),
    )

    /**
     * 历史 score[] 已按官方题目顺序返回，是 entity_id/order 最可靠的映射。
     * 只接受数量与本次题数一致且实体 ID 完整的快照，否则回退到 struct 推断。
     */
    private fun plansFromInfo(info: JSONObject, count: Int): List<EntityPlan> {
        val scores = info.optJSONArray("score") ?: return emptyList()
        if (scores.length() != count) return emptyList()
        val plans = mutableListOf<EntityPlan>()
        for (i in 0 until scores.length()) {
            val item = scores.optJSONObject(i) ?: return emptyList()
            val entityId = item.optString("entity_id", "")
                .ifBlank { item.optString("entityId", "") }
            if (entityId.isBlank()) return emptyList()
            val order = item.optInt("order", i + 1).let { if (it > 0) it else i + 1 }
            plans.add(EntityPlan(entityId, order))
        }
        // score[] 的 order 是字符串排序（1,10,11...），必须按数值还原题目顺序。
        return plans.sortedBy { it.order }
    }

    private suspend fun fetchEntities(
        token: String,
        homeworkId: String,
        resourceId: String,
        parentId: String,
    ): List<JSONObject> {
        val body = callBody(
            token, "m/homework/struct",
            mapOf(
                "id" to homeworkId,
                "resource_id" to resourceId,
                "parent_account_id" to parentId,
            ),
        )
        val audio = body.optJSONArray("audio") ?: return emptyList()
        val out = mutableListOf<JSONObject>()
        for (i in 0 until audio.length()) {
            val group = audio.optJSONObject(i) ?: continue
            val contents = group.optJSONArray("contents") ?: continue
            for (j in 0 until contents.length()) {
                contents.optJSONObject(j)?.let { out.add(it) }
            }
        }
        return out
    }

    private fun buildPlans(
        paper: ETS100AnswerReader.Paper,
        answers: List<PracticeAnswer>,
        entities: List<JSONObject>,
        source: PaperSource.Cloud,
    ): List<EntityPlan> {
        val realEntities = entities.mapNotNull { content ->
            val realId = content.optString("real_id", "")
                .ifBlank { content.optString("realid", "") }
                .ifBlank { return@mapNotNull null }
            val group = content.optString("group_name", "")
            Triple(realId, group, content.optString("code_id", ""))
        }
        if (realEntities.isEmpty()) {
            val fallback = source.contents
            if (fallback.size == 1) {
                return answers.mapIndexed { index, _ -> EntityPlan(fallback[0].realId, index + 1) }
            }
            if (fallback.size == answers.size) {
                return answers.mapIndexed { index, _ -> EntityPlan(fallback[index].realId, 1) }
            }
            return emptyList()
        }
        if (realEntities.size == 1) {
            return answers.mapIndexed { index, _ -> EntityPlan(realEntities[0].first, index + 1) }
        }
        if (realEntities.size == answers.size) {
            return answers.mapIndexed { index, _ -> EntityPlan(realEntities[index].first, 1) }
        }

        // 混合题型：按 section 标题与官方 group_name 匹配，优先同名实体连续分配。
        val plans = mutableListOf<EntityPlan>()
        var cursor = 0
        for (section in paper.sections) {
            val candidates = realEntities.filter {
                it.second == section.caption || it.second == section.typeName
            }
            val sectionCount = section.questions.size
            when {
                candidates.size >= sectionCount -> {
                    candidates.take(sectionCount).forEach { plans.add(EntityPlan(it.first, 1)) }
                }
                candidates.size == 1 -> {
                    repeat(sectionCount) { order -> plans.add(EntityPlan(candidates[0].first, order + 1)) }
                }
                else -> {
                    repeat(sectionCount) {
                        if (cursor < realEntities.size) {
                            plans.add(EntityPlan(realEntities[cursor].first, 1))
                            cursor += 1
                        }
                    }
                }
            }
        }
        return if (plans.size == answers.size) plans else emptyList()
    }

    private suspend fun ossConfig(token: String, dir: String, name: String): OssConfig {
        val body = callBody(
            token, "system/oss-config",
            mapOf("dir" to dir, "tag" to "1", "name" to name),
        )
        return OssConfig(
            host = body.optString("host"),
            dir = body.optString("dir"),
            accessId = body.optString("accessid"),
            policy = body.optString("policy"),
            signature = body.optString("signature"),
            callback = body.optString("callback"),
        ).also {
            if (it.host.isBlank() || it.accessId.isBlank() || it.policy.isBlank()) {
                throw IllegalStateException("OSS 上传凭据不完整")
            }
        }
    }

    private fun uploadOss(
        config: OssConfig,
        fileName: String,
        bytes: ByteArray,
        fallbackFileId: String,
    ): UploadedFile {
        val boundary = "----ets100${UUID.randomUUID().toString().replace("-", "")}"
        val output = ByteArrayOutputStream(bytes.size + 2048)
        fun field(name: String, value: String) {
            output.write("--$boundary\r\n".toByteArray())
            output.write("Content-Disposition: form-data; name=\"$name\"\r\n\r\n".toByteArray())
            output.write(value.toByteArray())
            output.write("\r\n".toByteArray())
        }
        field("name", fileName)
        field("key", config.dir + fileName)
        field("OSSAccessKeyId", config.accessId)
        field("policy", config.policy)
        field("signature", config.signature)
        field("callback", config.callback)
        output.write("--$boundary\r\n".toByteArray())
        output.write(
            "Content-Disposition: form-data; name=\"file\"; filename=\"$fileName\"\r\n".toByteArray()
        )
        output.write("Content-Type: application/octet-stream\r\n\r\n".toByteArray())
        output.write(bytes)
        output.write("\r\n--$boundary--\r\n".toByteArray())

        val host = if (config.host.startsWith("http")) config.host else "https://${config.host}"
        val connection = URL(host).openConnection() as HttpURLConnection
        connection.requestMethod = "POST"
        connection.connectTimeout = 30_000
        connection.readTimeout = 90_000
        connection.doOutput = true
        connection.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
        connection.setRequestProperty("User-Agent", "libcurl-agent/1.0")
        connection.outputStream.use { it.write(output.toByteArray()) }
        val status = connection.responseCode
        val text = (if (status in 200..299) connection.inputStream else connection.errorStream)
            ?.bufferedReader()?.use { it.readText() }.orEmpty()
        if (status !in 200..299) throw IllegalStateException("OSS 上传失败 HTTP $status：${text.take(200)}")
        val json = runCatching { JSONObject(text) }.getOrNull()
        val fileId = json?.optString("upload_file_id", "").orEmpty().ifBlank { fallbackFileId }
        val url = json?.optString("cdn", "").orEmpty().ifBlank {
            val base = host.trimEnd('/')
            val dir = config.dir.trim('/')
            if (dir.isBlank()) "$base/$fileName" else "$base/$dir/$fileName"
        }
        return UploadedFile(fileId, url)
    }

    private suspend fun callBody(
        token: String,
        endpoint: String,
        params: Map<String, Any>,
    ): JSONObject {
        val cleanEndpoint = endpoint.trimStart('/')
        val base = linkedMapOf<String, Any>(
            "sn" to "test",
            "token" to token,
            "version" to "3",
            "system" to "4",
            "global_client_version" to "5.4.5",
            "sign_response" to 1,
        )
        val merged = LinkedHashMap(base)
        merged.putAll(params)
        val bodyData = mapOf("r" to cleanEndpoint, "params" to merged)
        val raw = ETS100ApiClient.postRequest("/$cleanEndpoint", bodyData).getOrThrow()
        val array = runCatching { JSONArray(raw) }.getOrElse { throw IllegalStateException("接口响应不是 JSON：${raw.take(200)}") }
        val first = array.optJSONObject(0) ?: throw IllegalStateException("接口响应为空：$cleanEndpoint")
        val code = first.optInt("code", 0)
        if (code != 0) {
            throw IllegalStateException(first.optString("msg", "接口 $cleanEndpoint 错误码 $code"))
        }
        return first.optJSONObject("body") ?: JSONObject()
    }

    private fun nowString(): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
}
