package com.visualzyzy.chuxingdazi.data.db

import com.visualzyzy.chuxingdazi.data.repo.InvalidScheduleException
import com.visualzyzy.chuxingdazi.data.repo.TripScheduleRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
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

    @Test
    fun `仅填开始日期时只限制首日边界`() {
        val s = schedule("2026-12-20", 540, 600)
        assertTrue(TripScheduleRange.fitsWithinNullable(s, "2026-12-20", null))
        assertTrue(TripScheduleRange.fitsWithinNullable(schedule("2026-12-25", 540, 600), "2026-12-20", null))
        assertFalse(TripScheduleRange.fitsWithinNullable(schedule("2026-12-19", 540, 600), "2026-12-20", null))
    }

    @Test
    fun `仅填结束日期时只限制末日边界`() {
        val s = schedule("2026-12-20", 540, 600)
        assertTrue(TripScheduleRange.fitsWithinNullable(s, null, "2026-12-20"))
        assertTrue(TripScheduleRange.fitsWithinNullable(schedule("2026-12-01", 540, 600), null, "2026-12-20"))
        assertFalse(TripScheduleRange.fitsWithinNullable(schedule("2026-12-21", 540, 600), null, "2026-12-20"))
    }

    @Test
    fun `两端都未填日期时不限制`() {
        assertTrue(TripScheduleRange.fitsWithinNullable(schedule("2026-12-20", 540, 600), null, null))
        // 没有边界可比较时不解析日期，不因脏日期误挡
        assertTrue(TripScheduleRange.fitsWithinNullable(schedule("not-a-date", 540, 600), null, null))
    }

    @Test
    fun `可空边界下跨天尾日按整段限制`() {
        // 22:00 开始、次日 01:30 结束：尾日 = 开始日 + 1
        val overnight = schedule("2026-12-20", 1320, 1530)
        assertFalse(TripScheduleRange.fitsWithinNullable(overnight, null, "2026-12-20"))
        assertTrue(TripScheduleRange.fitsWithinNullable(overnight, null, "2026-12-21"))
        assertTrue(TripScheduleRange.fitsWithinNullable(overnight, "2026-12-20", "2026-12-21"))
        assertFalse(TripScheduleRange.fitsWithinNullable(overnight, "2026-12-21", "2026-12-22"))
    }

    @Test
    fun `次日 00点00 结束不占用次日而 00点01 占用次日`() {
        val endsAtMidnight = schedule("2026-12-20", 540, 1440)
        assertTrue(TripScheduleRange.fitsWithinNullable(endsAtMidnight, null, "2026-12-20"))
        assertFalse(TripScheduleRange.fitsWithinNullable(endsAtMidnight, null, "2026-12-19"))

        val onePastMidnight = schedule("2026-12-20", 540, 1441)
        assertFalse(TripScheduleRange.fitsWithinNullable(onePastMidnight, null, "2026-12-20"))
        assertTrue(TripScheduleRange.fitsWithinNullable(onePastMidnight, null, "2026-12-21"))
    }

    @Test
    fun `已填写日期或安排日期无法解析时判定不通过`() {
        assertFalse(TripScheduleRange.fitsWithinNullable(schedule("not-a-date", 540, 600), "2026-12-20", null))
        assertFalse(TripScheduleRange.fitsWithinNullable(schedule("2026-12-20", 540, 600), "bad", null))
        assertFalse(TripScheduleRange.fitsWithinNullable(schedule("2026-12-20", 540, 600), null, ""))
        assertFalse(TripScheduleRange.fitsWithinNullable(schedule("2026-12-20", 540, 600), "bad", "bad"))
    }

    @Test
    fun `写入校验对越界和脏日期抛出明确提示`() {
        val beforeStart = assertThrows(InvalidScheduleException::class.java) {
            TripScheduleRange.requireFitsWithinNullable(schedule("2026-12-19", 540, 600), "2026-12-20", null)
        }
        assertTrue(beforeStart.message.orEmpty().contains("开始日之前"))

        val afterEnd = assertThrows(InvalidScheduleException::class.java) {
            TripScheduleRange.requireFitsWithinNullable(schedule("2026-12-20", 540, 1441), "2026-12-20", "2026-12-20")
        }
        assertTrue(afterEnd.message.orEmpty().contains("结束日之后"))

        val badDate = assertThrows(InvalidScheduleException::class.java) {
            TripScheduleRange.requireFitsWithinNullable(schedule("2026-12-20", 540, 600), "bad", null)
        }
        assertTrue(badDate.message.orEmpty().contains("无法解析"))
    }
}
