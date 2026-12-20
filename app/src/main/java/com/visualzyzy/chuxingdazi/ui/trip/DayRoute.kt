package com.visualzyzy.chuxingdazi.ui.trip

import com.visualzyzy.chuxingdazi.data.db.dao.ScheduleWithPlaceRow

/** 出发面板与算路共用同一站序，按安排的实际开始时间排列，跨夜段在当天新开始的安排之前。 */
internal class DayRoute(schedulesOnDay: List<ScheduleWithPlaceRow>) {
    val rows = schedulesOnDay.sortedWith(
        compareBy<ScheduleWithPlaceRow>({ it.schedule.planDate }, { it.schedule.startMin }, { it.schedule.sortHint }),
    )

    fun blockedReason(originFromSchedule: Boolean): String? {
        if (rows.isEmpty()) return "这天还没有安排点位"
        val viaCount = rows.size - if (originFromSchedule) 2 else 1
        if (viaCount > MAX_WAYPOINTS) return "有 $viaCount 个途经点，最多支持 $MAX_WAYPOINTS 个。请先调整安排。"
        for (index in 1 until rows.size) {
            val previous = rows[index - 1].schedule
            val current = rows[index].schedule
            if (previous.planDate == current.planDate && previous.startMin == current.startMin &&
                previous.sortHint == current.sortHint
            ) return "第 $index 站和第 ${index + 1} 站同时开始，请先明确先后顺序。"
            if (previous.placeId == current.placeId) {
                return "第 $index 站和第 ${index + 1} 站是同一地点，请先核对连续安排。"
            }
        }
        if (originFromSchedule && rows.size > 1 && rows.first().schedule.placeId == rows.last().schedule.placeId) {
            return "起点和终点相同，请调整安排或从我的位置出发。"
        }
        return null
    }

    companion object {
        const val MAX_WAYPOINTS = 15
    }
}
