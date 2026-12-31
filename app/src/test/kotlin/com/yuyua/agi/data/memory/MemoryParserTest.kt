package com.yuyua.agi.data.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryParserTest {
    private val projects = listOf(MemoryParser.ProjectRef(id = "beichen", name = "北辰"))

    @Test
    fun `记住个人默认周报格式`() {
        val parsed = MemoryParser.parse("记住，我的周报默认用 Markdown", projects)
        assertEquals(1, parsed.writes.size)
        val candidate = parsed.writes.single()
        assertEquals(MemoryRegistry.KEY_WEEKLY_FORMAT, candidate.key)
        assertEquals(MemoryScope.PERSONAL, candidate.scope)
        assertEquals("md", candidate.value)
    }

    @Test
    fun `项目名落到项目作用域`() {
        val parsed = MemoryParser.parse("北辰项目的周报以后用 PDF", projects, activeProjectId = "other")
        val candidate = parsed.writes.single()
        assertEquals(MemoryScope.project("beichen"), candidate.scope)
        assertEquals("pdf", candidate.value)
    }

    @Test
    fun `这次只做本轮覆盖不写库`() {
        val parsed = MemoryParser.parse("这次先给我纯文本", projects)
        assertTrue(parsed.writes.isEmpty())
        assertEquals(setOf(MemoryRegistry.KEY_WEEKLY_FORMAT), parsed.overrideKeys)
    }

    @Test
    fun `改口得到新值`() {
        val parsed = MemoryParser.parse("北辰以后改用 Word", projects)
        val candidate = parsed.writes.single()
        assertEquals(MemoryScope.project("beichen"), candidate.scope)
        assertEquals("docx", candidate.value)
    }

    @Test
    fun `忘掉项目例外`() {
        val parsed = MemoryParser.parse("忘掉北辰的周报格式", projects)
        assertTrue(parsed.writes.isEmpty())
        val forget = parsed.forgets.single()
        assertEquals(MemoryScope.project("beichen"), forget.scope)
        assertEquals(MemoryRegistry.KEY_WEEKLY_FORMAT, forget.key)
    }

    @Test
    fun `第三人称与否定不写`() {
        assertTrue(MemoryParser.parse("他喜欢英文，不是我", projects).writes.isEmpty())
        assertTrue(MemoryParser.parse("记住，别写他的周报格式", projects).writes.isEmpty())
    }

    @Test
    fun `没有明确长期意图不写`() {
        val parsed = MemoryParser.parse("这份周报用 PDF 导出", projects)
        assertTrue(parsed.writes.isEmpty())
        assertTrue(parsed.forgets.isEmpty())
    }

    @Test
    fun `回答语言与详略`() {
        assertEquals("en", MemoryParser.parse("以后回答都用英文", projects).writes.single().value)
        assertEquals("brief", MemoryParser.parse("记住，回答简短一点", projects).writes.single().value)
    }

    @Test
    fun `注册表只认允许值`() {
        assertEquals("md", MemoryRegistry.normalize(MemoryRegistry.KEY_WEEKLY_FORMAT, "Markdown"))
        assertEquals("docx", MemoryRegistry.normalize(MemoryRegistry.KEY_WEEKLY_FORMAT, "word"))
        assertNull(MemoryRegistry.normalize(MemoryRegistry.KEY_WEEKLY_FORMAT, "rtf"))
        assertNull(MemoryRegistry.spec("unknown.key"))
    }

    @Test
    fun `没点明范围的忘记返回空作用域`() {
        val parsed = MemoryParser.parse("忘掉周报格式", projects)
        val forget = parsed.forgets.single()
        assertEquals(null, forget.scope)
        assertEquals(MemoryRegistry.KEY_WEEKLY_FORMAT, forget.key)
    }

    @Test
    fun `其他项目不算第三人称`() {
        val parsed = MemoryParser.parse("记住，其他项目的周报默认用 PDF", projects)
        assertEquals(1, parsed.writes.size)
        assertEquals("pdf", parsed.writes.single().value)
    }

    @Test
    fun `这个项目但没有当前项目时不写入`() {
        val parsed = MemoryParser.parse("记住，这个项目的周报默认用 PDF", projects, activeProjectId = null)
        assertTrue(parsed.writes.isEmpty())
        assertTrue(parsed.unresolvedScope)
    }
}
