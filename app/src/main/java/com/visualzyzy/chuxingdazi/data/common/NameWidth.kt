package com.visualzyzy.chuxingdazi.data.common

/**
 * 名称宽度与截断纯函数（无 Compose / 无 Android UI 依赖）。
 *
 * 宽度单位 = 中文汉字：ASCII / 拉丁 / 半角标点计 0.5；中文汉字、全角符号计 1；
 * 补充平面字符（如 emoji）在 UTF-16 中是代理对，按两个码元累计，因此一个 emoji 计 2。
 *
 * 截断按**字素簇**推进，不会切开代理对、组合记号、变体选择符、ZWJ 序列、
 * 肤色修饰符或成对区域指示符（旗帜）；整簇放不下时整体丢弃。
 *
 * 说明：不使用 `java.text.BreakIterator`，因为 JDK 的 character 实例不合并
 * ZWJ/肤色序列（会把 `👨‍👩‍👧` 切成 5 段），JVM 与 Android 行为也不一致；
 * 这里用显式规则实现名称场景需要的字素簇子集，行为可单测、跨平台一致。
 *
 * UI 输入框（`ui/common/NameLimit`）与 AppFunctions 服务路径共用这一份语义；
 * 服务路径不得调用会弹 Toast 的 `NameLimit.clamp*`。
 */
object NameWidth {

    /** 点位 / 分类 / 清单的默认名称上限（单位 = 中文汉字）。 */
    const val DEFAULT_MAX_WIDTH = 40f

    /** 单个 UTF-16 码元宽度：半角 0.5，中文/全角/其余码元 1。 */
    fun charWidth(c: Char): Float = when {
        c.code in 0x20..0x2E7F -> 0.5f // ASCII / 拉丁 / 半角标点
        else -> 1f                     // 中文汉字、全角符号、代理码元等
    }

    /** 码点宽度：补充平面字符按代理对的两个码元累计。 */
    fun codePointWidth(codePoint: Int): Float =
        if (codePoint > 0xFFFF) {
            charWidth(Character.highSurrogate(codePoint)) + charWidth(Character.lowSurrogate(codePoint))
        } else {
            charWidth(codePoint.toChar())
        }

    /** 文本总宽度（单位 = 中文汉字），按码点遍历。 */
    fun widthOf(text: String): Float {
        var w = 0f
        var i = 0
        while (i < text.length) {
            val codePoint = text.codePointAt(i)
            w += codePointWidth(codePoint)
            i += Character.charCount(codePoint)
        }
        return w
    }

    /** 截断到指定宽度上限，按字素簇推进，不会落在簇中间。 */
    fun truncateTo(text: String, maxWidth: Float): String {
        var w = 0f
        val sb = StringBuilder()
        var start = 0
        while (start < text.length) {
            val end = nextClusterEnd(text, start)
            val clusterWidth = widthOfRange(text, start, end)
            if (w + clusterWidth > maxWidth) break
            w += clusterWidth
            sb.append(text, start, end)
            start = end
        }
        return sb.toString()
    }

    /** 截断到默认 40 汉字宽。 */
    fun truncateToDefault(text: String): String = truncateTo(text, DEFAULT_MAX_WIDTH)

    /**
     * 从 [start] 开始的一个字素簇结束位置（exclusive）。
     *
     * 规则（名称场景需要的 UAX#29 子集）：
     * - 组合记号、变体选择符、ZWNJ、emoji 标签字符总是并入当前簇；
     * - 肤色修饰符只有当前簇的基字符是 emoji 时才并入（`☝️🏻` 中间隔着 VS16 也算）；
     * - ZWJ 只有当前簇的基字符是 emoji 时才并入，且**其后一个码点必须是 emoji 基**，
     *   否则立即收束（不会把空格/标点吞进簇）；
     * - 区域指示符两两成簇（旗帜）；成对后组合记号/变体选择符仍可继续并入。
     */
    private fun nextClusterEnd(text: String, start: Int): Int {
        var i = start
        val first = text.codePointAt(i)
        i += Character.charCount(first)

        var lastBase = if (isExtendMember(first) || isRegionalIndicator(first)) NO_BASE else first
        var pendingZwj = first == ZWJ

        if (isRegionalIndicator(first) && i < text.length) {
            val next = text.codePointAt(i)
            if (isRegionalIndicator(next)) i += Character.charCount(next)
        }

        while (i < text.length) {
            val next = text.codePointAt(i)
            val nextCount = Character.charCount(next)
            when {
                // ZWJ 之后只接受 emoji 基，否则收束（防止吞掉空格/标点）。
                pendingZwj -> {
                    if (!isEmojiBase(next)) break
                    i += nextCount
                    lastBase = next
                    pendingZwj = false
                }
                isExtendMember(next) -> {
                    i += nextCount
                }
                next == ZWJ -> {
                    if (!isEmojiBase(lastBase)) break
                    i += nextCount
                    pendingZwj = true
                }
                isEmojiModifier(next) -> {
                    if (!isEmojiBase(lastBase)) break
                    i += nextCount
                }
                else -> break
            }
        }
        return i
    }

    /** [start, end) 区间的宽度（区间是一个完整字素簇）。 */
    private fun widthOfRange(text: String, start: Int, end: Int): Float {
        var w = 0f
        var i = start
        while (i < end) {
            val codePoint = text.codePointAt(i)
            w += codePointWidth(codePoint)
            i += Character.charCount(codePoint)
        }
        return w
    }

    /**
     * 组合记号、变体选择符、ZWNJ 与 emoji 标签字符：总是并入当前簇。
     * ZWJ 与肤色修饰符单独判断，不在此列。
     */
    private fun isExtendMember(codePoint: Int): Boolean {
        if (codePoint == ZWJ) return false
        if (codePoint == ZWNJ ||
            codePoint in 0xFE00..0xFE0F ||
            codePoint in 0xE0100..0xE01EF ||
            codePoint in 0xE0020..0xE007F
        ) {
            return true
        }
        val type = Character.getType(codePoint)
        return type == Character.NON_SPACING_MARK.toInt() ||
            type == Character.ENCLOSING_MARK.toInt() ||
            type == Character.COMBINING_SPACING_MARK.toInt()
    }

    /** 肤色修饰符。 */
    private fun isEmojiModifier(codePoint: Int): Boolean = codePoint in 0x1F3FB..0x1F3FF

    /**
     * Unicode Extended_Pictographic 码点区间表（ZWJ 序列中可作基的符号与 emoji）。
     *
     * 除补充平面 emoji 外，还包含 © ® ™ ℹ、↔..↙、↩↪ 等 BMP 符号；区域指示符与肤色
     * 修饰符本身可以成簇/修饰别人，但不是 ZWJ 序列的基，在 [isEmojiBase] 中单独排除。
     */
    private val EXTENDED_PICTOGRAPHIC_RANGES: List<IntRange> = listOf(
        0xA9..0xA9, 0xAE..0xAE, 0x203C..0x203C, 0x2049..0x2049, 0x2122..0x2122,
        0x2139..0x2139, 0x2194..0x2199, 0x21A9..0x21AA, 0x231A..0x231B, 0x2328..0x2328,
        0x23CF..0x23CF, 0x23E9..0x23F3, 0x23F8..0x23FA, 0x24C2..0x24C2, 0x25AA..0x25AB,
        0x25B6..0x25B6, 0x25C0..0x25C0, 0x25FB..0x25FE, 0x2600..0x2604, 0x260E..0x260E,
        0x2611..0x2611, 0x2614..0x2615, 0x2618..0x2618, 0x261D..0x261D, 0x2620..0x2620,
        0x2622..0x2623, 0x2626..0x2626, 0x262A..0x262A, 0x262E..0x262F, 0x2638..0x263A,
        0x2640..0x2640, 0x2642..0x2642, 0x2648..0x2653, 0x265F..0x2660, 0x2663..0x2663,
        0x2665..0x2666, 0x2668..0x2668, 0x267B..0x267B, 0x267E..0x267F, 0x2692..0x2697,
        0x2699..0x2699, 0x269B..0x269C, 0x26A0..0x26A1, 0x26A7..0x26A7, 0x26AA..0x26AB,
        0x26B0..0x26B1, 0x26BD..0x26BE, 0x26C4..0x26C5, 0x26C8..0x26C8, 0x26CE..0x26CF,
        0x26D1..0x26D1, 0x26D3..0x26D4, 0x26E9..0x26EA, 0x26F0..0x26F5, 0x26F7..0x26FA,
        0x26FD..0x26FD, 0x2702..0x2702, 0x2705..0x2705, 0x2708..0x270D, 0x270F..0x270F,
        0x2712..0x2712, 0x2714..0x2714, 0x2716..0x2716, 0x271D..0x271D, 0x2721..0x2721,
        0x2728..0x2728, 0x2733..0x2734, 0x2744..0x2744, 0x2747..0x2747, 0x274C..0x274C,
        0x274E..0x274E, 0x2753..0x2755, 0x2757..0x2757, 0x2763..0x2764, 0x2795..0x2797,
        0x27A1..0x27A1, 0x27B0..0x27B0, 0x27BF..0x27BF, 0x2934..0x2935, 0x2B05..0x2B07,
        0x2B1B..0x2B1C, 0x2B50..0x2B50, 0x2B55..0x2B55, 0x3030..0x3030, 0x303D..0x303D,
        0x3297..0x3297, 0x3299..0x3299, 0x1F004..0x1F004, 0x1F02C..0x1F02F, 0x1F094..0x1F09F,
        0x1F0AF..0x1F0B0, 0x1F0C0..0x1F0C0, 0x1F0CF..0x1F0D0, 0x1F0F6..0x1F0FF, 0x1F170..0x1F171,
        0x1F17E..0x1F17F, 0x1F18E..0x1F18E, 0x1F191..0x1F19A, 0x1F1AE..0x1F1E5, 0x1F201..0x1F20F,
        0x1F21A..0x1F21A, 0x1F22F..0x1F22F, 0x1F232..0x1F23A, 0x1F23C..0x1F23F, 0x1F249..0x1F25F,
        0x1F266..0x1F321, 0x1F324..0x1F393, 0x1F396..0x1F397, 0x1F399..0x1F39B, 0x1F39E..0x1F3F0,
        0x1F3F3..0x1F3F5, 0x1F3F7..0x1F3FA, 0x1F400..0x1F4FD, 0x1F4FF..0x1F53D, 0x1F549..0x1F54E,
        0x1F550..0x1F567, 0x1F56F..0x1F570, 0x1F573..0x1F57A, 0x1F587..0x1F587, 0x1F58A..0x1F58D,
        0x1F590..0x1F590, 0x1F595..0x1F596, 0x1F5A4..0x1F5A5, 0x1F5A8..0x1F5A8, 0x1F5B1..0x1F5B2,
        0x1F5BC..0x1F5BC, 0x1F5C2..0x1F5C4, 0x1F5D1..0x1F5D3, 0x1F5DC..0x1F5DE, 0x1F5E1..0x1F5E1,
        0x1F5E3..0x1F5E3, 0x1F5E8..0x1F5E8, 0x1F5EF..0x1F5EF, 0x1F5F3..0x1F5F3, 0x1F5FA..0x1F64F,
        0x1F680..0x1F6C5, 0x1F6CB..0x1F6D2, 0x1F6D5..0x1F6E5, 0x1F6E9..0x1F6E9, 0x1F6EB..0x1F6F0,
        0x1F6F3..0x1F6FF, 0x1F7DA..0x1F7FF, 0x1F80C..0x1F80F, 0x1F848..0x1F84F, 0x1F85A..0x1F85F,
        0x1F888..0x1F88F, 0x1F8AE..0x1F8AF, 0x1F8BC..0x1F8BF, 0x1F8C2..0x1F8CF, 0x1F8D9..0x1F8FF,
        0x1F90C..0x1F93A, 0x1F93C..0x1F945, 0x1F947..0x1F9FF, 0x1FA58..0x1FA5F, 0x1FA6E..0x1FAFF,
        0x1FC00..0x1FFFD,
    )

    /** emoji 基字符：按 Extended_Pictographic 判断，排除区域指示符与肤色修饰符本身。 */
    private fun isEmojiBase(codePoint: Int): Boolean {
        if (isRegionalIndicator(codePoint) || isEmojiModifier(codePoint)) return false
        return EXTENDED_PICTOGRAPHIC_RANGES.any { codePoint in it }
    }

    private fun isRegionalIndicator(codePoint: Int): Boolean = codePoint in 0x1F1E6..0x1F1FF

    private const val NO_BASE = -1
    private const val ZWJ = 0x200D
    private const val ZWNJ = 0x200C
}
