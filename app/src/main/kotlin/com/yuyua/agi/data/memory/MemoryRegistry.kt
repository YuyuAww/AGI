package com.yuyua.agi.data.memory

/**
 * 可持久化偏好键的注册表。
 *
 * 新增键必须先在这里声明取值集合、别名、有效期与允许的作用域；注册表之外的键一律拒绝写入与召回。
 */
internal data class MemoryKeySpec(
    val key: String,
    val values: List<String>,
    /** 用户说法到规范值的映射，键统一小写匹配。 */
    val aliases: Map<String, String>,
    val ttlDays: Int,
    val projectScoped: Boolean,
    val description: String,
)

internal object MemoryRegistry {
    const val KEY_WEEKLY_FORMAT = "report.weekly.format"
    const val KEY_ANSWER_LANGUAGE = "answer.language"
    const val KEY_ANSWER_DETAIL = "answer.detail"

    private const val DEFAULT_TTL_DAYS = 180

    val specs: Map<String, MemoryKeySpec> = listOf(
        MemoryKeySpec(
            key = KEY_WEEKLY_FORMAT,
            values = listOf("md", "pdf", "docx", "txt"),
            aliases = mapOf(
                "markdown" to "md",
                "md" to "md",
                "pdf" to "pdf",
                "word" to "docx",
                "docx" to "docx",
                "纯文本" to "txt",
                "txt" to "txt",
            ),
            ttlDays = DEFAULT_TTL_DAYS,
            projectScoped = true,
            description = "周报默认格式",
        ),
        MemoryKeySpec(
            key = KEY_ANSWER_LANGUAGE,
            values = listOf("zh", "en"),
            aliases = mapOf(
                "中文" to "zh",
                "汉语" to "zh",
                "zh" to "zh",
                "英文" to "en",
                "英语" to "en",
                "english" to "en",
                "en" to "en",
            ),
            ttlDays = DEFAULT_TTL_DAYS,
            projectScoped = true,
            description = "回答语言",
        ),
        MemoryKeySpec(
            key = KEY_ANSWER_DETAIL,
            values = listOf("brief", "normal", "detailed"),
            aliases = mapOf(
                "简短" to "brief",
                "简略" to "brief",
                "精简" to "brief",
                "brief" to "brief",
                "详细" to "detailed",
                "详尽" to "detailed",
                "detailed" to "detailed",
                "适中" to "normal",
                "正常" to "normal",
                "normal" to "normal",
            ),
            ttlDays = DEFAULT_TTL_DAYS,
            projectScoped = true,
            description = "回答详略",
        ),
    ).associateBy { it.key }

    fun spec(key: String): MemoryKeySpec? = specs[key]

    /** 把用户说法规范化为允许值；不认识返回 null。 */
    fun normalize(key: String, raw: String): String? {
        val spec = specs[key] ?: return null
        val token = raw.trim().trim('。', '.', ',', '，', '!', '！', '?', '？', ' ', '"', '“', '”', '「', '」', '`')
        if (token.isEmpty()) return null
        val lower = token.lowercase()
        if (lower in spec.values) return lower
        return spec.aliases.entries
            .firstOrNull { (alias, _) -> alias.equals(token, ignoreCase = true) }
            ?.value
    }

    fun ttlMillis(key: String): Long = (specs[key]?.ttlDays ?: DEFAULT_TTL_DAYS) * 24L * 60 * 60 * 1000

    /** 键的中文显示名，界面与回执用。 */
    fun label(key: String): String = specs[key]?.description ?: key

    /** 规范值的中文显示名。 */
    fun valueLabel(key: String, value: String): String = when (key) {
        KEY_WEEKLY_FORMAT -> when (value) {
            "md" -> "Markdown"
            "pdf" -> "PDF"
            "docx" -> "Word"
            "txt" -> "纯文本"
            else -> value
        }
        KEY_ANSWER_LANGUAGE -> when (value) {
            "zh" -> "中文"
            "en" -> "英文"
            else -> value
        }
        KEY_ANSWER_DETAIL -> when (value) {
            "brief" -> "简短"
            "normal" -> "适中"
            "detailed" -> "详细"
            else -> value
        }
        else -> value
    }
}
