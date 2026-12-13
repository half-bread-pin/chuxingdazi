package com.visualzyzy.chuxingdazi.data.common

import com.visualzyzy.chuxingdazi.ui.common.NameLimit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * NameWidth 抽取后与旧 NameLimit 逐条等价：同一组样例的宽度、截断结果必须完全一致，
 * 既有 Toast 入口的常量/语义保持不变。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NameWidthTest {

    private val samples = listOf(
        "",
        "a",
        "ab",
        "abc",
        "中文",
        "出行搭子",
        "Hello 世界",
        "全角，标点。",
        "emoji😀混排",
        "汉".repeat(39),
        "汉".repeat(40),
        "汉".repeat(41),
        "a".repeat(79),
        "a".repeat(80),
        "a".repeat(81),
        "a".repeat(201),
        "　全角空格",
        "混合-abc-中文-123",
    )

    @Test
    fun `常量与旧入口一致`() {
        assertEquals(40f, NameLimit.MAX_WIDTH)
        assertEquals(NameLimit.MAX_WIDTH, NameWidth.DEFAULT_MAX_WIDTH)
    }

    @Test
    fun `逐字符宽度一致`() {
        val chars = "a中，。😀\t\n\u3000~".toCharArray()
        chars.forEach { c ->
            assertEquals("char U+${c.code.toString(16)}", NameLimit.charWidth(c), NameWidth.charWidth(c), 0f)
        }
    }

    @Test
    fun `整串宽度一致`() {
        samples.forEach { assertEquals(it, NameLimit.widthOf(it), NameWidth.widthOf(it), 0f) }
    }

    @Test
    fun `默认截断结果一致`() {
        samples.forEach { assertEquals(it, NameLimit.truncateToLimit(it), NameWidth.truncateToDefault(it)) }
    }

    @Test
    fun `指定宽度截断结果一致`() {
        val widths = listOf(0f, 0.5f, 1f, 4f, 20f, 40f, 100f)
        widths.forEach { w ->
            samples.forEach { sample ->
                assertEquals("width=$w sample=$sample", NameLimit.truncateTo(sample, w), NameWidth.truncateTo(sample, w))
            }
        }
    }

    @Test
    fun `宽度语义锚点`() {
        assertEquals(2f, NameWidth.widthOf("中文"), 0f)
        assertEquals(1f, NameWidth.widthOf("ab"), 0f)
        assertEquals(1.5f, NameWidth.widthOf("中a"), 0f)
        assertEquals(40f, NameWidth.widthOf(NameWidth.truncateToDefault("汉".repeat(50))), 0f)
        assertEquals(40f, NameWidth.widthOf(NameWidth.truncateToDefault("a".repeat(500))), 0f)
        assertEquals(80, NameWidth.truncateToDefault("a".repeat(500)).length)
        assertTrue(NameWidth.widthOf("汉".repeat(41)) > NameWidth.DEFAULT_MAX_WIDTH)
    }

    @Test
    fun `emoji 按代理对计宽且截断不切断代理对`() {
        assertEquals(2f, NameWidth.widthOf("😀"), 0f)
        val text = "汉".repeat(39) + "😀"
        assertEquals(41f, NameWidth.widthOf(text), 0f)

        val clipped = NameWidth.truncateToDefault(text)
        assertEquals("汉".repeat(39), clipped)
        assertWellFormed(clipped)
        assertTrue(NameWidth.widthOf(clipped) <= NameWidth.DEFAULT_MAX_WIDTH)

        // 宽度刚好够时完整保留 emoji（38 + 2 = 40）。
        val fits = "汉".repeat(38) + "😀"
        assertEquals(fits, NameWidth.truncateToDefault(fits))
        assertWellFormed(NameWidth.truncateToDefault(fits))
    }

    @Test
    fun `字素簇截断不切开 ZWJ 家庭与肤色修饰符`() {
        // 👨‍👩‍👧 = 3 个 emoji + 2 个 ZWJ；宽度 2+0.5+2+0.5+2 = 7。
        val family = "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67"
        assertEquals(7f, NameWidth.widthOf(family), 0f)

        // 35 + 7 = 42：整簇放不下，必须整体丢弃（不能留 `👨‍👩‍` 残片）。
        assertEquals("汉".repeat(35), NameWidth.truncateToDefault("汉".repeat(35) + family))
        // 33 + 7 = 40：完整保留。
        assertEquals("汉".repeat(33) + family, NameWidth.truncateToDefault("汉".repeat(33) + family))

        // 👍🏽 = emoji + 肤色修饰符；宽度 2+2 = 4。
        val thumb = "\uD83D\uDC4D\uD83C\uDFFD"
        assertEquals(4f, NameWidth.widthOf(thumb), 0f)
        // 38 + 4 = 42：整簇放不下，不得只保留 👍。
        assertEquals("汉".repeat(38), NameWidth.truncateToDefault("汉".repeat(38) + thumb))

        // 旗帜：两个区域指示符成簇，宽度 2+2 = 4。
        val flag = "\uD83C\uDDE8\uD83C\uDDF3"
        assertEquals(4f, NameWidth.widthOf(flag), 0f)
        assertEquals("汉".repeat(38), NameWidth.truncateToDefault("汉".repeat(38) + flag))
    }

    @Test
    fun `ZWJ 后的箭头 emoji 基保持整簇不切开`() {
        val shift = "\uD83D\uDE42\u200D\u2194\uFE0F" // 🙂‍↔️
        val upDown = "\uD83D\uDE42\u200D\u2195\uFE0F" // 🙂‍↕️

        // 🙂(2) + ZWJ(0.5) + ↔(0.5) + VS16(1) = 4；扩展符号也算 emoji 基，整串一簇。
        assertEquals(4f, NameWidth.widthOf(shift), 0f)
        assertEquals(4f, NameWidth.widthOf(upDown), 0f)

        // 37 + 4 = 41：整簇放不下，必须整簇丢弃，不能留下 `🙂\u200D` 残片。
        assertEquals("汉".repeat(37), NameWidth.truncateToDefault("汉".repeat(37) + shift))
        assertEquals("汉".repeat(37), NameWidth.truncateToDefault("汉".repeat(37) + upDown))
        assertTrue(!NameWidth.truncateToDefault("汉".repeat(37) + shift).contains('\u200D'))
        assertTrue(!NameWidth.truncateToDefault("汉".repeat(37) + upDown).contains('\u200D'))

        // 36 + 4 = 40：完整保留；截断结果不得以 ZWJ 结尾。
        assertEquals("汉".repeat(36) + shift, NameWidth.truncateToDefault("汉".repeat(36) + shift))
        assertEquals("汉".repeat(36) + upDown, NameWidth.truncateToDefault("汉".repeat(36) + upDown))
        assertTrue(!NameWidth.truncateTo(shift, 2.5f).endsWith("\u200D"))
        assertEquals(shift, NameWidth.truncateTo(shift, 4f))
        assertEquals("", NameWidth.truncateTo(shift, 2f))
    }

    @Test
    fun `组合重音不拆成孤立基字符`() {
        val text = "e\u0301e\u0301e\u0301"

        // 每簇 `e` + 组合重音，宽 0.5+0.5 = 1。
        assertEquals("e\u0301", NameWidth.truncateTo(text, 1.5f))
        assertEquals("e\u0301e\u0301", NameWidth.truncateTo(text, 2f))
        assertTrue(NameWidth.truncateTo(text, 0.9f).isEmpty())
        assertEquals(3f, NameWidth.widthOf(text), 0f)
    }

    @Test
    fun `变体选择符加肤色修饰符保持同簇`() {
        // ☝️🏻 = ☝(0.5) + VS16(1) + 🏻(2)，宽 3.5；中间隔着 VS16 仍必须并成一簇。
        val pointUp = "\u261D\uFE0F\uD83C\uDFFB"
        assertEquals(3.5f, NameWidth.widthOf(pointUp), 0f)

        // 36 + 3.5 = 39.5：完整保留。
        assertEquals(
            "汉".repeat(36) + pointUp,
            NameWidth.truncateToDefault("汉".repeat(36) + pointUp),
        )
        // 37 + 3.5 = 40.5：整簇丢弃，不得只留 `☝️`。
        assertEquals("汉".repeat(37), NameWidth.truncateToDefault("汉".repeat(37) + pointUp))
    }

    @Test
    fun `区域指示符成对且奇数个自成最后一簇`() {
        val cn = "\uD83C\uDDE8\uD83C\uDDF3"
        val us = "\uD83C\uDDFA\uD83C\uDDF8"
        assertEquals(
            "汉".repeat(36) + cn,
            NameWidth.truncateToDefault("汉".repeat(36) + cn + us),
        )

        // 3 个区域指示符：前两个一簇（宽 4），第三个单独一簇（宽 2），总宽 6。
        val three = cn + "\uD83C\uDDFA"
        assertEquals(6f, NameWidth.widthOf(three), 0f)
        assertEquals(cn, NameWidth.truncateTo(three, 4f))
        assertEquals(three, NameWidth.truncateTo(three, 6f))
    }

    @Test
    fun `ZWJ 后只接 emoji 基且不吞空格`() {
        val text = "a\u200D b"

        // `a` 不是 emoji 基：ZWJ 不并入 `a`，而是自成一簇；后续空格不得被吞。
        assertEquals("a", NameWidth.truncateTo(text, 0.5f))
        val clipped = NameWidth.truncateTo(text, 1f)
        assertEquals("a\u200D", clipped)
        assertTrue(clipped.none { it == ' ' })
    }

    @Test
    fun `中文名截断边界`() {
        assertEquals("汉".repeat(40), NameWidth.truncateToDefault("汉".repeat(40)))
        assertEquals("汉".repeat(40), NameWidth.truncateToDefault("汉".repeat(41)))
        assertEquals("汉".repeat(20), NameWidth.truncateTo("汉".repeat(21), 20f))
        assertEquals(40f, NameWidth.widthOf("汉".repeat(40)), 0f)
    }

    @Test
    fun `纯 ASCII 边界按半角累加`() {
        assertEquals(40f, NameWidth.widthOf(NameWidth.truncateToDefault("a".repeat(81))), 0f)
        assertEquals("a".repeat(80), NameWidth.truncateToDefault("a".repeat(81)))
        assertEquals("a".repeat(79), NameWidth.truncateTo("a".repeat(81), 39.5f))
    }

    /** 校验字符串不含孤立代理项（UTF-16 well-formed）。 */
    private fun assertWellFormed(text: String) {
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (Character.isHighSurrogate(c)) {
                assertTrue("孤立高代理 @$i", i + 1 < text.length && Character.isLowSurrogate(text[i + 1]))
                i += 2
            } else {
                assertTrue("孤立低代理 @$i", !Character.isLowSurrogate(c))
                i += 1
            }
        }
    }
}
