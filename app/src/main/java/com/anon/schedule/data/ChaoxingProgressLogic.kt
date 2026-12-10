package com.anon.schedule.data

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** 网课进度页的筛选口径 */
enum class CxProgressFilter {
    Semester, // 本学期（自动过滤老学期）
    All,      // 全部（只排除手动隐藏的）
    Hidden    // 手动隐藏的课程
}

/**
 * 学习通网课进度的纯逻辑：老学期判定、筛选与汇总。
 *
 * 「本学期」口径：学习通里老师不点结课，课程会一直留在列表里，还有选修、重修等
 * 课表里根本没有的课。所以有课表时以课表为准——课程名归一化后和当前课表对不上就
 * 自动隐藏（不算手动隐藏，切到「全部」仍能看到）。课表为空（还没导入）时退回日期
 * 启发式，避免整页空白。
 *
 * 日期启发式：不能拿「课表开学日期」直接比——没设置过开学日期时 App 会补一个临时值
 * （本周一），拿它减 45 天会把本学期的课全部误伤。这里改用「最新开课日期」当锚点：
 * 比最新一课早 120 天以上的课视为老学期；章节处于复习状态（review）的也归为已结束。
 */
object ChaoxingProgressLogic {

    /** 与最新开课日期的间隔超过这么多天，就算老学期 */
    const val OLD_GAP_DAYS = 120L

    /** 全部课程里最晚的开课日期（epochDay）；没有有效日期返回 0 */
    fun anchorDay(list: List<CxProgressCourse>): Long =
        list.maxOfOrNull { it.beginDate } ?: 0L

    /** 开课日期比锚点早 120 天以上 → 老学期；日期未知不判老 */
    fun isOldSemester(course: CxProgressCourse, anchor: Long): Boolean {
        if (course.beginDate <= 0L || anchor <= 0L) return false
        return anchor - course.beginDate > OLD_GAP_DAYS
    }

    /**
     * 课程名归一化：截掉第一个括号（半角/全角）起的后缀，再去空白、转小写。
     *
     * 课表里的名字常带授课方式/专业后缀，如「通信原理(电子信息工程、通信工程专业)」
     * 「语音信号处理A(理论,…)」；学习通那边则带学年后缀「通信原理（2025-2026-1）」。
     * 两边都截到括号前，就能拿「通信原理」这个主干对上。
     */
    fun normalizeCourseName(name: String): String {
        val cut = name.indexOfFirst { it == '(' || it == '（' }
        val base = if (cut >= 0) name.substring(0, cut) else name
        return base.trim().replace(Regex("\\s+"), "").lowercase()
    }

    /** 课程名归一化后和当前课表里的课对上 → 强制保留在本学期 */
    fun matchedCurrent(course: CxProgressCourse, currentCourseNames: Set<String>): Boolean {
        val name = normalizeCourseName(course.name)
        if (name.isEmpty()) return false
        return currentCourseNames.any { normalizeCourseName(it) == name }
    }

    /** 从课程名里找最新的学年区间，如 "2025-2026"；用于还没同步详情时先判断本学期 */
    fun yearTag(names: List<String>): String? {
        val re = Regex("(20\\d{2})\\s*[-－—]\\s*(20\\d{2})")
        return names.mapNotNull { n ->
            re.find(n)?.let { m ->
                (m.groupValues[1].toIntOrNull() ?: 0) to "${m.groupValues[1]}-${m.groupValues[2]}"
            }
        }.maxByOrNull { it.first }?.second
    }

    fun isSemester(
        course: CxProgressCourse,
        anchor: Long,
        currentCourseNames: Set<String>,
        yearTag: String? = null
    ): Boolean {
        // 有课表时以课表为准：课表里没有同名课就自动隐藏（选修、重修、别的学期都算）
        if (currentCourseNames.isNotEmpty()) return matchedCurrent(course, currentCourseNames)
        // 还没导入课表：退回日期/学年启发式
        if (course.review) return false
        if (course.beginDate > 0L) return !isOldSemester(course, anchor)
        // 还没同步详情：先看课程名里的学年，比当前学年旧的就归到「全部」
        if (yearTag != null && Regex("20\\d{2}").containsMatchIn(course.name)) {
            return course.name.contains(yearTag)
        }
        return true
    }

    /** 按筛选口径过滤；hidden 的手动隐藏始终单独一档 */
    fun filtered(
        list: List<CxProgressCourse>,
        filter: CxProgressFilter,
        currentCourseNames: Set<String>
    ): List<CxProgressCourse> {
        val anchor = anchorDay(list)
        val tag = yearTag(list.map { it.name })
        return when (filter) {
            CxProgressFilter.Semester ->
                list.filter { !it.hidden && isSemester(it, anchor, currentCourseNames, tag) }
            CxProgressFilter.All -> list.filter { !it.hidden }
            CxProgressFilter.Hidden -> list.filter { it.hidden }
        }
    }

    data class Summary(val courses: Int, val totalJobs: Int, val doneJobs: Int) {
        val percent: Int get() = if (totalJobs <= 0) 0 else (doneJobs * 100 / totalJobs)
    }

    /**
     * 自动同步的候选：课表非空时只同步课表里已有的课（归一化同名），和「本学期」口径一致；
     * 课表为空时按「当前学年 → 无学年信息」的顺序兜底。已同步、手动隐藏的不再重复抓，
     * 一次最多 limit 门，避免打太多请求触发学习通风控。
     */
    fun autoTargets(
        list: List<CxProgressCourse>,
        currentCourseNames: Set<String>,
        limit: Int = 4
    ): List<CxProgressCourse> {
        val hasTable = currentCourseNames.isNotEmpty()
        val tag = yearTag(list.map { it.name })
        fun score(c: CxProgressCourse): Int {
            if (c.synced || c.hidden) return -1
            if (matchedCurrent(c, currentCourseNames)) return 4
            if (hasTable) return 0
            if (tag != null && c.name.contains(tag)) return 3
            if (!Regex("20\\d{2}").containsMatchIn(c.name)) return 1
            return 0
        }
        return list.map { it to score(it) }
            .filter { it.second > 0 }
            .sortedByDescending { it.second }
            .map { it.first }
            .take(limit)
    }

    /** 汇总：只统计已经同步过详情的课程 */
    fun summary(list: List<CxProgressCourse>): Summary {
        val synced = list.filter { it.synced }
        val known = synced.filter { !it.unknown }
        return Summary(
            courses = synced.size,
            totalJobs = known.sumOf { it.totalJobs.coerceAtLeast(0) },
            doneJobs = known.sumOf { it.doneJobs.coerceAtLeast(0) }
        )
    }

    /** 单门课进度百分比；没有任务点或完成数未知返回 null（页面显示「—」） */
    fun percentOf(course: CxProgressCourse): Int? {
        if (course.unknown || course.totalJobs <= 0) return null
        return (course.doneJobs.coerceAtLeast(0) * 100 / course.totalJobs).coerceIn(0, 100)
    }

    /** 开课日期文本：2025-09-01；未知返回空串 */
    fun beginText(day: Long): String =
        if (day <= 0L) "" else LocalDate.ofEpochDay(day).toString()

    /** 上次同步时间：今天 14:32 / 昨天 14:32 / 12-07 14:32 */
    fun syncText(millis: Long, today: LocalDate = LocalDate.now()): String {
        if (millis <= 0L) return ""
        val t = Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault())
        val time = "%02d:%02d".format(t.hour, t.minute)
        val day = t.toLocalDate()
        return when (day) {
            today -> "今天 $time"
            today.minusDays(1) -> "昨天 $time"
            else -> "%02d-%02d %s".format(day.monthValue, day.dayOfMonth, time)
        }
    }
}
