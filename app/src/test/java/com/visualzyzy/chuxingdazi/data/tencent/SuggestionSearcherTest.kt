package com.visualzyzy.chuxingdazi.data.tencent

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.tencent.lbssearch.httpresponse.BaseObject
import com.tencent.lbssearch.httpresponse.HttpResponseListener
import com.tencent.lbssearch.`object`.param.SuggestionParam
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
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

/** SuggestionSearcher：按 key 复用检索实例，取消只丢弃本次回调不影响共用实例上的其它请求。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SuggestionSearcherTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val key = AtomicReference<String?>("test-key")
    private val created = CopyOnWriteArrayList<FakeSearchClient>()

    @Before
    fun setUp() {
        key.set("test-key")
        SuggestionSearcher.keyProvider = { key.get() }
        SuggestionSearcher.clientProvider = {
            FakeSearchClient().also { created.add(it) }
        }
    }

    @After
    fun tearDown() {
        SuggestionSearcher.clientProvider = null
        SuggestionSearcher.keyProvider = { TencentSdk.currentKey }
    }

    @Test
    fun `同一 key 复用同一联想检索实例`() {
        val searcher = SuggestionSearcher(context)
        val first = AtomicReference<List<SuggestionItem>?>(null)
        val second = AtomicReference<List<SuggestionItem>?>(null)
        val firstCalled = AtomicInteger()
        val secondCalled = AtomicInteger()

        searcher.search("西湖", null) { first.set(it); firstCalled.incrementAndGet() }
        searcher.search("灵隐", "杭州") { second.set(it); secondCalled.incrementAndGet() }

        assertEquals(1, created.size)
        val client = created.single()
        assertEquals(2, client.listeners.size)
        client.listeners[0].onFailure(-1, "done", null)
        client.listeners[1].onSuccess(0, null)
        assertEquals(1, firstCalled.get())
        assertEquals(1, secondCalled.get())
        assertNull(first.get())
        assertTrue(second.get() == emptyList<SuggestionItem>())
    }

    @Test
    fun `key 变化时重建实例并复用新 key 的实例`() {
        val searcher = SuggestionSearcher(context)
        searcher.search("西湖", null) {}
        assertEquals(1, created.size)
        created[0].listeners[0].onFailure(-1, "done", null)

        key.set("new-key")
        searcher.search("灵隐", null) {}
        assertEquals(2, created.size)
        assertNotSame(created[0], created[1])
        created[1].listeners[0].onFailure(-1, "done", null)

        searcher.search("断桥", null) {}
        assertEquals(2, created.size)
        assertEquals(2, created[1].listeners.size)
        created[1].listeners[1].onFailure(-1, "done", null)
    }

    @Test
    fun `取消只丢弃本次回调不影响共用实例上的其它请求`() {
        val searcher = SuggestionSearcher(context)
        val first = AtomicReference<List<SuggestionItem>?>(null)
        val second = AtomicReference<List<SuggestionItem>?>(null)
        val firstCalled = AtomicInteger()
        val secondCalled = AtomicInteger()

        val cancel = searcher.search("西湖", null) { first.set(it); firstCalled.incrementAndGet() }
        searcher.search("灵隐", null) { second.set(it); secondCalled.incrementAndGet() }
        assertEquals(1, created.size)
        val client = created.single()
        assertEquals(2, client.listeners.size)

        cancel()
        client.listeners[0].onSuccess(0, null)
        client.listeners[0].onFailure(-1, "late", null)
        client.listeners[1].onFailure(-1, "done", null)

        assertEquals("已取消请求不得再回调", 0, firstCalled.get())
        assertEquals("其它请求不受取消影响", 1, secondCalled.get())
        assertNull(first.get())
        assertNull(second.get())
    }

    private class FakeSearchClient : SuggestionSearcher.SearchClient {
        val listeners = CopyOnWriteArrayList<HttpResponseListener<BaseObject>>()

        override fun suggestion(
            param: SuggestionParam,
            listener: HttpResponseListener<BaseObject>,
        ) {
            listeners.add(listener)
        }
    }
}
