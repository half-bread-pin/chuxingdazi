package com.visualzyzy.chuxingdazi.data.navi

import com.visualzyzy.chuxingdazi.data.navi.NavPermissionPreflight.Action
import com.visualzyzy.chuxingdazi.data.navi.NavPermissionPreflight.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 导航定位权限判定的状态矩阵。
 *
 * 这组用例是纯 JVM 用例（无 Robolectric）：判定层必须能在没有 Android 运行时的环境里跑通，
 * 以此保证它没有被 UI 或平台类型污染，将来 AppFunction 侧也能直接复用。
 */
class NavPermissionPreflightTest {

    private fun state(
        fine: Boolean,
        coarse: Boolean,
        rationale: Boolean,
        asked: Boolean,
    ) = State(
        fineGranted = fine,
        coarseGranted = coarse,
        shouldShowRationale = rationale,
        hasRequestedBefore = asked,
    )

    // ---- 已授权 ----

    @Test
    fun fineGranted_proceeds() {
        val decision = NavPermissionPreflight.evaluate(state(fine = true, coarse = true, rationale = false, asked = true))
        assertEquals(Action.PROCEED, decision.action)
        assertTrue(decision.missingPermissions.isEmpty())
        assertTrue(decision.requestPermissions.isEmpty())
        assertFalse(decision.requiresPermission)
        assertFalse(decision.needsSettingsEntry)
    }

    @Test
    fun grantedWinsOverEveryOtherFlag() {
        // 已授权时其余状态（理论上矛盾）都不得改变结论
        val decision = NavPermissionPreflight.evaluate(state(fine = true, coarse = false, rationale = true, asked = false))
        assertEquals(Action.PROCEED, decision.action)
        assertTrue(decision.requestPermissions.isEmpty())
    }

    // ---- 首次：直接申请 ----

    @Test
    fun firstTime_requestsDirectly() {
        val decision = NavPermissionPreflight.evaluate(state(fine = false, coarse = false, rationale = false, asked = false))
        assertEquals(Action.REQUEST, decision.action)
        assertEquals(listOf(NavPermissionPreflight.PERMISSION_FINE_LOCATION), decision.missingPermissions)
        assertTrue(decision.requiresPermission)
        assertFalse(decision.needsSettingsEntry)
    }

    @Test
    fun firstTime_coarseGrantedFineMissing_stillRequestsFine() {
        val decision = NavPermissionPreflight.evaluate(state(fine = false, coarse = true, rationale = false, asked = false))
        assertEquals("只有粗定位不足以导航，必须继续申请精确位置", Action.REQUEST, decision.action)
        assertTrue(decision.state.coarseOnlyWithoutFine)
        assertEquals(listOf(NavPermissionPreflight.PERMISSION_FINE_LOCATION), decision.missingPermissions)
    }

    // ---- 拒绝过一次（rationale=true）：先解释再申请 ----

    @Test
    fun deniedOnce_showsRationaleThenRequests() {
        val decision = NavPermissionPreflight.evaluate(state(fine = false, coarse = false, rationale = true, asked = true))
        assertEquals(Action.SHOW_RATIONALE_THEN_REQUEST, decision.action)
        assertEquals(listOf(NavPermissionPreflight.PERMISSION_FINE_LOCATION), decision.missingPermissions)
        assertFalse(decision.needsSettingsEntry)
    }

    @Test
    fun deniedOnce_coarseGrantedFineMissing_showsRationaleThenRequests() {
        val decision = NavPermissionPreflight.evaluate(state(fine = false, coarse = true, rationale = true, asked = true))
        assertEquals(Action.SHOW_RATIONALE_THEN_REQUEST, decision.action)
        assertEquals(listOf(NavPermissionPreflight.PERMISSION_FINE_LOCATION), decision.missingPermissions)
    }

    @Test
    fun rationaleWinsOverLocalMemory() {
        // 本地会话没记过"问过"，但系统说仍可弹框（例如设置里撤销过）→ 解释后申请，不当成永久拒绝
        val decision = NavPermissionPreflight.evaluate(state(fine = false, coarse = false, rationale = true, asked = false))
        assertEquals(Action.SHOW_RATIONALE_THEN_REQUEST, decision.action)
    }

    // ---- 不再询问（rationale=false 且问过）：只给说明与去设置 ----

    @Test
    fun neverAskAgain_showsDeniedExplanation() {
        val decision = NavPermissionPreflight.evaluate(state(fine = false, coarse = false, rationale = false, asked = true))
        assertEquals(Action.SHOW_DENIED_EXPLANATION, decision.action)
        assertTrue(decision.needsSettingsEntry)
        assertEquals(listOf(NavPermissionPreflight.PERMISSION_FINE_LOCATION), decision.missingPermissions)
    }

    @Test
    fun neverAskAgain_coarseGrantedFineMissing_showsDeniedExplanation() {
        val decision = NavPermissionPreflight.evaluate(state(fine = false, coarse = true, rationale = false, asked = true))
        assertEquals(Action.SHOW_DENIED_EXPLANATION, decision.action)
        assertTrue(decision.needsSettingsEntry)
    }

    @Test
    fun requestDeniedWithoutRationale_goesToSettings() {
        // 系统弹框结果回调里的典型状态：刚问过、仍无精确位置、系统不再弹框
        val decision = NavPermissionPreflight.evaluate(fineGranted = false, coarseGranted = false, shouldShowRationale = false, hasRequestedBefore = true)
        assertEquals(Action.SHOW_DENIED_EXPLANATION, decision.action)
    }

    // ---- 申请集合与契约对齐 ----

    @Test
    fun requestListCarriesBothFineAndCoarse() {
        val decision = NavPermissionPreflight.evaluate(state(fine = false, coarse = false, rationale = false, asked = false))
        assertEquals(
            listOf(
                NavPermissionPreflight.PERMISSION_FINE_LOCATION,
                NavPermissionPreflight.PERMISSION_COARSE_LOCATION,
            ),
            decision.requestPermissions,
        )
    }

    @Test
    fun requiredPermissionsExcludeCoarseAndNotifications() {
        assertEquals(listOf("android.permission.ACCESS_FINE_LOCATION"), NavPermissionPreflight.REQUIRED_PERMISSIONS)
        assertFalse(NavPermissionPreflight.REQUIRED_PERMISSIONS.contains(NavPermissionPreflight.PERMISSION_COARSE_LOCATION))
        // 导航不依赖通知，通知权限不得进入阻塞集合（否则会拦住本来可用的用户）
        assertFalse(
            NavPermissionPreflight.REQUIRED_PERMISSIONS.any { it.contains("POST_NOTIFICATIONS") },
        )
        assertFalse(
            NavPermissionPreflight.REQUESTED_PERMISSIONS.any { it.contains("POST_NOTIFICATIONS") },
        )
    }

    @Test
    fun permissionStringsMatchPlatformContract() {
        assertEquals("android.permission.ACCESS_FINE_LOCATION", NavPermissionPreflight.PERMISSION_FINE_LOCATION)
        assertEquals("android.permission.ACCESS_COARSE_LOCATION", NavPermissionPreflight.PERMISSION_COARSE_LOCATION)
    }

    @Test
    fun requiresPermissionMirrorsAction() {
        val proceed = NavPermissionPreflight.evaluate(state(fine = true, coarse = true, rationale = false, asked = false))
        assertFalse(proceed.requiresPermission)
        listOf(
            state(fine = false, coarse = false, rationale = false, asked = false),
            state(fine = false, coarse = false, rationale = true, asked = true),
            state(fine = false, coarse = true, rationale = false, asked = true),
        ).forEach { s ->
            assertTrue(NavPermissionPreflight.evaluate(s).requiresPermission)
        }
    }
}
