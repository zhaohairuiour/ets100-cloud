package com.shuaiqiu.fuckets100

sealed interface PaperSource {
    data class Local(
        val mode: ActivationMode,
        val resourceDirectoryNames: List<String>,
        val resourceModifiedTimes: Map<String, Long> = emptyMap()
    ) : PaperSource

    data class Cloud(
        val status: String,
        val homeworkIdentity: String,
        val baseUrl: String,
        val contents: List<CloudContent>,
        /** 官方作业 ID；旧缓存可能为空，提交前会要求重新打开云端作业。 */
        val homeworkId: String = "",
        val resourceId: String = "",
        val setId: String = ""
    ) : PaperSource
}

data class CloudContent(
    val groupName: String,
    val url: String,
    /** 官方资源实体 ID（/m/homework/struct 的 contents[].real_id）。 */
    val realId: String = ""
)
