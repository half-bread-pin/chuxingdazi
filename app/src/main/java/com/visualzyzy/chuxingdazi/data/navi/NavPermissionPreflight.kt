package com.visualzyzy.chuxingdazi.data.navi

/**
 * 应用内导航的定位权限前置判定。
 *
 * 纯计算：输入是设备当前授权状态与系统是否还愿意弹框，输出是下一步动作与要申请的权限。
 * 不持有 Context、不发起请求、不弹框，也不引用任何 UI/Compose 类型——UI 与 AppFunction
 * 侧都调用这里取同一份结论，避免两边的权限行为分叉。
 *
 * 判定边界：
 * - 只有精确位置（GPS）能支撑导航算路与偏航判断；粗定位（基站/Wi-Fi 精度）不视为已授权，
 *   但申请时仍一并带上，让系统给出「精确/大致」的选择。
 * - 通知权限不参与判定：导航过程不依赖通知，把它算进门槛会拦住本来可用的用户。
 */
object NavPermissionPreflight {

    const val PERMISSION_FINE_LOCATION = "android.permission.ACCESS_FINE_LOCATION"
    const val PERMISSION_COARSE_LOCATION = "android.permission.ACCESS_COARSE_LOCATION"

    /** 真正阻塞导航的权限，用于对外报告「缺哪些」。 */
    val REQUIRED_PERMISSIONS: List<String> = listOf(PERMISSION_FINE_LOCATION)

    /** 向系统申请时提交的权限集合：精确缺失时同时带上粗定位，让系统给二选一。 */
    val REQUESTED_PERMISSIONS: List<String> =
        listOf(PERMISSION_FINE_LOCATION, PERMISSION_COARSE_LOCATION)

    /** 判定结果对应的下一步动作。 */
    enum class Action {
        /** 权限齐备，直接继续。 */
        PROCEED,

        /** 直接申请：首次询问，或权限被系统重置后重新询问。 */
        REQUEST,

        /** 用户拒绝过但系统仍愿意弹框：先解释用途，再申请。 */
        SHOW_RATIONALE_THEN_REQUEST,

        /** 系统不再弹框（用户选了「不再询问」或已永久拒绝）：只给说明与「去设置」入口。 */
        SHOW_DENIED_EXPLANATION,
    }

    /**
     * 判定所需的设备状态。
     *
     * @param fineGranted 精确位置是否已授权
     * @param coarseGranted 粗定位是否已授权（不满足导航，仅影响申请时系统的选项形态）
     * @param shouldShowRationale 系统是否仍愿意就精确位置弹框（`shouldShowRequestPermissionRationale`）
     * @param hasRequestedBefore 是否已经申请过一次（`shouldShowRationale=false` 时用来区分
     *   「从未问过」与「不再询问」）
     */
    data class State(
        val fineGranted: Boolean,
        val coarseGranted: Boolean,
        val shouldShowRationale: Boolean,
        val hasRequestedBefore: Boolean,
    ) {
        /** 只有粗定位、没有精确位置：仍需申请精确权限。 */
        val coarseOnlyWithoutFine: Boolean get() = coarseGranted && !fineGranted
    }

    /**
     * 判定结论。
     *
     * @param missingPermissions 阻塞导航的权限；[Action.PROCEED] 时为空
     * @param requestPermissions 本次应向系统申请的权限；[Action.PROCEED] 时为空
     * @param state 结论所依据的设备状态，供调用方记录与二次说明
     */
    data class Decision(
        val action: Action,
        val missingPermissions: List<String>,
        val requestPermissions: List<String>,
        val state: State,
    ) {
        /** 是否还需用户先解决权限；AppFunction 侧据此返回 REQUIRES_PERMISSION。 */
        val requiresPermission: Boolean get() = action != Action.PROCEED

        /** 系统不会再弹框，只能引导用户去系统设置。 */
        val needsSettingsEntry: Boolean get() = action == Action.SHOW_DENIED_EXPLANATION
    }

    fun evaluate(state: State): Decision {
        if (state.fineGranted) {
            return Decision(Action.PROCEED, emptyList(), emptyList(), state)
        }
        val action = when {
            // 系统仍愿意弹框：先解释再申请。优先于本地记忆——刚问过也可能因为
            // 用户在系统设置里改过权限而重新出现 rationale。
            state.shouldShowRationale -> Action.SHOW_RATIONALE_THEN_REQUEST
            // 不再弹框且此前确实问过：只能给说明与设置入口。
            state.hasRequestedBefore -> Action.SHOW_DENIED_EXPLANATION
            // 从未问过且系统愿意弹框：直接申请。
            else -> Action.REQUEST
        }
        return Decision(action, REQUIRED_PERMISSIONS, REQUESTED_PERMISSIONS, state)
    }

    fun evaluate(
        fineGranted: Boolean,
        coarseGranted: Boolean,
        shouldShowRationale: Boolean,
        hasRequestedBefore: Boolean,
    ): Decision = evaluate(
        State(
            fineGranted = fineGranted,
            coarseGranted = coarseGranted,
            shouldShowRationale = shouldShowRationale,
            hasRequestedBefore = hasRequestedBefore,
        ),
    )
}
