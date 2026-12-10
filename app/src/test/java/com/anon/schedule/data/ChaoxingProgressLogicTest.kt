package com.anon.schedule.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** 网课进度的老学期判定与汇总规则 */
class ChaoxingProgressLogicTest {

    private fun course(
        id: String = "1",
        name: String = "高等数学",
        begin: Long = 0L,
        total: Int = 10,
        done: Int = 3,
        review: Boolean = false,
        hidden: Boolean = false,
        unknown: Boolean = false,
        synced: Boolean = true
    ) = CxProgressCourse(
        courseId = id,
        classId = "c$id",
        name = name,
        totalJobs = total,
        doneJobs = done,
        beginDate = begin,
        review = review,
        hidden = hidden,
        unknown = unknown,
        synced = synced
    )

    @Test
    fun `比最新开课日期早 120 天以上算老学期`() {
        val anchor = LocalDate.of(2025, 9, 1).toEpochDay()
        val old = course(begin = LocalDate.of(2025, 3, 1).toEpochDay())
        val current = course(begin = LocalDate.of(2025, 8, 20).toEpochDay())
        assertTrue(ChaoxingProgressLogic.isOldSemester(old, anchor))
        assertFalse(ChaoxingProgressLogic.isOldSemester(current, anchor))
    }

    @Test
    fun `开课日期未知时不判老学期`() {
        assertFalse(ChaoxingProgressLogic.isOldSemester(course(begin = 0L), 1L))
    }

    @Test
    fun `课程名和当前课表重名时强制保留`() {
        val anchor = LocalDate.of(2025, 9, 1).toEpochDay()
        val old = course(begin = LocalDate.of(2025, 2, 1).toEpochDay(), name = "大学物理")
        assertFalse(ChaoxingProgressLogic.isSemester(old, anchor, emptySet()))
        assertTrue(ChaoxingProgressLogic.isSemester(old, anchor, setOf("大学物理")))
    }

    @Test
    fun `归一化去掉括号后缀`() {
        assertEquals("通信原理", ChaoxingProgressLogic.normalizeCourseName("通信原理(电子信息工程、通信工程专业)"))
        assertEquals("通信原理", ChaoxingProgressLogic.normalizeCourseName("通信原理（2025-2026-1）"))
        assertEquals("语音信号处理a", ChaoxingProgressLogic.normalizeCourseName("语音信号处理A(理论,电子信息工程、通信工程专业"))
        assertEquals("智能语音识别系统开发与部署实践", ChaoxingProgressLogic.normalizeCourseName("智能语音识别系统开发与部署实践(项目授课实训)"))
        assertEquals("形势与政策", ChaoxingProgressLogic.normalizeCourseName(" 形势与政策 "))
    }

    @Test
    fun `课表带专业后缀也能和学习通学年后缀对上`() {
        val anchor = LocalDate.of(2025, 9, 1).toEpochDay()
        // 学习通这门课开课很早（会被判老学期），但课表里有同名课 → 强制保留
        val cx = course(begin = LocalDate.of(2025, 2, 1).toEpochDay(), name = "通信原理（2025-2026-1）")
        val timetable = setOf("通信原理(电子信息工程、通信工程专业)")
        assertTrue(ChaoxingProgressLogic.matchedCurrent(cx, timetable))
        assertTrue(ChaoxingProgressLogic.isSemester(cx, anchor, timetable))
        assertFalse(ChaoxingProgressLogic.matchedCurrent(cx, setOf("大学物理")))
    }

    @Test
    fun `自动同步优先课表里已有的课`() {
        val list = listOf(
            course(id = "1", name = "形势与政策（2025-2026-1）", synced = false),
            course(id = "2", name = "通信原理（2025-2026-1）", synced = false),
            course(id = "3", name = "大学物理（2025-2026-1）", synced = false)
        )
        // 课表里只有「通信原理」，它应排在最前
        val targets = ChaoxingProgressLogic.autoTargets(list, setOf("通信原理(电子信息工程、通信工程专业)"))
        assertEquals("2", targets.first().courseId)
    }

    @Test
    fun `复习中的课程不算本学期`() {
        val anchor = LocalDate.of(2025, 9, 1).toEpochDay()
        val c = course(begin = anchor, review = true)
        assertFalse(ChaoxingProgressLogic.isSemester(c, anchor, emptySet()))
    }

    @Test
    fun `筛选把手动隐藏单独分一档`() {
        val anchor = LocalDate.of(2025, 9, 1).toEpochDay()
        val list = listOf(
            course(id = "1", begin = anchor),
            course(id = "2", begin = LocalDate.of(2025, 1, 1).toEpochDay()),
            course(id = "3", begin = anchor, hidden = true)
        )
        assertEquals(
            listOf("1"),
            ChaoxingProgressLogic.filtered(list, CxProgressFilter.Semester, emptySet()).map { it.courseId }
        )
        assertEquals(
            listOf("1", "2"),
            ChaoxingProgressLogic.filtered(list, CxProgressFilter.All, emptySet()).map { it.courseId }
        )
        assertEquals(
            listOf("3"),
            ChaoxingProgressLogic.filtered(list, CxProgressFilter.Hidden, emptySet()).map { it.courseId }
        )
    }

    @Test
    fun `有课表时课表外课程自动隐藏且不算手动隐藏`() {
        val anchor = LocalDate.of(2025, 9, 1).toEpochDay()
        val list = listOf(
            course(id = "1", name = "通信原理（2025-2026-1）", begin = anchor),
            course(id = "2", name = "大学生心理健康教育（2025-2026-1）", begin = anchor),
            course(id = "3", name = "大学物理（2025-2026-1）", begin = anchor)
        )
        val timetable = setOf("通信原理(电子信息工程、通信工程专业)")
        // 另外两门也在这个学期，但课表里没有 → 本学期只留通信原理
        assertEquals(
            listOf("1"),
            ChaoxingProgressLogic.filtered(list, CxProgressFilter.Semester, timetable).map { it.courseId }
        )
        // 自动隐藏不写 hidden 标记，「全部」里能看到，「已隐藏」仍只有手动隐藏的
        assertEquals(
            listOf("1", "2", "3"),
            ChaoxingProgressLogic.filtered(list, CxProgressFilter.All, timetable).map { it.courseId }
        )
        assertTrue(ChaoxingProgressLogic.filtered(list, CxProgressFilter.Hidden, timetable).isEmpty())
    }

    @Test
    fun `课表为空时退回日期判断`() {
        val anchor = LocalDate.of(2025, 9, 1).toEpochDay()
        val list = listOf(
            course(id = "1", begin = anchor),
            course(id = "2", begin = LocalDate.of(2025, 1, 1).toEpochDay())
        )
        assertEquals(
            listOf("1"),
            ChaoxingProgressLogic.filtered(list, CxProgressFilter.Semester, emptySet()).map { it.courseId }
        )
    }

    @Test
    fun `有课表时只自动同步课表里的课`() {
        val list = listOf(
            course(id = "1", name = "形势与政策（2025-2026-1）", synced = false),
            course(id = "2", name = "通信原理（2025-2026-1）", synced = false)
        )
        val targets = ChaoxingProgressLogic.autoTargets(list, setOf("通信原理"))
        assertEquals(listOf("2"), targets.map { it.courseId })
    }

    @Test
    fun `汇总跳过完成数未知的课程`() {
        val list = listOf(
            course(id = "1", total = 10, done = 4),
            course(id = "2", total = 8, done = 0, unknown = true)
        )
        val s = ChaoxingProgressLogic.summary(list)
        assertEquals(2, s.courses)
        assertEquals(10, s.totalJobs)
        assertEquals(4, s.doneJobs)
        assertEquals(40, s.percent)
    }

    @Test
    fun `完成数未知或没有任务点时单课进度为空`() {
        assertNull(ChaoxingProgressLogic.percentOf(course(total = 0, done = 0)))
        assertNull(ChaoxingProgressLogic.percentOf(course(total = 10, done = 0, unknown = true)))
        assertEquals(30, ChaoxingProgressLogic.percentOf(course(total = 10, done = 3)))
    }

    @Test
    fun `同步时间文案区分今天和昨天`() {
        val today = LocalDate.of(2026, 12, 9)
        val millis = today.atTime(14, 32).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        assertEquals("今天 14:32", ChaoxingProgressLogic.syncText(millis, today))
        assertEquals("昨天 14:32", ChaoxingProgressLogic.syncText(millis, today.plusDays(1)))
        assertEquals("12-09 14:32", ChaoxingProgressLogic.syncText(millis, today.plusDays(5)))
    }
}
