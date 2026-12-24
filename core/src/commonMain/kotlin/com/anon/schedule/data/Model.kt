package com.anon.schedule.data

import kotlinx.serialization.Serializable

/** 单节次的起止时间，如 "08:00" - "08:45" */
@Serializable
data class TimeSlot(val start: String, val end: String)

/** 一套上课时间（节次起止）。可保存多套，随时切换，导入新作息不会覆盖旧的 */
@Serializable
data class TimeTableBean(
    val id: Long,
    val name: String = "默认作息",
    val slots: List<TimeSlot> = defaultSlots()
)

/** 课表（支持多个课表）。settings=null 表示沿用全局默认配置 */
@Serializable
data class TableBean(
    val id: Long = 0L,
    val name: String = "我的课表",
    val settings: Settings? = null,
    val archived: Boolean = false,      // 已归档的旧学期课表（不在切换器里出现）
    val semesterName: String = ""       // 归档时的学期名，如「2025 秋季」
)

/** 课程基本信息 */
@Serializable
data class CourseBean(
    val id: Long,
    val name: String,
    val color: Int = 0,
    val tableId: Long = 0L,
    val remind: Boolean = true,  // 上课前是否提醒：关掉后这门课不排提醒闹钟
    val note: String = ""        // 课程备注：群号、课件链接、备忘，详情页展示
)

/**
 * 课程的一次具体安排（同一门课可有多条）。
 * type: 0=每周  1=单周  2=双周
 */
@Serializable
data class DetailBean(
    val id: Long,
    val courseId: Long,
    val day: Int,            // 1=周一 ... 7=周日
    val room: String = "",
    val teacher: String = "",
    val startNode: Int = 1,
    val step: Int = 1,
    val startWeek: Int = 1,
    val endWeek: Int = 20,
    val type: Int = 0,
    val tableId: Long = 0L
)

/** 临时变动记录。type: 0=调课  1=临时加课  2=停课 */
@Serializable
data class ChangeRecord(
    val id: Long,
    val type: Int,
    val fromDate: Long,      // epochDay：调课/停课/加课的日期
    val toDate: Long = 0L,   // epochDay：调课目标日期
    val endDate: Long = 0L,  // epochDay：加课持续到的日期（0 = 仅 fromDate 当天）
    val parity: Int = 0,     // 加课生效周：0=每周 1=单周 2=双周
    val name: String = "",   // 空 = 当天全部课程
    val teacher: String = "",
    val room: String = "",
    val startNode: Int = 1,
    val step: Int = 1,
    val fromNode: Int = 0,   // 被调课的源节次；0 = 按课程名整体匹配（旧数据行为）
    val detailId: Long = 0L, // 被调课的具体安排 id；同名课程各自独立，0 = 旧数据按课程名/源节次匹配
    val tableId: Long = -1L  // 归属课表；-1 = 旧数据（无该字段），加载时归到当时打开的课表
)

/** 临时变动是否属于某张课表；tableId < 0 是没有归属字段的旧数据，按当前课表处理 */
fun ChangeRecord.belongsTo(tableId: Long): Boolean = this.tableId == tableId || this.tableId < 0L

/** 待办：courseId=0 表示通用待办（不挂在某门课下），勾掉后仍保留记录 */
@Serializable
data class CourseTodo(
    val id: Long,
    val courseId: Long,
    val text: String,
    val done: Boolean = false,
    val createdAt: Long = 0L,
    val dueDate: Long = 0L,        // 截止日期（epochDay），0 = 没有日期
    val dueMinute: Int = -1,        // 截止时刻（当天第几分钟），-1 = 全天
    val remind: Boolean = false,    // 到截止时间发通知提醒
    val source: String = "",        // 来源：""=手动，cx_work / cx_exam / cx_ai=学习通作业 / 考试 / AI实践
    val sourceKey: String = "",     // 来源里的唯一标识，刷新学习通时用来去重
    val exam: Boolean = false,      // 手动标记为考试：会出现在今日页倒计时和考试小组件里
    val aheadDays: Int = 0          // 考前提前几天再提醒一次，0 = 不额外提醒
)

/** 一条成绩记录（从教务抓取，按 学年+学期 累积） */
@Serializable
data class GradeBean(
    val id: Long,
    val name: String,                 // 课程名（kcmc）
    val credit: Double = 0.0,         // 学分（xf）
    val score: String = "",           // 原始成绩（可能是「优秀」这类文字）
    val scoreNum: Double? = null,     // 数值成绩，解析不出=null（不计入加权）
    val gradePoint: Double? = null,   // 绩点（jd）
    val xnm: String = "",             // 学年，如 "2024"
    val xqm: String = "",             // 学期，如 "12"
    val teacher: String = ""
)

/** 课表配置（全局 settings 作为默认配置，每课表可有独立配置） */
@Serializable
data class Settings(
    // ---- 课表数据 ----
    val showOtherWeek: Boolean = true,   // 显示非本周课程
    val startDate: Long? = null,         // 开学日期（第一周周一，epochDay），null=未设置
    val maxWeek: Int = 20,               // 本学期总周数
    val currentWeek: Int = 1,            // 当前周数
    val sundayFirst: Boolean = false,    // 每周起始日：false=周一 true=周日
    val nodeCount: Int = 15,             // 一天课程节数
    // ---- 整体外观 ----
    val showGridLines: Boolean = true,          // 显示网格辅助线（颜色跟随界面文字颜色）
    val uiTextColorArgb: Int? = null,           // 界面文字颜色 null=默认主题色
    val headerTextSp: Int = 12,                 // 表头文字大小
    val showSlotTime: Boolean = true,           // 节次栏显示时间
    val showSaturday: Boolean = true,           // 显示周六
    val showSunday: Boolean = true,             // 显示周日
    // ---- 课程格子 ----
    val courseTextColorArgb: Int? = null,       // 课程文字颜色 null=默认统一深色字
    val courseTextOverlay: Boolean = false,     // 文字颜色叠加格子颜色
    val cellBorderColorArgb: Int? = null,       // 格子边框颜色 null=无边框
    val borderUseCellColor: Boolean = true,     // 边框使用格子颜色
    val borderDashed: Boolean = false,          // 格子使用虚线边框
    val cellHeightDp: Int = 68,                 // 课程格子高度
    val cellRadiusDp: Int = 5,                  // 格子圆角半径
    val cellAlphaPercent: Int = 85,             // 课程格子不透明度 %
    val otherWeekAlphaPercent: Int = 15,        // 非本周课程不透明比 %（相对格子不透明度）
    val courseTextSp: Int = 12,                 // 课程显示文字大小
    val textHorizontalCenter: Boolean = true,   // 格子文字水平居中
    val textVerticalCenter: Boolean = false,    // 格子文字竖直居中
    val showTimeInCell: Boolean = false,        // 在格子内显示上课时间
    val showRoomInCell: Boolean = false,        // 在格子内显示上课地点
    val showTeacherInCell: Boolean = true,      // 在格子内显示授课老师
    // ---- 主题 / 背景 ----
    val themeMode: Int = 2,              // 0=跟随系统 1=浅色 2=深色（默认深色）
    val themePalette: Int = 0,           // 主题配色 id（见 AppPalette，0=石墨）
    val appIcon: Int = 0,                // 桌面图标 id（见 AppIcon，0=原版插画）
    val floatingDock: Boolean = true,    // 悬浮底栏（false=贴在屏幕底部）
    val liquidGlass: Boolean = false,    // 液态玻璃（仅悬浮底栏开启时可用）
    val courseTodoEnabled: Boolean = true, // 点开课程时可加待办/规划
    val cardAlphaPercent: Int = 100,     // 卡片背景不透明度 %
    val backgroundPath: String? = null,  // 背景图
    // ---- 提醒 ----
    val reminderEnabled: Boolean = false,   // 上课前提醒
    val reminderLeadMinutes: Int = 10,      // 提前多少分钟提醒
    val nextClassNotifyEnabled: Boolean = false, // 通知栏常驻显示下节课
    // ---- 成绩 ----
    val gpaArithmetic: Boolean = false      // 平均分/绩点口径：false=学分加权（默认） true=算术平均
)

/** 学习通课程（网课）进度缓存：每次同步覆盖数值，hidden 是用户手动隐藏标记 */
@Serializable
data class CxProgressCourse(
    val courseId: String,
    val classId: String,
    val cpi: String = "",
    val name: String = "",
    val totalJobs: Int = 0,      // 章节任务点总数
    val doneJobs: Int = 0,       // 已完成任务点数
    val unknown: Boolean = false, // 完成数没取到（只有总数），页面显示「—」
    val synced: Boolean = false,  // 是否已拉过这门课的章节/任务点详情
    val beginDate: Long = 0L,    // 开课日期（epochDay，0=未知）
    val review: Boolean = false, // 章节处于复习状态（通常说明课程已结束）
    val hidden: Boolean = false, // 手动隐藏（老学期课程不手动结课时用）
    val error: String = "",      // 本次同步的失败原因，空=成功
    val updatedAt: Long = 0L     // 上次同步时间（毫秒）
)

/** 智慧树（知到）课程进度缓存：百分比来自官方「我的学堂」页的「我的进度」，只读统计 */
@Serializable
data class ZhsProgressCourse(
    val courseId: String,               // 课程唯一 id（recruitAndCourseId 或 courseId）
    val recruitId: String = "",
    val name: String = "",
    val percent: Double = -1.0,         // 我的进度 %（-1 = 没取到）
    val standardPercent: Double = -1.0, // 标准进度 %（-1 = 没取到）
    val url: String = "",               // 课程学习页链接
    val ended: Boolean = false,         // 已结束/已完成的课
    val synced: Boolean = false,        // 是否已读到进度
    val hidden: Boolean = false,        // 手动隐藏
    val error: String = "",
    val updatedAt: Long = 0L
)

@Serializable
data class AppState(
    val tables: List<TableBean> = listOf(TableBean()),
    val currentTableId: Long = 0L,
    val courses: List<CourseBean> = emptyList(),
    val details: List<DetailBean> = emptyList(),
    val slots: List<TimeSlot> = defaultSlots(),
    val timeTables: List<TimeTableBean> = emptyList(),  // 多套上课时间；空 = 旧数据，启动时自动迁移
    val currentTimeTableId: Long = 0L,                  // 当前使用的时间表 id
    val records: List<ChangeRecord> = emptyList(),
    val todos: List<CourseTodo> = emptyList(),  // 课程待办/规划
    val grades: List<GradeBean> = emptyList(),  // 教务成绩（多学期累积）
    val gradeTabOrder: List<String> = emptyList(),  // 成绩页标签顺序（"学年|学期"），长按调整后保存
    val cxProgress: List<CxProgressCourse> = emptyList(), // 学习通网课进度（最近一次同步结果）
    val zhsProgress: List<ZhsProgressCourse> = emptyList(), // 智慧树网课进度（最近一次同步结果）
    val settings: Settings = Settings()
)

/** 该课表的生效配置：优先课表自己的配置，否则回落到全局默认配置 */
fun AppState.tableSettings(tableId: Long = currentTableId): Settings =
    tables.firstOrNull { it.id == tableId }?.settings ?: settings

fun defaultSlots(): List<TimeSlot> = listOf(
    TimeSlot("08:40", "09:20"), TimeSlot("09:20", "10:00"),
    TimeSlot("10:05", "10:45"), TimeSlot("10:45", "11:25"),
    TimeSlot("11:30", "12:10"), TimeSlot("13:20", "14:00"),
    TimeSlot("14:00", "14:55"), TimeSlot("15:05", "15:50"),
    TimeSlot("15:55", "16:40"), TimeSlot("18:40", "20:10"),
    TimeSlot("20:30", "21:15"), TimeSlot("21:25", "22:05"),
    TimeSlot("21:35", "22:15"), TimeSlot("21:45", "22:25"),
    TimeSlot("21:55", "22:35")
)
