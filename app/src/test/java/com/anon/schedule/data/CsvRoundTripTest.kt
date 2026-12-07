package com.anon.schedule.data

import com.anon.schedule.ui.importer.parseCsv
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

/**
 * 导出 → 导入 的回归测试：App 自己导出的 CSV 必须能导回来。
 */
class CsvRoundTripTest {

    private val table = 9L

    /** 2026-09-07 是周一，第 1 周 */
    private val start = LocalDate.of(2026, 9, 7)

    private val st = AppState(
        tables = listOf(TableBean(id = table)),
        currentTableId = table,
        settings = Settings(startDate = start.toEpochDay(), maxWeek = 20, showOtherWeek = true)
    )

    @Test
    fun `某一周导出格式能导入`() {
        val csv = """
            日期,星期,开始时间,结束时间,课程,教师,地点
            12.7,周一,08:40,10:00,机床刀具预测性维护与智能问答系统开发实践(项目实践答疑),王尚,滨州基地第二实训室(B座301)
            12.7,周一,10:05,12:10,机床刀具预测性维护与智能问答系统开发实践(项目授课实训),王尚,滨州基地第二实训室(B座301)
        """.trimIndent()

        val parsed = parseCsv(csv, st)

        assertEquals(2, parsed.size)
        val first = parsed.first()
        assertEquals("机床刀具预测性维护与智能问答系统开发实践(项目实践答疑)", first.name)
        assertEquals(1, first.day)
        assertEquals(1, first.startNode)
        assertEquals(2, first.step)
        assertEquals(14, first.startWeek)
        assertEquals(14, first.endWeek)
        assertEquals("王尚", first.teacher)
        assertEquals("滨州基地第二实训室(B座301)", first.room)

        val second = parsed[1]
        assertEquals(3, second.startNode)
        assertEquals(3, second.step)
    }

    @Test
    fun `全学期导出格式能导入`() {
        val csv = """
            课程,教师,地点,星期,开始节次,结束节次,开始时间,结束时间,起始周,结束周,周次
            机床刀具预测性维护与智能问答系统开发实践,王尚,4号实验楼,周一,3,4,10:05,10:45,1,16,每周
        """.trimIndent()

        val parsed = parseCsv(csv, st)

        assertEquals(1, parsed.size)
        val p = parsed.single()
        assertEquals("机床刀具预测性维护与智能问答系统开发实践", p.name)
        assertEquals(1, p.day)
        assertEquals(3, p.startNode)
        assertEquals(2, p.step)
        assertEquals(1, p.startWeek)
        assertEquals(16, p.endWeek)
        assertEquals(0, p.type)
        assertEquals("王尚", p.teacher)
        assertEquals("4号实验楼", p.room)
    }
}
