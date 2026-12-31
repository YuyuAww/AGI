package com.yuyua.agi.data.memory

/**
 * 从用户本人一句话里提取显式记忆指令。
 *
 * 只认用户直接表达里的明确说法（「记住」「以后」「默认」「改成」「忘掉」），不调用模型、不做推测；
 * 一句话同时出现否定、引用或第三方对象时宁可不写。
 */
internal object MemoryParser {
    data class ProjectRef(val id: String, val name: String)

    /** [scope] 为 null 表示用户没点明范围：忘记时应同时覆盖个人默认与当前项目。 */
    data class ForgetRequest(val scope: String?, val key: String?)

    data class Parsed(
        val writes: List<MemoryCandidate> = emptyList(),
        val forgets: List<ForgetRequest> = emptyList(),
        val overrideKeys: Set<String> = emptySet(),
        /** 说了「这个项目」但没有当前项目、或项目名重名时无法定位范围。 */
        val unresolvedScope: Boolean = false,
    )

    private val OVERRIDE_MARKERS = listOf("这次", "本次", "这一回", "这一次", "这一轮")
    private val FORGET_MARKERS = listOf("忘掉", "忘记", "删掉", "删除", "别记", "不要记", "不要再记", "别再记")
    private val WRITE_MARKERS = listOf(
        "记住", "记一下", "记下", "以后", "今后", "往后", "默认",
        "改成", "改用", "改为", "设成", "设为", "一直用", "都用",
    )
    /** 只匹配明确的第三人称/否定，不用「他」「她」这种会命中「其他」「他们」的单字。 */
    private val NEGATION_MARKERS = listOf(
        "他们", "她们", "他的", "她的", "他喜欢", "她喜欢", "别人", "同事", "朋友", "老板",
        "不是", "别写", "别存", "别保存",
    )

    /** 每个键的可扫描说法，按长度倒序匹配，避免短词抢占。 */
    private val SCAN_TOKENS: Map<String, List<String>> = mapOf(
        MemoryRegistry.KEY_WEEKLY_FORMAT to listOf("markdown", "纯文本", "pdf", "word", "docx", "txt", "md"),
        MemoryRegistry.KEY_ANSWER_LANGUAGE to listOf("中文", "汉语", "英文", "英语", "english"),
        MemoryRegistry.KEY_ANSWER_DETAIL to listOf("简短", "简略", "精简", "详细", "详尽", "适中", "正常"),
    ).mapValues { (_, tokens) -> tokens.sortedByDescending { it.length } }

    fun parse(
        text: String,
        projects: List<ProjectRef> = emptyList(),
        activeProjectId: String? = null,
    ): Parsed {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return Parsed()
        if (NEGATION_MARKERS.any { trimmed.contains(it) }) return Parsed()

        val keys = matchedKeys(trimmed)
        if (keys.isEmpty()) return Parsed()

        if (OVERRIDE_MARKERS.any { trimmed.contains(it) }) {
            // 「这次先给我纯文本」只影响本轮，不写库。
            return Parsed(overrideKeys = keys.toSet())
        }

        if (FORGET_MARKERS.any { trimmed.contains(it) }) {
            val scope = resolveScope(trimmed, projects, activeProjectId, implicitPersonal = false)
            val unresolved = scope == null && mentionsScopeWord(trimmed)
            return Parsed(
                forgets = keys.map { ForgetRequest(scope = scope, key = it) },
                unresolvedScope = unresolved,
            )
        }

        if (WRITE_MARKERS.none { trimmed.contains(it) }) return Parsed()

        val scope = resolveScope(trimmed, projects, activeProjectId, implicitPersonal = true)
            ?: return Parsed(unresolvedScope = true)
        val writes = keys.mapNotNull { key ->
            val value = valueFor(key, trimmed) ?: return@mapNotNull null
            MemoryCandidate(key = key, scope = scope, value = value, evidence = trimmed.take(120))
        }
        return Parsed(writes = writes)
    }

    private fun matchedKeys(text: String): List<String> {
        val keys = mutableListOf<String>()
        if (text.contains("周报") && (text.contains("格式") || valueFor(MemoryRegistry.KEY_WEEKLY_FORMAT, text) != null)) {
            keys += MemoryRegistry.KEY_WEEKLY_FORMAT
        }
        if (text.contains("语言") || text.contains("中文") || text.contains("英文") || text.contains("英语")) {
            keys += MemoryRegistry.KEY_ANSWER_LANGUAGE
        }
        if (listOf("详细", "简短", "简略", "详略", "精简").any { text.contains(it) }) {
            keys += MemoryRegistry.KEY_ANSWER_DETAIL
        }
        if (keys.isEmpty()) {
            // 没有键关键词时，只认唯一命中的值词（如「改用 Word」只可能指周报格式）。
            val byValue = SCAN_TOKENS.keys.filter { valueFor(it, text) != null }
            if (byValue.size == 1) keys += byValue.single()
        }
        return keys
    }

    private fun valueFor(key: String, text: String): String? {
        val tokens = SCAN_TOKENS[key] ?: return null
        val hit = tokens.firstOrNull { text.contains(it, ignoreCase = true) } ?: return null
        return MemoryRegistry.normalize(key, hit)
    }

    private fun mentionsScopeWord(text: String): Boolean =
        text.contains("这个项目") || text.contains("本项目") || text.contains("当前项目")

    /**
     * 作用域解析：先认项目名，再认「这个项目 / 本项目 / 当前项目」，最后认「个人 / 默认」。
     *
     * 项目名重名时不猜，返回 null 交给调用方追问；[implicitPersonal] 为 true 时（写入）
     * 没提范围按个人默认处理，为 false 时（忘记）返回 null 表示「所有相关范围」。
     */
    private fun resolveScope(
        text: String,
        projects: List<ProjectRef>,
        activeProjectId: String?,
        implicitPersonal: Boolean,
    ): String? {
        val named = projects.filter { it.name.isNotBlank() && text.contains(it.name) }
        if (named.size == 1) return MemoryScope.project(named.single().id)
        if (named.size > 1) return null
        if (mentionsScopeWord(text)) {
            return activeProjectId?.takeIf { it.isNotBlank() }?.let(MemoryScope::project) ?: return null
        }
        if (listOf("个人", "默认", "我的", "我默认").any { text.contains(it) }) return MemoryScope.PERSONAL
        return if (implicitPersonal) MemoryScope.PERSONAL else null
    }
}
