package com.visualzyzy.chuxingdazi.data.backup

import org.junit.Assert.assertEquals
import org.junit.Test

class UniqueNameTest {

    @Test
    fun `空集合保留原名`() {
        assertEquals("周末", uniqueName("周末", emptySet()))
    }

    @Test
    fun `已占用则从2顺延`() {
        assertEquals("周末(2)", uniqueName("周末", setOf("周末")))
    }

    @Test
    fun `连续占用继续顺延`() {
        assertEquals("周末(3)", uniqueName("周末", setOf("周末", "周末(2)")))
        assertEquals("周末(4)", uniqueName("周末", setOf("周末", "周末(2)", "周末(3)")))
    }
}
