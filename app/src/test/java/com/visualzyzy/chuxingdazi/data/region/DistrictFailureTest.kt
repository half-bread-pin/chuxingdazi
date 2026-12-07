package com.visualzyzy.chuxingdazi.data.region

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DistrictFailureTest {

    @Test
    fun `首次失败计数为1且不暂停`() {
        assertEquals(DistrictFailureOutcome(1, false), nextDistrictFailure(0))
    }

    @Test
    fun `连续失败累计到4不暂停`() {
        assertEquals(DistrictFailureOutcome(4, false), nextDistrictFailure(3))
    }

    @Test
    fun `达到上限5时计数清零并本轮放弃`() {
        val outcome = nextDistrictFailure(4)
        assertEquals(0, outcome.count)
        assertTrue(outcome.pauseAuto)
    }

    @Test
    fun `负数按0处理`() {
        assertEquals(DistrictFailureOutcome(1, false), nextDistrictFailure(-3))
    }

    @Test
    fun `自定义上限同样生效`() {
        assertFalse(nextDistrictFailure(1, max = 3).pauseAuto)
        assertTrue(nextDistrictFailure(2, max = 3).pauseAuto)
    }
}
