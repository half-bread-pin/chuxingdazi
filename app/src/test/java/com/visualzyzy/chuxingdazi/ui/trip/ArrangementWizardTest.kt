package com.visualzyzy.chuxingdazi.ui.trip

import com.visualzyzy.chuxingdazi.data.db.TestDb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class ArrangementWizardTest {
    @Test
    fun `失败停在本项 保存或跳过只推进一项`() {
        val places = listOf(
            TestDb.place("museum", "博物馆"),
            TestDb.place("garden", "花园"),
            TestDb.place("station", "车站"),
        )
        val first = ArrangementWizard(places)
        assertEquals("第 1 项，共 3 项", first.progress)
        assertSame(first, first.finish("museum", completed = false))

        val second = checkNotNull(first.finish("museum", completed = true))
        assertEquals("garden", second.current.id)
        assertSame(second, second.finish("museum", completed = true))
        assertSame(second, second.finish("garden", completed = false))

        val third = checkNotNull(second.finish("garden", completed = true))
        assertEquals("station", third.current.id)
        assertEquals("第 3 项，共 3 项", third.progress)
        assertNull(third.finish("station", completed = true))
    }
}
