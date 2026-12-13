package com.visualzyzy.chuxingdazi.ui.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * MapView 资源所有权与销毁前 detach 顺序：
 * - 替换/关闭/释放均只销毁一次，关闭后接管的新资源立即销毁并拒绝；
 * - 销毁协调器保证已登记 detach 钩子先于 onDestroy 执行，销毁后登记/重复销毁均安全。
 */
class MapResourceOwnerTest {

    @Test
    fun `替换资源时销毁旧资源且关闭只销毁当前资源一次`() {
        val destroyed = mutableListOf<String>()
        val owner = MapResourceOwner<String> { destroyed += it }

        assertTrue(owner.adopt("a"))
        assertEquals(emptyList<String>(), destroyed)

        assertTrue(owner.adopt("b"))
        assertEquals(listOf("a"), destroyed)

        owner.close()
        assertEquals(listOf("a", "b"), destroyed)

        owner.close()
        assertEquals(listOf("a", "b"), destroyed)

        assertFalse("关闭后不得再接管资源", owner.adopt("c"))
        assertEquals(listOf("a", "b", "c"), destroyed)
        owner.close()
        assertEquals(listOf("a", "b", "c"), destroyed)
    }

    @Test
    fun `释放当前资源后关闭不重复销毁`() {
        val destroyed = mutableListOf<String>()
        val owner = MapResourceOwner<String> { destroyed += it }

        assertTrue(owner.adopt("a"))
        owner.release("a")
        assertEquals(listOf("a"), destroyed)

        owner.release("a")
        owner.close()
        assertEquals(listOf("a"), destroyed)
    }

    @Test
    fun `释放当前资源后重新接管新资源且关闭只销毁新资源`() {
        val destroyed = mutableListOf<String>()
        val owner = MapResourceOwner<String> { destroyed += it }

        assertTrue(owner.adopt("a"))
        owner.releaseCurrent()
        assertEquals(listOf("a"), destroyed)
        assertTrue(owner.adopt("b"))
        owner.releaseCurrent()
        owner.close()
        assertEquals(listOf("a", "b"), destroyed)
    }

    @Test
    fun `重复接管同一资源不重复销毁且销毁异常不阻断状态更新`() {
        var calls = 0
        val owner = MapResourceOwner<String> {
            calls++
            throw IllegalStateException("destroy failed")
        }

        assertTrue(owner.adopt("same"))
        assertTrue(owner.adopt("same"))
        assertEquals(0, calls)

        owner.close()
        assertEquals(1, calls)
        owner.close()
        assertEquals(1, calls)
    }

    @Test
    fun `销毁资源前先执行已登记的 detach 钩子且重复销毁幂等`() {
        val events = mutableListOf<String>()
        val registry = MapDestroyRegistry<String>()
        registry.registerDetach("view") { events += "detach" }
        registry.registerDetach("view") { events += "detach-2" }

        registry.destroy("view") { events += "destroy:$it" }
        registry.destroy("view") { events += "destroy-again:$it" }

        assertEquals(listOf("detach", "detach-2", "destroy:view"), events)
    }

    @Test
    fun `资源已销毁后登记的 detach 钩子立即执行且安全`() {
        val events = mutableListOf<String>()
        val registry = MapDestroyRegistry<String>()
        registry.destroy("view") { events += "destroy:$it" }

        registry.registerDetach("view") { events += "late-detach" }
        registry.registerDetach("view") { events += "late-detach-2" }

        assertEquals(listOf("destroy:view", "late-detach", "late-detach-2"), events)
    }

    @Test
    fun `owner 替换与释放触发销毁时总是先 detach 再 destroy`() {
        val events = mutableListOf<String>()
        val registry = MapDestroyRegistry<String>()
        val owner = MapResourceOwner<String> { key ->
            registry.destroy(key) { events += "destroy:$it" }
        }
        registry.registerDetach("a") { events += "detach:a" }
        registry.registerDetach("b") { events += "detach:b" }

        assertTrue(owner.adopt("a"))
        assertTrue(owner.adopt("b"))
        assertEquals(listOf("detach:a", "destroy:a"), events)

        owner.releaseCurrent()
        assertEquals(
            listOf("detach:a", "destroy:a", "detach:b", "destroy:b"),
            events,
        )
        owner.close()
        assertEquals(4, events.size)
    }

    @Test
    fun `detach 钩子异常不阻断其它钩子与销毁`() {
        val events = mutableListOf<String>()
        val registry = MapDestroyRegistry<String>()
        registry.registerDetach("view") {
            events += "detach-throws"
            throw IllegalStateException("detach failed")
        }
        registry.registerDetach("view") { events += "detach-ok" }

        registry.destroy("view") { events += "destroy:$it" }

        assertEquals(
            listOf("detach-throws", "detach-ok", "destroy:view"),
            events,
        )
    }
}
