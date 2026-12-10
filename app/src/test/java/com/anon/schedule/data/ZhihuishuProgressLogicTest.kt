package com.anon.schedule.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 智慧树进度：学期口径按官方结课状态，课表匹配只做排序加权 */
class ZhihuishuProgressLogicTest {

    private fun course(
        id: String = "1",
        name: String = "形势与政策",
        percent: Double = 40.0,
        ended: Boolean = false,
        hidden: Boolean = false,
        synced: Boolean = true
    ) = ZhsProgressCourse(
        courseId = id,
        name = name,
        percent = percent,
        ended = ended,
        hidden = hidden,
        synced = synced
    )

    @Test
    fun `本学期只看结课状态 课表匹配不强制保留已结课`() {
        val names = setOf("形势与政策")
        val ongoing = course(id = "1", ended = false)
        val ended = course(id = "2", ended = true)
        val semester = ZhihuishuProgressLogic.filtered(
            listOf(ongoing, ended), CxProgressFilter.Semester, names
        )
        assertEquals(listOf("1"), semester.map { it.courseId })
        // 已结课但没隐藏的课在「全部」里能看到
        val all = ZhihuishuProgressLogic.filtered(
            listOf(ongoing, ended), CxProgressFilter.All, names
        )
        assertEquals(2, all.size)
    }

    @Test
    fun `课表匹配用归一化 截掉括号后缀`() {
        val names = setOf("语音信号处理A(理论,电子信息工程、通信工程专业)")
        assertTrue(
            ZhihuishuProgressLogic.matchedCurrent(
                course(name = "语音信号处理A（2025-2026-1）"), names
            )
        )
        assertFalse(
            ZhihuishuProgressLogic.matchedCurrent(course(name = "通信原理"), names)
        )
    }

    @Test
    fun `排序 课表里有的优先 其次进度低的优先`() {
        val names = setOf("形势与政策")
        val list = listOf(
            course(id = "a", name = "军事理论", percent = 10.0),
            course(id = "b", name = "形势与政策", percent = 90.0),
            course(id = "c", name = "创新创业", percent = 20.0)
        )
        val sorted = ZhihuishuProgressLogic.sorted(list, names)
        assertEquals(listOf("b", "a", "c"), sorted.map { it.courseId })
    }

    @Test
    fun `汇总取已同步课程的平均进度`() {
        val list = listOf(
            course(id = "1", percent = 40.0),
            course(id = "2", percent = 80.0),
            course(id = "3", percent = -1.0, synced = false)
        )
        val s = ZhihuishuProgressLogic.summary(list)
        assertEquals(2, s.courses)
        assertEquals(60, s.avgPercent)
        assertNull(ZhihuishuProgressLogic.summary(emptyList()).avgPercent)
    }

    @Test
    fun `没读到进度显示未知 百分比截断到0到100`() {
        assertNull(ZhihuishuProgressLogic.percentOf(course(percent = -1.0, synced = false)))
        assertEquals(100, ZhihuishuProgressLogic.percentOf(course(percent = 120.0)))
        assertEquals(0, ZhihuishuProgressLogic.percentOf(course(percent = 0.0)))
    }

    @Test
    fun `手动隐藏的课单独一档`() {
        val list = listOf(course(id = "1"), course(id = "2", hidden = true))
        val hidden = ZhihuishuProgressLogic.filtered(list, CxProgressFilter.Hidden, emptySet())
        assertEquals(listOf("2"), hidden.map { it.courseId })
        val semester = ZhihuishuProgressLogic.filtered(list, CxProgressFilter.Semester, emptySet())
        assertEquals(listOf("1"), semester.map { it.courseId })
    }
}