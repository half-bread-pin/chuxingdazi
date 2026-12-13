package com.visualzyzy.chuxingdazi.data.db

import com.visualzyzy.chuxingdazi.data.repo.TripScheduleRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 行程日期区间判定：预览与写入共用的唯一规则。
 * 这里锁定“同日段 / 跨天尾 / 0 分钟段 / 脏日期”四种边界，避免 UI 预览与写入各写一套。
 */
class TripScheduleRangeTest {

    private fun schedule(planDate: String, startMin: Int, endMin: Int) =
        TestDb.schedule("s", "t", "p", planDate, startMin, endMin)

    @Test
    fun `同日段按开始日与区间比较`() {
        val s = schedule("2026-10-03", 540, 600)
        assertEquals(true, TripScheduleRange.fitsWithin(s, "2026-10-01", "2026-10-05"))
        assertEquals(false, TripScheduleRange.fitsWithin(s, "2026-10-04", "2026-10-05"))
        assertEquals(false, TripScheduleRange.fitsWithin(s, "2026-10-01", "2026-10-02"))
    }

    @Test
    fun `跨天段按跨天尾日整段判断`() {
        // 22:00 开始、次日 01:30 结束：尾日 = 开始日 + 1
        val overnight = schedule("2026-10-05", 1320, 1530)
        assertEquals(false, TripScheduleRange.fitsWithin(overnight, "2026-10-01", "2026-10-05"))
        assertEquals(true, TripScheduleRange.fitsWithin(overnight, "2026-10-01", "2026-10-06"))
        // 整段落在区间外（不是只有开始日在外）
        assertEquals(false, TripScheduleRange.fitsWithin(overnight, "2026-10-06", "2026-10-07"))
    }

    @Test
    fun `0 分钟段只占开始日一天`() {
        val zero = schedule("2026-10-05", 600, 600)
        assertEquals(true, TripScheduleRange.fitsWithin(zero, "2026-10-05", "2026-10-05"))
        assertEquals(false, TripScheduleRange.fitsWithin(zero, "2026-10-01", "2026-10-04"))
    }

    @Test
    fun `日期无法解析时返回 null 交由调用方按不删除处理`() {
        assertNull(TripScheduleRange.fitsWithin(schedule("not-a-date", 0, 60), "2026-10-01", "2026-10-02"))
        assertNull(TripScheduleRange.fitsWithin(schedule("2026-10-01", 0, 60), "bad", "2026-10-02"))
        assertNull(TripScheduleRange.fitsWithin(schedule("2026-10-01", 0, 60), "2026-10-01", ""))
    }
}
