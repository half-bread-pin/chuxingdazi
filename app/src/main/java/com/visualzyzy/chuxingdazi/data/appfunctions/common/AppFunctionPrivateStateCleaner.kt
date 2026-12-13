package com.visualzyzy.chuxingdazi.data.appfunctions.common

/**
 * 「清空数据」需要一并清掉的 AppFunctions 私有文件。
 *
 * 备份层只依赖本接口，避免直接依赖路线/导航包。实现由 DI 组合 `RoutePlanStore` 与
 * `NavigationHandoffRepository`；两个 `clear()` 都走各自 store 的写互斥，与在途写入串行。
 *
 * 调用顺序由 `BackupManager.clearAll` 决定：先作废交接（与确认 token 一起），数据库清空后
 * 再清路线方案。任一步失败都不会留下「仍可用的导航/确认凭证 + 已无业务数据」的组合。
 */
interface AppFunctionPrivateStateCleaner {

    /** 作废全部导航交接与墓碑。数据库清空之前调用。 */
    suspend fun clearHandoffs()

    /** 删除全部已落盘的路线方案（含完整坐标几何）。数据库清空之后调用。 */
    suspend fun clearRoutePlans()
}
