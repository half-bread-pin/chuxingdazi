package com.visualzyzy.chuxingdazi.ui.navi

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2026-12-02 长时间无定位提示（≥5s）：纯函数单测，不起 Android/Compose。
 * 语义 = 从最后一次有效 fix（0=从未拿到）或开始观察时刻起算，距今 ≥ 阈值即提示。
 */
class LocationLostHintTest {

    @Test
    fun `首帧未到 4 秒不提示`() {
        assertFalse(isLocationLost(now = 103_999L, lastFixAt = 0L, observeStartAt = 100_000L))
    }

    @Test
    fun `首帧未到满 5 秒边界提示`() {
        assertTrue(isLocationLost(now = 105_000L, lastFixAt = 0L, observeStartAt = 100_000L))
    }

    @Test
    fun `尚未开始观察不提示`() {
        assertFalse(isLocationLost(now = 999_999L, lastFixAt = 0L, observeStartAt = 0L))
    }

    @Test
    fun `有 fix 后从 fix 时刻重新计时`() {
        assertFalse(isLocationLost(now = 114_999L, lastFixAt = 110_000L, observeStartAt = 100_000L))
        assertTrue(isLocationLost(now = 115_000L, lastFixAt = 110_000L, observeStartAt = 100_000L))
    }

    @Test
    fun `时钟回退不误判`() {
        assertFalse(isLocationLost(now = 99_000L, lastFixAt = 100_000L, observeStartAt = 90_000L))
        assertFalse(isLocationLost(now = 99_000L, lastFixAt = 0L, observeStartAt = 100_000L))
    }
}
