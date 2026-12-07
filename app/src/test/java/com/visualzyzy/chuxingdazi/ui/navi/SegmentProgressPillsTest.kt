package com.visualzyzy.chuxingdazi.ui.navi

import com.visualzyzy.chuxingdazi.data.tencent.RouteStepInfo
import com.visualzyzy.chuxingdazi.data.tencent.RouteStepKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 段进度条布局决策纯函数单测，不起 Android/Compose。
 * 宽度以数值传入（约定 1f = 1dp）：› 胶囊间成本 15（5gap+›5+5gap）、边界 › 成本 10（›5+单侧 gap5）、
 * 胶囊水平内边距 16，与实现常量一致。
 * 摆放口径（用户拍板）：进度条恒单行——放不下靠丢段收缩，不做两行全显（maxRows=1）。
 */
class SegmentProgressPillsTest {

    private fun step(kind: RouteStepKind, line: String? = null) = RouteStepInfo(
        kind = kind,
        lineTitle = line,
        directionText = null,
        stationCount = null,
        boardName = null,
        alightName = null,
        boardLoc = null,
        alightLoc = null,
        instruction = null,
        roadName = null,
        fareYuan = null,
        distanceM = 1000,
        durationSec = 300,
        points = emptyList(),
    )

    // ---- 行分配 ----

    @Test
    fun rows_singleLineFits() {
        val rows = assignPillRows(listOf(36f, 50f, 40f), 200f, 15f, 1)
        assertEquals(listOf(listOf(0, 1, 2)), rows)
    }

    @Test
    fun rows_needsSecondRow_returnsNull() {
        // 220 下每行只装 3 颗 → 5 颗需两行 > maxRows=1 → null（上层转丢段窗口）
        assertNull(assignPillRows(listOf(60f, 60f, 60f, 60f, 60f), 220f, 15f, 1))
    }

    @Test
    fun rows_edgeArrowGluedToNeighbor() {
        // 边界 › 与首/末胶囊绑定：含边界放不进空行 → 整体无解；放得下 → 单行
        assertNull(assignPillRows(listOf(236f), 250f, 15f, 1, leadWidth = 10f, trailWidth = 10f))
        assertEquals(listOf(listOf(0)), assignPillRows(listOf(236f), 256f, 15f, 1, leadWidth = 10f, trailWidth = 10f))
        // 末颗胶囊 + trail › 当行放不下 → 需第二行 > maxRows=1 → 无解（上层继续丢段）
        assertNull(assignPillRows(listOf(100f, 100f), 215f, 15f, 1, trailWidth = 10f))
    }

    // ---- 丢段窗口（恒单行）----

    @Test
    fun window_fullFits_noDrop() {
        val d = decidePillWindow(listOf(36f, 50f, 40f), 1, 200f, 15f, 10f, 16f)
        assertEquals(0, d.start)
        assertEquals(2, d.end)
        assertNull(d.shrinkCapPx)
    }

    @Test
    fun window_userCase1_dropOldestLeft() {
        // 用户例 1 锚：3 段〔步行已走 / 超长合并线名已走 / 步行当前〕，全量单行 338 > 320
        // → 丢最老已走段 → 窗口=后两段，单行 246+15+36=297 ≤ 320（含左边界 › 成本 10）
        val d = decidePillWindow(listOf(36f, 236f, 36f), 2, 320f, 15f, 10f, 16f)
        assertEquals(1, d.start)
        assertEquals(2, d.end)
        assertNull(d.shrinkCapPx)
    }

    @Test
    fun window_userCase2_shrinkToCurrentOnly() {
        // 用户例 2 锚：当前段 236dp、左右都有段、可用宽连 [边界›+当前段] 都容不下（10+236=246 > 240）
        // → 两侧丢光只剩当前段；双侧边界 ›（10+236+10=256）仍超宽 → 极限收缩帽 = 240−10−10−16
        val d = decidePillWindow(listOf(40f, 236f, 40f), 1, 240f, 15f, 10f, 16f)
        assertEquals(1, d.start)
        assertEquals(1, d.end)
        assertEquals(204f, d.shrinkCapPx!!, 0.001f)
    }

    @Test
    fun window_dropOrder_leftOldestThenRightFarthest() {
        // 5 段短名、当前第 3：先丢左侧（最老 0→1→2 到 idx 为止），左侧丢光才丢右侧（最远 4→3）；
        // [2,3] 两颗含双侧边界 › 单行 225 > 200 仍放不下 → 丢到只剩当前段（120 ≤ 200）
        val d = decidePillWindow(listOf(100f, 100f, 100f, 100f, 100f), 2, 200f, 15f, 10f, 16f)
        assertEquals(2, d.start)
        assertEquals(2, d.end)
        assertNull(d.shrinkCapPx)
    }

    @Test
    fun window_fiveSegs_deviceChain() {
        // 红米真机 5 段链锚〔步/铁4/步/916路合并/步〕：全量 512 > 353；
        // 先左丢 0、1 → 窗口 [2..4]：lead ›(10)+36+15+236+15+36 = 348 ≤ 353（末段无 trail ›）单行成立
        val d3 = decidePillWindow(listOf(36f, 104f, 36f, 236f, 36f), 3, 353f, 15f, 10f, 16f)
        assertEquals(2, d3.start)
        assertEquals(4, d3.end)
        assertNull(d3.shrinkCapPx)

        // 当前段=末段步行（idx=4）：同样停在 [2..4]（idx 落窗内即停，不继续丢）
        val d4 = decidePillWindow(listOf(36f, 104f, 36f, 236f, 36f), 4, 353f, 15f, 10f, 16f)
        assertEquals(2, d4.start)
        assertEquals(4, d4.end)
        assertNull(d4.shrinkCapPx)
    }

    @Test
    fun window_edgeArrowOnlyOnHiddenSide() {
        // 当前段=首段 → 无左边界 ›（收缩帽不含 lead 成本）
        val first = decidePillWindow(listOf(236f, 60f, 60f), 0, 130f, 15f, 10f, 16f)
        assertEquals(0, first.start)
        assertEquals(0, first.end)
        assertEquals(130f - 10f - 16f, first.shrinkCapPx!!, 0.001f)

        // 当前段=末段 → 无右边界 ›（收缩帽不含 trail 成本）
        val last = decidePillWindow(listOf(60f, 60f, 236f), 2, 65f, 15f, 10f, 16f)
        assertEquals(2, last.start)
        assertEquals(2, last.end)
        assertEquals(65f - 10f - 16f, last.shrinkCapPx!!, 0.001f)
    }

    @Test
    fun window_degenerateInputs() {
        // 空表/零可用宽：钳回当前段、不收缩（上层空表不渲染，决策层不得抛异常）
        val d = decidePillWindow(emptyList(), 0, 0f, 15f, 10f, 16f)
        assertEquals(0, d.start)
        assertNull(d.shrinkCapPx)
    }

    // ---- 站名滚动（保留既有用例） ----

    @Test
    fun stationName_widthAndSixCharWindow() {
        // P5：汉字=1 宽、半角=0.5 宽；≤6 汉字宽整串直画，超出才滚动
        assertEquals(1f, StationNameTicker.charWidth('起'))
        assertEquals(0.5f, StationNameTicker.charWidth('8'))
        assertEquals(6f, StationNameTicker.displayWidth("abcdefghijkl")) // 12 半角 = 6 汉字宽
        assertEquals(4f, StationNameTicker.displayWidth("芳馨园东")) // 4 汉字
        assertTrue(!StationNameTicker.needsScroll("芳馨园东"))
        assertTrue(!StationNameTicker.needsScroll("abcdefghijkl"))
        assertTrue(StationNameTicker.needsScroll("abcdefghijklm")) // 6.5 宽
        assertTrue(StationNameTicker.needsScroll("天津市第一人民医院公交站"))
    }

    @Test
    fun stationName_tickerFrameParameters() {
        // P5：2px/帧、头尾各 5 帧停留（150ms/帧 ≈0.8s），超宽才多帧
        assertEquals(listOf(0), StationNameTicker.frameOffsets(100f, 200f))
        val frames = StationNameTicker.frameOffsets(300f, 200f) // 需左移 100px
        assertEquals(5 + 50 + 5, frames.size)
        assertEquals(List(5) { 0 }, frames.take(5))
        assertEquals(List(5) { 100 }, frames.takeLast(5))
        assertEquals(2, frames[5])
        assertEquals(100, frames[54])
        assertTrue(frames.zipWithNext().all { (a, b) -> b >= a })
    }
}
