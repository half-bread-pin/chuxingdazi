package com.visualzyzy.chuxingdazi.data.repo

import com.visualzyzy.chuxingdazi.data.db.entity.ScheduleEntity
import java.time.LocalDate

/**
 * 行程日期区间对「整段安排」的容纳规则。
 *
 * 一段安排算“落在区间内”当且仅当：开始日 ≥ 区间开始日，且跨天尾日 ≤ 区间结束日。
 * 跨天尾日沿用 [ScheduleEntity.spannedDays]（`(endMin - 1) / 1440`），这样 0 分钟段
 * 只占开始日一天，跨过 0 点的段会把第二天也算进去。
 *
 * 改日期的**预览**（[TripRepository.outOfRangeSchedules]）与**写入**
 * （[TripRepository.updateTripVersioned]）都必须调用本函数，
 * 不允许在 UI 或服务层另写一套判断。
 */
object TripScheduleRange {

    /**
     * @return `true` = 整段落在 `[startDate, endDate]` 内；`false` = 没有完整落在区间内
     *         （任一端伸出即算，应移回待安排）；`null` = 任一侧日期无法解析。解析失败时调用方应按
     *         “不删除”处理，避免脏数据造成误删。
     */
    fun fitsWithin(schedule: ScheduleEntity, startDate: String, endDate: String): Boolean? {
        val planDate = parseDate(schedule.planDate) ?: return null
        val start = parseDate(startDate) ?: return null
        val end = parseDate(endDate) ?: return null
        val endDay = planDate.plusDays(schedule.spannedDays.toLong())
        return !planDate.isBefore(start) && !endDay.isAfter(end)
    }

    /**
     * 整段移动写入用的可空边界判定。
     *
     * 与 [fitsWithin] 不同，允许行程只填写一侧日期：
     * - `startDate != null`：安排开始日不得早于该日；
     * - `endDate != null`：跨天尾日（[ScheduleEntity.spannedDays]）不得晚于该日；
     * - 两端都为 `null`：不限制日期。
     *
     * 已填写边界或安排自身日期无法解析时返回 `false`，写入路径必须阻止移动并提示；
     * 不能沿用 [fitsWithin] 的 `null` 语义静默放行。两端都未填写时不解析日期直接通过。
     */
    fun fitsWithinNullable(schedule: ScheduleEntity, startDate: String?, endDate: String?): Boolean =
        violationOf(schedule, startDate, endDate) == null

    /**
     * 同 [fitsWithinNullable]，不通过时抛带具体边界提示的 [InvalidScheduleException]。
     */
    fun requireFitsWithinNullable(schedule: ScheduleEntity, startDate: String?, endDate: String?) {
        violationOf(schedule, startDate, endDate)?.let { throw InvalidScheduleException(it) }
    }

    private fun violationOf(schedule: ScheduleEntity, startDate: String?, endDate: String?): String? {
        if (startDate == null && endDate == null) return null
        val planDate = parseDate(schedule.planDate)
            ?: return "安排日期无法解析：移动后整段安排须在行程日期内"
        val start = startDate?.let {
            parseDate(it) ?: return "行程开始日期无法解析：移动后整段安排须在行程日期内"
        }
        val end = endDate?.let {
            parseDate(it) ?: return "行程结束日期无法解析：移动后整段安排须在行程日期内"
        }
        if (start != null && planDate.isBefore(start)) {
            return "不能移到行程开始日之前：移动后整段安排须在行程日期内"
        }
        val endDay = planDate.plusDays(schedule.spannedDays.toLong())
        if (end != null && endDay.isAfter(end)) {
            return "不能移到行程结束日之后：移动后整段安排须在行程日期内"
        }
        return null
    }

    private fun parseDate(value: String): LocalDate? =
        runCatching { LocalDate.parse(value) }.getOrNull()
}
