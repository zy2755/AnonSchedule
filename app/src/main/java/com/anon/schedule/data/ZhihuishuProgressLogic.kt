package com.anon.schedule.data

/**
 * 智慧树（知到）网课进度的纯逻辑：筛选与汇总。
 *
 * 和学习通不同，智慧树官方页面直接给出「我的进度」百分比，
 * 不需要逐门课拉章节接口，所以这里没有任务点计数，只有百分比。
 *
 * 学期口径也不同：智慧树结课是正常流程，而且网课不一定有线下课，
 * 课表里不一定有对应课程。所以「本学期」直接按官方的进行中/已结束状态分，
 * 课表匹配（归一化复用学习通那套）只用来排序加权，不做强制保留。
 */
object ZhihuishuProgressLogic {

    fun normalizeCourseName(name: String): String =
        ChaoxingProgressLogic.normalizeCourseName(name)

    /** 课程名归一化后和当前课表里的课对上（仅用于排序加权） */
    fun matchedCurrent(course: ZhsProgressCourse, currentCourseNames: Set<String>): Boolean {
        val name = normalizeCourseName(course.name)
        if (name.isEmpty()) return false
        return currentCourseNames.any { normalizeCourseName(it) == name }
    }

    fun filtered(
        list: List<ZhsProgressCourse>,
        filter: CxProgressFilter,
        currentCourseNames: Set<String>
    ): List<ZhsProgressCourse> = when (filter) {
        // 本学期 = 官方标记还在进行中的课（结课/已完成的归到「全部」）
        CxProgressFilter.Semester -> list.filter { !it.hidden && !it.ended }
        CxProgressFilter.All -> list.filter { !it.hidden }
        CxProgressFilter.Hidden -> list.filter { it.hidden }
    }

    /** 排序：课表里有的优先，其次进度低的优先（还没刷完的排前面） */
    fun sorted(
        list: List<ZhsProgressCourse>,
        currentCourseNames: Set<String>
    ): List<ZhsProgressCourse> = list.sortedWith(
        compareBy(
            { !matchedCurrent(it, currentCourseNames) },
            { percentOf(it) ?: 101 },
            { it.name }
        )
    )

    data class Summary(val courses: Int, val avgPercent: Int?)

    /** 汇总：只统计已读到进度的课程，百分比取平均 */
    fun summary(list: List<ZhsProgressCourse>): Summary {
        val known = list.filter { it.synced && it.percent >= 0.0 }
        val avg = if (known.isEmpty()) null
        else (known.sumOf { it.percent.coerceIn(0.0, 100.0) } / known.size).toInt()
        return Summary(courses = list.count { it.synced }, avgPercent = avg)
    }

    /** 单门课进度百分比；没读到返回 null（页面显示「—」） */
    fun percentOf(course: ZhsProgressCourse): Int? {
        if (!course.synced || course.percent < 0.0) return null
        return course.percent.coerceIn(0.0, 100.0).toInt()
    }
}