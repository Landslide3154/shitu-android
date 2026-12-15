package com.landslide.shitu.data

import com.landslide.shitu.core.RuleTemplate
import com.landslide.shitu.data.db.Mode
import com.landslide.shitu.data.db.RuleEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 备份文件往返：规则 + 设置 + 自定义规则模板都在一个文本里。 */
class BackupIoTest {

    private fun template(name: String = "通勤 = 模板") = RuleTemplate(
        id = "tpl-1",
        name = name,
        srcPath = "/sdcard/DCIM/起点 读书",
        dstPath = "/sdcard/Pictures/拾图",
        mode = Mode.COPY,
        intervalMinutes = 15,
        suffix = "_{app}",
        contentRename = false,
        dstSubdirApp = true,
        minAgeDays = 7,
        minSizeKb = 50,
    )

    @Test
    fun `导出再导入后模板和其余设置都在`() {
        val tpl = template()
        val src = Settings(
            maxPerRun = 7,
            fastIntervalSec = 20,
            ruleTemplates = listOf(tpl),
        )
        val back = BackupIo.decode(BackupIo.encode(emptyList(), src))
        val s = back.settings
        assertNotNull(s)
        assertTrue("新备份要标记带模板段", back.templatesIncluded)
        assertEquals(listOf(tpl), s!!.ruleTemplates)
        assertEquals(7, s.maxPerRun)
        assertEquals(20, s.fastIntervalSec)
    }

    @Test
    fun `老备份没有模板段时标记为未携带`() {
        // 0.40.2 及更早导出的设置段里没有 ruleTemplates 这一行
        val old = "# shitu rules v1\n\n# shitu settings v1\nmaxPerRun=7\n"
        val back = BackupIo.decode(old)
        assertFalse("老备份不该被当成「模板为空」", back.templatesIncluded)
        assertEquals(7, back.settings?.maxPerRun)
        assertTrue(back.settings!!.ruleTemplates.isEmpty())
    }

    @Test
    fun `规则字段和模板一起往返`() {
        val rule = RuleEntity(
            name = "起点", srcPath = "/sdcard/A", dstPath = "/sdcard/B",
            mode = Mode.COPY, createdAt = 1, updatedAt = 2,
        )
        val src = Settings(ruleTemplates = listOf(template()))
        val back = BackupIo.decode(BackupIo.encode(listOf(rule), src))
        assertEquals(1, back.rules.size)
        assertEquals("起点", back.rules.single().name)
        assertEquals(Mode.COPY, back.rules.single().mode)
        assertEquals(listOf(template()), back.settings?.ruleTemplates)
    }
}
