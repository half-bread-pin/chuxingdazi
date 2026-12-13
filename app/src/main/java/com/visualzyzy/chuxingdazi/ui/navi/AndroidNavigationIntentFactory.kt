package com.visualzyzy.chuxingdazi.ui.navi

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.visualzyzy.chuxingdazi.data.appfunctions.route.NavigationIntentFactory
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 生产实现：显式组件 + `FLAG_IMMUTABLE` + 与交接一一对应的 requestCode。
 *
 * - 交接入口带 `EXTRA_HANDOFF_ID`，requestCode 由交接存储分配：同一区段内单调递增，
 *   达到 `Int.MAX_VALUE` 后换随机新起点并避开仍保留的 entries/tombstones 请求码；
 *   旧 PendingIntent 因 requestCode 不同，不会命中新交接；
 * - 授权入口只带 action，不带任何可被改写的数据；
 * - `FLAG_UPDATE_CURRENT` 只用于同 requestCode 的重建，不改变「一个交接一个码」的约束。
 */
@Singleton
class AndroidNavigationIntentFactory @Inject constructor(
    @ApplicationContext private val context: Context,
) : NavigationIntentFactory {

    override fun handoffIntent(handoffId: String, requestCode: Int): PendingIntent =
        PendingIntent.getActivity(
            context,
            requestCode,
            Intent(context, AppFunctionHandoffActivity::class.java)
                .setAction(AppFunctionHandoffActivity.ACTION_HANDOFF)
                .putExtra(AppFunctionHandoffActivity.EXTRA_HANDOFF_ID, handoffId)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    override fun permissionIntent(): PendingIntent =
        PendingIntent.getActivity(
            context,
            AppFunctionHandoffActivity.REQUEST_CODE_PERMISSION_ENTRY,
            Intent(context, AppFunctionHandoffActivity::class.java)
                .setAction(AppFunctionHandoffActivity.ACTION_PERMISSION)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
}
