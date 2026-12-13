package com.visualzyzy.chuxingdazi.data.tencent

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.tencent.lbssearch.httpresponse.BaseObject
import com.tencent.lbssearch.httpresponse.HttpResponseListener
import com.tencent.lbssearch.`object`.param.Address2GeoParam
import com.tencent.lbssearch.`object`.param.Geo2AddressParam
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** GeoCoderService：按 key 复用检索实例，取消只丢弃本次回调不影响其它并发请求。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GeoCoderServiceTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val key = AtomicReference<String?>("test-key")
    private val created = CopyOnWriteArrayList<FakeSearchClient>()

    @Before
    fun setUp() {
        key.set("test-key")
        GeoCoderService.keyProvider = { key.get() }
        GeoCoderService.clientProvider = {
            FakeSearchClient().also { created.add(it) }
        }
    }

    @After
    fun tearDown() {
        GeoCoderService.clientProvider = null
        GeoCoderService.keyProvider = { TencentSdk.currentKey }
    }

    @Test
    fun `reverseGeocode 同一 key 复用同一检索实例`() = runBlocking {
        val first = async(Dispatchers.Default) {
            GeoCoderService.reverseGeocode(context, 30.25, 120.14)
        }
        awaitCondition { created.sumOf { it.geoRequests.size } >= 1 }
        val second = async(Dispatchers.Default) {
            GeoCoderService.reverseGeocode(context, 31.25, 121.14)
        }
        awaitCondition { created.sumOf { it.geoRequests.size } >= 2 }

        assertEquals(1, created.size)
        val client = created.single()
        client.geoRequests[0].onFailure(-1, "done", null)
        client.geoRequests[1].onFailure(-1, "done", null)
        assertNull(first.await())
        assertNull(second.await())
    }

    @Test
    fun `key 变化时重建实例并复用新 key 的实例`() = runBlocking {
        val first = async(Dispatchers.Default) {
            GeoCoderService.reverseGeocode(context, 30.25, 120.14)
        }
        awaitCondition { created.sumOf { it.geoRequests.size } >= 1 }
        assertEquals(1, created.size)
        created[0].geoRequests[0].onFailure(-1, "done", null)
        assertNull(first.await())

        key.set("new-key")
        val second = async(Dispatchers.Default) {
            GeoCoderService.reverseGeocode(context, 31.25, 121.14)
        }
        awaitCondition { created.sumOf { it.geoRequests.size } >= 2 }
        assertEquals(2, created.size)
        assertNotSame(created[0], created[1])

        val third = async(Dispatchers.Default) {
            GeoCoderService.reverseGeocode(context, 32.25, 122.14)
        }
        awaitCondition { created.sumOf { it.geoRequests.size } >= 3 }
        assertEquals(2, created.size)
        assertEquals(2, created[1].geoRequests.size)

        created[1].geoRequests[0].onFailure(-1, "done", null)
        created[1].geoRequests[1].onFailure(-1, "done", null)
        assertNull(second.await())
        assertNull(third.await())
    }

    @Test
    fun `取消只丢弃本次回调不影响共用实例上的其它请求`() = runBlocking {
        val first = async(Dispatchers.Default) {
            GeoCoderService.reverseGeocode(context, 30.25, 120.14)
        }
        awaitCondition { created.sumOf { it.geoRequests.size } >= 1 }
        val second = async(Dispatchers.Default) {
            GeoCoderService.reverseGeocode(context, 31.25, 121.14)
        }
        awaitCondition { created.sumOf { it.geoRequests.size } >= 2 }
        assertEquals(1, created.size)

        val client = created.single()
        first.cancelAndJoin()

        // 取消后晚到的回调被丢弃，不产生结果也不触发全局取消。
        client.geoRequests[0].onFailure(-1, "late", null)
        client.geoRequests[1].onSuccess(0, null)
        assertNull(second.await())
    }

    @Test
    fun `空 key 返回 null 且不创建检索实例`() = runBlocking {
        for (blank in listOf(null, "", "   ")) {
            key.set(blank)
            assertNull(GeoCoderService.reverseGeocode(context, 30.25, 120.14))
            assertNull(GeoCoderService.geocode(context, "杭州"))
        }
        assertTrue(created.isEmpty())
    }

    @Test
    fun `reverseGeocode 与 geocode 共用同一 key 的实例`() = runBlocking {
        val reverse = async(Dispatchers.Default) {
            GeoCoderService.reverseGeocode(context, 30.25, 120.14)
        }
        awaitCondition { created.sumOf { it.geoRequests.size } >= 1 }
        val geo = async(Dispatchers.Default) {
            GeoCoderService.geocode(context, "杭州")
        }
        awaitCondition { created.sumOf { it.addressRequests.size } >= 1 }

        assertEquals(1, created.size)
        val client = created.single()
        client.geoRequests[0].onFailure(-1, "done", null)
        client.addressRequests[0].onFailure(-1, "done", null)
        assertNull(reverse.await())
        assertNull(geo.await())
    }

    private suspend fun awaitCondition(condition: () -> Boolean) {
        withTimeout(5_000L) {
            while (!condition()) delay(1L)
        }
    }

    private class FakeSearchClient : GeoCoderService.SearchClient {
        val geoRequests = CopyOnWriteArrayList<HttpResponseListener<BaseObject>>()
        val addressRequests = CopyOnWriteArrayList<HttpResponseListener<BaseObject>>()

        override fun geo2address(
            param: Geo2AddressParam,
            listener: HttpResponseListener<BaseObject>,
        ) {
            geoRequests.add(listener)
        }

        override fun address2geo(
            param: Address2GeoParam,
            listener: HttpResponseListener<BaseObject>,
        ) {
            addressRequests.add(listener)
        }
    }
}
