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

    private fun parseDate(value: String): LocalDate? =
        runCatching { LocalDate.parse(value) }.getOrNull()
}
