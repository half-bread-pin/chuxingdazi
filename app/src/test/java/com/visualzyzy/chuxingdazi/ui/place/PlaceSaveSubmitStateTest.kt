package com.visualzyzy.chuxingdazi.ui.place

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 保存点位提交闸门：重复点击被忽略，成功或失败后恢复可提交。 */
class PlaceSaveSubmitStateTest {

    @Test
    fun `保存中忽略第二次提交 结束后可再次提交`() {
        val gate = PlaceSaveSubmitState()
        assertFalse(gate.saving)

        assertTrue(gate.tryBegin())
        assertTrue(gate.saving)
        assertFalse("保存中重复点击应被忽略", gate.tryBegin())

        gate.finish()
        assertFalse(gate.saving)
        assertTrue("保存失败恢复后可再次提交", gate.tryBegin())
        assertEquals(true, gate.saving)
    }
}
