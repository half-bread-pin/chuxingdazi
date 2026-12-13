package com.visualzyzy.chuxingdazi.data.navi

import com.tencent.tencentmap.mapsdk.maps.TencentMapOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** [NavixMapKeyInjector] 纯逻辑与反射注入单测（不触发 Binder）。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NavixMapKeyInjectorTest {

    @Test
    fun needsInjection_onlyWhenKeyNonBlankAndDifferent() {
        assertTrue(NavixMapKeyInjector.needsInjection("QLYBZ-KEY", null))
        assertTrue(NavixMapKeyInjector.needsInjection("QLYBZ-KEY", ""))
        assertTrue(NavixMapKeyInjector.needsInjection("QLYBZ-KEY", "OTHER"))
        assertFalse(NavixMapKeyInjector.needsInjection("QLYBZ-KEY", "QLYBZ-KEY"))
    }

    @Test
    fun needsInjection_blankKeyNeverInjected() {
        assertFalse(NavixMapKeyInjector.needsInjection(null, null))
        assertFalse(NavixMapKeyInjector.needsInjection("", null))
        assertFalse(NavixMapKeyInjector.needsInjection("   ", null))
        assertFalse(NavixMapKeyInjector.needsInjection("   ", "QLYBZ-KEY"))
    }

    @Test
    fun inject_blankKeySkipsSafely() {
        assertFalse(NavixMapKeyInjector.inject(null))
        assertFalse(NavixMapKeyInjector.inject(""))
        assertFalse(NavixMapKeyInjector.inject("   "))
    }

    @Test
    fun inject_writesMapKeyAndHandlesChangedAndUnchangedKey() {
        val options = TencentMapOptions()
        val resolve = { options }

        assertTrue("首次写入不同 Key 返回 true", NavixMapKeyInjector.inject("KEY-ONE", resolve))
        assertEquals("KEY-ONE", options.mapKey)

        assertTrue("Key 未变更仍返回 true", NavixMapKeyInjector.inject("KEY-ONE", resolve))
        assertEquals("KEY-ONE", options.mapKey)

        assertTrue("Key 变更写入返回 true", NavixMapKeyInjector.inject("KEY-TWO", resolve))
        assertEquals("KEY-TWO", options.mapKey)
    }

    @Test
    fun inject_missingSharedOptionsReturnsFalseFallback() {
        assertFalse(NavixMapKeyInjector.inject("QLYBZ-KEY") { null })
    }

    @Test
    fun resolveSharedOptions_reflectsNavigatorMapViewStaticField() {
        val options = NavixMapKeyInjector.resolveSharedOptions()
        assertNotNull("应解析 NavigatorMapView.sOptions", options)

        assertTrue(NavixMapKeyInjector.inject("KEY-REFLECT"))
        assertEquals("KEY-REFLECT", NavixMapKeyInjector.resolveSharedOptions()?.mapKey)
    }

    @Test
    fun resolveSharedOptions_missingClassOrFieldReturnsNullFallback() {
        assertNull(NavixMapKeyInjector.resolveSharedOptions(className = "com.tencent.navix.NoSuchView"))
        assertNull(NavixMapKeyInjector.resolveSharedOptions(fieldName = "noSuchField"))
    }
}
