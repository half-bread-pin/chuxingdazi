package com.visualzyzy.chuxingdazi.appfunctions

import android.app.PendingIntent
import androidx.annotation.RequiresApi
import androidx.appfunctions.AppFunctionDeclaration
import androidx.appfunctions.AppFunctionDeniedException
import androidx.appfunctions.AppFunctionDisabledException
import androidx.appfunctions.AppFunctionInstruction
import androidx.appfunctions.AppFunctionService
import androidx.appfunctions.AppFunctionServiceEntryPoint
import com.visualzyzy.chuxingdazi.data.appfunctions.common.AppFunctionFailure
import com.visualzyzy.chuxingdazi.data.appfunctions.domain.BackupAppOperations
import com.visualzyzy.chuxingdazi.data.appfunctions.domain.CategoryAppOperations
import com.visualzyzy.chuxingdazi.data.appfunctions.domain.DeleteAppOperations
import com.visualzyzy.chuxingdazi.data.appfunctions.domain.ListAppOperations
import com.visualzyzy.chuxingdazi.data.appfunctions.domain.PlaceAppOperations
import com.visualzyzy.chuxingdazi.data.appfunctions.domain.TripAppOperations
import com.visualzyzy.chuxingdazi.data.appfunctions.domain.toCategorySummary
import com.visualzyzy.chuxingdazi.data.appfunctions.route.NavigationAppOperations
import com.visualzyzy.chuxingdazi.data.appfunctions.route.RouteAppOperations
import com.visualzyzy.chuxingdazi.data.appfunctions.model.AddPackingItemParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.AddPackingItemResult
import com.visualzyzy.chuxingdazi.data.appfunctions.model.AddPlaceParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.AddPlaceResult
import com.visualzyzy.chuxingdazi.data.appfunctions.model.AddPlacesToTripParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.AddPlacesToTripResult
import com.visualzyzy.chuxingdazi.data.appfunctions.model.CancelScheduleSegmentParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.CancelScheduleSegmentResult
import com.visualzyzy.chuxingdazi.data.appfunctions.model.CategorySummary
import com.visualzyzy.chuxingdazi.data.appfunctions.model.CreateCategoryParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.CreateCategoryResult
import com.visualzyzy.chuxingdazi.data.appfunctions.model.CreateListParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.CreateListResult
import com.visualzyzy.chuxingdazi.data.appfunctions.model.CreateTripParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.CreateTripResult
import com.visualzyzy.chuxingdazi.data.appfunctions.model.DeleteCategoryParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.DeleteCategoryResult
import com.visualzyzy.chuxingdazi.data.appfunctions.model.DeleteListParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.DeleteListResult
import com.visualzyzy.chuxingdazi.data.appfunctions.model.DeletePackingItemParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.DeletePackingItemResult
import com.visualzyzy.chuxingdazi.data.appfunctions.model.DeletePlaceParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.DeletePlaceResult
import com.visualzyzy.chuxingdazi.data.appfunctions.model.DeleteTripParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.DeleteTripResult
import com.visualzyzy.chuxingdazi.data.appfunctions.model.ExportBackupResult
import com.visualzyzy.chuxingdazi.data.appfunctions.model.GetListsParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.GetPackingItemsParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.GetPlaceDetailsParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.GetPlacesParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.GetTripDetailsParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.GetTripsParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.ListPage
import com.visualzyzy.chuxingdazi.data.appfunctions.model.OpenNavigationEntryParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.PackingPage
import com.visualzyzy.chuxingdazi.data.appfunctions.model.PlaceDetails
import com.visualzyzy.chuxingdazi.data.appfunctions.model.PlaceListRelationParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.PlaceListRelationResult
import com.visualzyzy.chuxingdazi.data.appfunctions.model.PlacePage
import com.visualzyzy.chuxingdazi.data.appfunctions.model.PlanRouteParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.PrepareNavigationParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.PrepareNavigationResult
import com.visualzyzy.chuxingdazi.data.appfunctions.model.RemovePlaceFromTripParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.RemovePlaceFromTripResult
import com.visualzyzy.chuxingdazi.data.appfunctions.model.UpdateListParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.UpdateListResult
import com.visualzyzy.chuxingdazi.data.appfunctions.model.RescheduleSegmentParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.RescheduleSegmentResult
import com.visualzyzy.chuxingdazi.data.appfunctions.model.ReverseGeocodeParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.ReverseGeocodeResult
import com.visualzyzy.chuxingdazi.data.appfunctions.model.RoutePlanResult
import com.visualzyzy.chuxingdazi.data.appfunctions.model.ScheduleSegmentParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.ScheduleSegmentResult
import com.visualzyzy.chuxingdazi.data.appfunctions.model.SearchPlacesParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.SearchPlacesResult
import com.visualzyzy.chuxingdazi.data.appfunctions.model.SetPackingItemDoneParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.SetPackingItemDoneResult
import com.visualzyzy.chuxingdazi.data.appfunctions.model.TripDetails
import com.visualzyzy.chuxingdazi.data.appfunctions.model.TripPage
import com.visualzyzy.chuxingdazi.data.appfunctions.model.UpdateCategoryParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.UpdateCategoryResult
import com.visualzyzy.chuxingdazi.data.appfunctions.model.UpdatePlaceParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.UpdatePlaceResult
import com.visualzyzy.chuxingdazi.data.appfunctions.model.UpdateTripParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.UpdateTripResult
import com.visualzyzy.chuxingdazi.data.db.dao.CategoryCountRow
import com.visualzyzy.chuxingdazi.data.repo.CategoryRepository
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CancellationException

/**
 * 应用对系统智能体暴露的函数入口。
 *
 * 抽象基类只承载函数声明、注解契约、参数/返回适配和官方异常映射；真实业务读写全部走
 * 应用服务与既有 Repository。对外文案由 [AppFunctionInstruction] 注解承载，KDoc 只记录
 * 开发者视角的代码逻辑。KSP 依据 [AppFunctionServiceEntryPoint] 在本包生成同名具体
 * Service（继承 Hilt 生成基类以获得注入），并把函数元数据写进 assets XML。
 *
 * 每个函数的固定顺序：隐私门 → AI 控制门 → 参数校验 → 业务执行。两道入口门必须早于
 * 参数校验，避免向未授权调用方泄露「参数哪里错了」。
 */
@RequiresApi(36)
@AndroidEntryPoint
@AppFunctionServiceEntryPoint(
    serviceName = "ChuxingAppFunctionService",
    appFunctionXmlFileName = "chuxing_app_function_service",
)
abstract class BaseChuxingAppFunctionService : AppFunctionService() {

    @Inject
    lateinit var categoryRepository: CategoryRepository

    @Inject
    lateinit var listAppOperations: ListAppOperations

    @Inject
    lateinit var categoryAppOperations: CategoryAppOperations

    @Inject
    lateinit var deleteAppOperations: DeleteAppOperations

    @Inject
    lateinit var backupAppOperations: BackupAppOperations

    @Inject
    lateinit var placeAppOperations: PlaceAppOperations

    @Inject
    lateinit var tripAppOperations: TripAppOperations

    @Inject
    lateinit var routeAppOperations: RouteAppOperations

    @Inject
    lateinit var navigationAppOperations: NavigationAppOperations

    /**
     * 通过入口门后经 [loadCategorySummaries] 在同一读事务内取分类与点位数并映射为摘要；
     * 读取或映射失败统一收敛为内部错误。
     *
     * @throws AppFunctionDeniedException 用户未同意隐私政策
     * @throws AppFunctionDisabledException 应用「设置 → AI 控制」未开启时拒绝调用
     * @throws AppFunctionAppUnknownException 分类读取或字段模板解析失败等意外失败
     */
    @AppFunctionInstruction("返回全部分类的只读摘要（id/名称/图标/颜色/字段模板/点位数/版本）。写前先取分类 id、updatedAt、fields[].key；无分类返回空列表，失败明确报错。")
    @AppFunctionDeclaration(isDescribedByKDoc = false)
    suspend fun getCategories(): @AppFunctionInstruction("分类摘要列表") List<CategorySummary> =
        AppFunctionErrorMapper.translate {
            AppFunctionEntryGuards.requireGates(this)
            // 分类与点位数由一条 SQL 在同一读事务内取回。
            loadCategorySummaries { categoryRepository.getAllWithPlaceCount() }
        }

    /**
     * 通过入口门后委托 [CategoryAppOperations.createCategory] 校验并写入分类；
     * requestId 幂等、重名判重与字段模板校验由运营层处理，错误经官方异常映射返回。
     *
     * @throws AppFunctionDeniedException 用户未同意隐私政策
     * @throws AppFunctionDisabledException 应用「设置 → AI 控制」未开启时拒绝调用
     * @throws AppFunctionInvalidArgumentException requestId/名称/颜色/图标/字段非法或复用于不同参数；重名抛 AppFunctionElementAlreadyExistsException
     */
    @AppFunctionInstruction("新建自定义分类，不需确认；名称全局唯一，重名报已存在，超40汉字宽截断回nameTruncated=true。\n名称按汉字宽计（半角0.5/全角1/emoji2）；必带requestId；color必填#RRGGBB，iconKey省略用other_point或取IconCatalog.all；fields 按 CategoryFieldInput 校验。")
    @AppFunctionDeclaration(isDescribedByKDoc = false)
    suspend fun createCategory(
        @AppFunctionInstruction("iconKey/fields 可省略：iconKey 省略=other_point，fields 省略=空模板；fields.type 取 TEXT/NUMBER/MONEY/TIME_RANGE/DATETIME/TEL/URL/LONG_TEXT/BUSINESS_HOURS 九种枚举；key 须匹配 ^[a-z][a-z0-9_]{0,31}\$、label/placeholder ≤40 汉字宽；其余按 CategoryFieldInput 校验") params: CreateCategoryParams,
    ): @AppFunctionInstruction("分类摘要与名称截断标记") CreateCategoryResult =
        AppFunctionErrorMapper.translate {
            AppFunctionEntryGuards.requireGates(this)
            categoryAppOperations.createCategory(params)
        }

    /**
     * 通过入口门后委托 [CategoryAppOperations.updateCategory]；展示字段直接更新，
     * 字段模板变更经 ConfirmationStore 两阶段确认后整体替换。
     *
     * @throws AppFunctionDeniedException 用户未同意隐私政策
     * @throws AppFunctionDisabledException 应用「设置 → AI 控制」未开启时拒绝调用
     * @throws AppFunctionInvalidArgumentException categoryId/expectedUpdatedAt/名称/颜色/图标/字段非法
     */
    @AppFunctionInstruction("改分类名称/图标/颜色/字段模板；只改名称/图标/颜色直接 APPLIED。\n改 fields（含空列表=清空模板）将整体替换，分两步进行：首次不带 confirmationToken 只返 REQUIRES_CONFIRMATION 与影响（不写库），取得用户同意后带同参 token 重试（2 分钟一次性，变动返 CONFLICT）；保留旧字段值须回传 getCategories 的 key。")
    @AppFunctionDeclaration(isDescribedByKDoc = false)
    suspend fun updateCategory(
        @AppFunctionInstruction("name/iconKey/color/fields 可省略（省略=不改）；confirmationToken 仅 fields 确认阶段传") params: UpdateCategoryParams,
    ): @AppFunctionInstruction("状态信封与分类摘要") UpdateCategoryResult =
        AppFunctionErrorMapper.translate {
            AppFunctionEntryGuards.requireGates(this)
            categoryAppOperations.updateCategory(params)
        }

    /**
     * 分页读取全部清单：两道入口门通过后调用 [ListAppOperations.getLists]，
     * 分页参数由运营层归一并校验；读取异常由错误映射层转成官方异常。
     *
     * @throws AppFunctionDeniedException 用户未同意隐私政策
     * @throws AppFunctionDisabledException 应用「设置 → AI 控制」未开启时拒绝调用
     * @throws AppFunctionInvalidArgumentException offset 为负或 limit 为负；limit 大于 200 抛 AppFunctionLimitExceededException
     */
    @AppFunctionInstruction("分页返回全部清单及当前点位数（按显示顺序）。只读，不需 Key/定位；total 为全量；hasMore=false 到末页；失败明确报错，不以空列表冒充。")
    @AppFunctionDeclaration(isDescribedByKDoc = false)
    suspend fun getLists(
        @AppFunctionInstruction("offset 省略=0；limit 省略或 0=50，1..200") params: GetListsParams,
    ): @AppFunctionInstruction("当前页、总数与分页参数") ListPage =
        AppFunctionErrorMapper.translate {
            AppFunctionEntryGuards.requireGates(this)
            listAppOperations.getLists(params.offset, params.limit)
        }

    /**
     * 通过入口门后委托 [ListAppOperations.createList]；
     * requestId 幂等、重名判重与名称截断由运营层处理，错误经官方异常映射返回。
     *
     * @throws AppFunctionDeniedException 用户未同意隐私政策
     * @throws AppFunctionDisabledException 应用「设置 → AI 控制」未开启时拒绝调用
     * @throws AppFunctionInvalidArgumentException requestId/名称/颜色非法或复用于不同参数；重名抛 AppFunctionElementAlreadyExistsException
     */
    @AppFunctionInstruction("新建清单，名称全局唯一，重名报已存在、排最前；超 40 汉字宽截断回 nameTruncated=true。\n可选 #RRGGBB 颜色，省略默认灰；必须带 requestId；失败明确报错。")
    @AppFunctionDeclaration(isDescribedByKDoc = false)
    suspend fun createList(
        @AppFunctionInstruction("colorHex 可省略=默认灰；无其它可省略字段") params: CreateListParams,
    ): @AppFunctionInstruction("清单摘要与截断标记") CreateListResult =
        AppFunctionErrorMapper.translate {
            AppFunctionEntryGuards.requireGates(this)
            listAppOperations.createList(params)
        }

    /**
     * 通过入口门后委托 [ListAppOperations.updateList] 以 expectedUpdatedAt 做乐观并发校验；
     * 重名拒绝与无变化不推版本由运营层处理，错误经官方异常映射返回。
     *
     * @throws AppFunctionDeniedException 用户未同意隐私政策
     * @throws AppFunctionDisabledException 应用「设置 → AI 控制」未开启时拒绝调用
     * @throws AppFunctionInvalidArgumentException listId/expectedUpdatedAt/名称/颜色非法；重名抛 AppFunctionElementAlreadyExistsException
     */
    @AppFunctionInstruction("修改清单：只改名称/颜色直接执行，省略=不改；须带 getLists 的 updatedAt 作 expectedUpdatedAt，版本不符返 CONFLICT 不写库。\n重名拒绝；无变化不推版本；名称超 40 汉字宽截断回 nameTruncated=true。")
    @AppFunctionDeclaration(isDescribedByKDoc = false)
    suspend fun updateList(
        @AppFunctionInstruction("name/colorHex 可省略（省略=不改）；name 超 40 汉字宽截断，colorHex 须 #RRGGBB，空串/空白=默认灰") params: UpdateListParams,
    ): @AppFunctionInstruction("状态信封与清单摘要（status 为 APPLIED/CONFLICT）") UpdateListResult =
        AppFunctionErrorMapper.translate {
            AppFunctionEntryGuards.requireGates(this)
            listAppOperations.updateList(params)
        }

    /**
     * 通过入口门后委托 [ListAppOperations.addPlaceToList] 建立清单与点位关系，
     * 幂等返回关系状态与当前点位数。
     *
     * @throws AppFunctionDeniedException 用户未同意隐私政策
     * @throws AppFunctionDisabledException 应用「设置 → AI 控制」未开启时拒绝调用
     * @throws AppFunctionInvalidArgumentException 任一 id 为空或清单/点位不存在
     */
    @AppFunctionInstruction("把已有点位加入清单：只建关系，不改点位、不删数据，可逆免确认。\n清单与点位须存在；已在清单返 ALREADY_PRESENT，重复安全；status 仅 ADDED/ALREADY_PRESENT，失败报错不写库。")
    @AppFunctionDeclaration(isDescribedByKDoc = false)
    suspend fun addPlaceToList(
        @AppFunctionInstruction("无可省略字段") params: PlaceListRelationParams,
    ): @AppFunctionInstruction("关系状态与当前点位数") PlaceListRelationResult =
        AppFunctionErrorMapper.translate {
            AppFunctionEntryGuards.requireGates(this)
            listAppOperations.addPlaceToList(params)
        }

    /**
     * 通过入口门后委托 [ListAppOperations.removePlaceFromList] 断开清单与点位关系，
     * 幂等返回关系状态与当前点位数。
     *
     * @throws AppFunctionDeniedException 用户未同意隐私政策
     * @throws AppFunctionDisabledException 应用「设置 → AI 控制」未开启时拒绝调用
     * @throws AppFunctionInvalidArgumentException 任一 id 为空或清单/点位不存在
     */
    @AppFunctionInstruction("把点位从清单移除：只断关联，不删点位、不影响行程安排，可逆免确认。\n清单与点位须存在；关系本不存在返 ALREADY_ABSENT，重复安全；status 仅 REMOVED/ALREADY_ABSENT，失败报错不写库。")
    @AppFunctionDeclaration(isDescribedByKDoc = false)
    suspend fun removePlaceFromList(
        @AppFunctionInstruction("无可省略字段") params: PlaceListRelationParams,
    ): @AppFunctionInstruction("关系状态与当前点位数") PlaceListRelationResult =
        AppFunctionErrorMapper.translate {
            AppFunctionEntryGuards.requireGates(this)
            listAppOperations.removePlaceFromList(params)
        }

    /**
     * 通过入口门后委托 [DeleteAppOperations.deleteList]；两阶段确认与清单/关联删除由运营层处理，
     * 错误经官方异常映射返回。
     *
     * @throws AppFunctionDeniedException 用户未同意隐私政策
     * @throws AppFunctionDisabledException 应用「设置 → AI 控制」未开启时拒绝调用
     * @throws AppFunctionInvalidArgumentException listId/expectedUpdatedAt 非法或清单不存在
     */
    @AppFunctionInstruction("危险操作，不可撤回：删除清单及全部点位关联（点位保留，不影响行程/安排，不推版本）。\n总是两阶段：首次不带 confirmationToken 只返 REQUIRES_CONFIRMATION 与将删关联数（不写库），取得用户同意后带 token 重试（2 分钟一次性，变动返 CONFLICT）；删后再调报不存在。")
    @AppFunctionDeclaration(isDescribedByKDoc = false)
    suspend fun deleteList(
        @AppFunctionInstruction("confirmationToken 首次可省略（省略=只预览不写库），确认阶段必带") params: DeleteListParams,
    ): @AppFunctionInstruction("状态信封、名称、版本与计数") DeleteListResult =
        AppFunctionErrorMapper.translate {
            AppFunctionEntryGuards.requireGates(this)
            deleteAppOperations.deleteList(params)
        }

    /**
     * 通过入口门后委托 [DeleteAppOperations.deleteCategory]；内置分类拒绝、占用检查与两阶段确认
     * 由运营层处理。
     *
     * @throws AppFunctionDeniedException 用户未同意隐私政策
     * @throws AppFunctionDisabledException 应用「设置 → AI 控制」未开启时拒绝调用
     * @throws AppFunctionInvalidArgumentException categoryId/expectedUpdatedAt 非法；内置分类抛 AppFunctionNotSupportedException
     */
    @AppFunctionInstruction("危险操作，不可撤回：删除自定义分类（不删点位）；内置拒绝；有点位占用返 status=IN_USE 与使用数、不签 token。\n可删时两阶段：首次不带 confirmationToken 只返 REQUIRES_CONFIRMATION（不写库），取得用户同意后带 token 重试（2 分钟一次性，变动返 CONFLICT/IN_USE）；版本来自 getCategories 的 updatedAt。")
    @AppFunctionDeclaration(isDescribedByKDoc = false)
    suspend fun deleteCategory(
        @AppFunctionInstruction("confirmationToken 首次可省略（省略=只预览不写库），确认阶段必带") params: DeleteCategoryParams,
    ): @AppFunctionInstruction("状态信封、名称、版本与占用数") DeleteCategoryResult =
        AppFunctionErrorMapper.translate {
            AppFunctionEntryGuards.requireGates(this)
            deleteAppOperations.deleteCategory(params)
        }

    /**
     * 导出入口：两道入口门通过后调用 [BackupAppOperations.exportBackup] 写公共 Download，
     * 导出目录写入失败等由错误映射层转成官方异常。
     *
     * @throws AppFunctionDeniedException 用户未同意隐私政策
     * @throws AppFunctionDisabledException 应用「设置 → AI 控制」未开启时拒绝调用
     * @throws AppFunctionAppUnknownException 无法写入下载目录等导出失败
     */
    @AppFunctionInstruction("将本地全部业务数据一次性导出为明文 JSON 到公共 Download 目录，返回展示路径、文件名、点位数与导出时刻。\n只读不改数据，不需 Key/定位，每次生成带秒级时间戳新文件；免确认、文件不加密，可能被其他应用读取；失败明确报错，导出后原数据不变。")
    @AppFunctionDeclaration(isDescribedByKDoc = false)
    suspend fun exportBackup(): @AppFunctionInstruction("导出路径、文件名、点位数与导出时刻") ExportBackupResult =
        AppFunctionErrorMapper.translate {
            AppFunctionEntryGuards.requireGates(this)
            backupAppOperations.exportBackup()
        }

    /**
     * 通过入口门与 [AppFunctionEntryGuards.requireSdkKey] 后委托 [PlaceAppOperations.searchPlaces]
     * 调用地图 SDK 搜索，只读不入库。
     *
     * @throws AppFunctionDeniedException 用户未同意隐私政策
     * @throws AppFunctionDisabledException 应用「设置 → AI 控制」未开启时拒绝调用
     * @throws AppFunctionPermissionRequiredException 尚未配置腾讯地图 Key；参数或 limit 非法抛 AppFunctionInvalidArgumentException / AppFunctionLimitExceededException
     */
    @AppFunctionInstruction("关键词搜索地点，只搜不入库；返回名称/地址/城区/POI 标识与 GCJ02 坐标。需腾讯地图 Key；仅 selectable=true 候选可用于 addPlace；失败明确报错，不以空列表冒充。")
    @AppFunctionDeclaration(isDescribedByKDoc = false)
    suspend fun searchPlaces(
        @AppFunctionInstruction("city 可省略=全国；limit 可省略或 0=20，1..20") params: SearchPlacesParams,
    ): @AppFunctionInstruction("候选列表、候选总数与截断标记") SearchPlacesResult =
        AppFunctionErrorMapper.translate {
            AppFunctionEntryGuards.requireGates(this)
            AppFunctionEntryGuards.requireSdkKey(this)
            placeAppOperations.searchPlaces(params)
        }

    /**
     * 通过入口门后委托 [PlaceAppOperations.addPlace] 在单事务中校验重名/分类/清单，
     * 并写入点位与清单关系。
     *
     * @throws AppFunctionDeniedException 用户未同意隐私政策
     * @throws AppFunctionDisabledException 应用「设置 → AI 控制」未开启时拒绝调用
     * @throws AppFunctionInvalidArgumentException requestId/名称/坐标/文本非法或复用于不同参数
     */
    @AppFunctionInstruction("按 GCJ02 坐标新建点位，可加入清单，不自行搜索坐标。\n分类省略归其他，分类/清单须存在；同名且 5 米内判重失败；事务全提交或回滚。必须带 requestId；名称超 40 汉字截断回 nameTruncated=true。")
    @AppFunctionDeclaration(isDescribedByKDoc = false)
    suspend fun addPlace(
        @AppFunctionInstruction("address/categoryId/poiUid/note/listIds 可省略（categoryId 省略=其他、listIds 省略=空、其余省略=未提供）；address≤200、note≤500 汉字宽、poiUid≤128 字符") params: AddPlaceParams,
    ): @AppFunctionInstruction("点位摘要、截断标记与写入清单") AddPlaceResult =
        AppFunctionErrorMapper.translate {
            AppFunctionEntryGuards.requireGates(this)
            placeAppOperations.addPlace(params)
        }

    /**
     * 通过入口门后委托 [PlaceAppOperations.getPlaces] 按名称/清单/分类/到访过滤与分页条件
     * 查询点位摘要。
     *
     * @throws AppFunctionDeniedException 用户未同意隐私政策
     * @throws AppFunctionDisabledException 应用「设置 → AI 控制」未开启时拒绝调用
     * @throws AppFunctionInvalidArgumentException offset/limit/过滤条件非法；limit 大于 200 抛 AppFunctionLimitExceededException
     */
    @AppFunctionInstruction("分页查询点位摘要，可按名称子串/清单/分类/到访过滤，多条件取交集。\n只读不需 Key/定位；摘要不含备注、自定义字段与清单全集，详情用 getPlaceDetails；total 为过滤后总数，hasMore=false 到末页；失败明确报错。")
    @AppFunctionDeclaration(isDescribedByKDoc = false)
    suspend fun getPlaces(
        @AppFunctionInstruction("nameKeyword/listId/categoryId/visited 可省略（省略=不过滤）；offset 省略=0；limit 省略或 0=50，1..200") params: GetPlacesParams,
    ): @AppFunctionInstruction("当前页、过滤总数与分页参数") PlacePage =
        AppFunctionErrorMapper.translate {
            AppFunctionEntryGuards.requireGates(this)
            placeAppOperations.getPlaces(params)
        }

    /**
     * 通过入口门后委托 [PlaceAppOperations.getPlaceDetails] 组装点位详情、字段模板值
     * 与按范围截断的行程安排。
     *
     * @throws AppFunctionDeniedException 用户未同意隐私政策
     * @throws AppFunctionDisabledException 应用「设置 → AI 控制」未开启时拒绝调用
     * @throws AppFunctionInvalidArgumentException placeId/scheduleScope 非法或点位不存在
     */
    @AppFunctionInstruction("返回点位完整只读详情：摘要、备注、清单、字段模板值（只读文本，非可回写 JSON）及各行程安排。\nscheduleScope 仅大写标准值，省略=UPCOMING（结束≥当前，含进行中）；安排最多 200 条，超出 schedulesTruncated=true；失败明确报错。")
    @AppFunctionDeclaration(isDescribedByKDoc = false)
    suspend fun getPlaceDetails(
        @AppFunctionInstruction("scheduleScope 可省略=UPCOMING；仅大写标准值，见枚举") params: GetPlaceDetailsParams,
    ): @AppFunctionInstruction("点位详情与截断标记") PlaceDetails =
        AppFunctionErrorMapper.translate {
            AppFunctionEntryGuards.requireGates(this)
            placeAppOperations.getPlaceDetails(params)
        }

    /**
     * 通过入口门后委托 [PlaceAppOperations.updatePlace] 以 expectedUpdatedAt 做并发校验并应用
     * 可改字段，备注三态与到访时间由运营层处理。
     *
     * @throws AppFunctionDeniedException 用户未同意隐私政策
     * @throws AppFunctionDisabledException 应用「设置 → AI 控制」未开启时拒绝调用
     * @throws AppFunctionInvalidArgumentException placeId/expectedUpdatedAt/可改字段非法，或一个可改字段都没给
     */
    @AppFunctionInstruction("改点位名称/备注/分类/到访；坐标/字段值/图标/清单集合不开放。须带点位 expectedUpdatedAt（正数），版本变返 CONFLICT。\n备注用 SetFieldText 三态（缺省不改/null 清空/赋值；空对象等同清空）；首次到访记时、取消清空；名称超 40 汉字宽截断回 nameTruncated=true；备注超 500 汉字宽报 1001。")
    @AppFunctionDeclaration(isDescribedByKDoc = false)
    suspend fun updatePlace(
        @AppFunctionInstruction("name/note/categoryId/visited 可省略（至少给一个；省略=不改，note 用 SetFieldText 三态）；expectedUpdatedAt 来自 getPlaceDetails/getPlaces") params: UpdatePlaceParams,
    ): @AppFunctionInstruction("状态信封与点位详情") UpdatePlaceResult =
        AppFunctionErrorMapper.translate {
            AppFunctionEntryGuards.requireGates(this)
            placeAppOperations.updatePlace(params)
        }

    /**
     * 通过入口门后委托 [DeleteAppOperations.deletePlace]；级联清理清单关系、行程成员/安排
     * 与两阶段确认由运营层处理。
     *
     * @throws AppFunctionDeniedException 用户未同意隐私政策
     * @throws AppFunctionDisabledException 应用「设置 → AI 控制」未开启时拒绝调用
     * @throws AppFunctionInvalidArgumentException placeId/expectedUpdatedAt 非法或点位不存在
     */
    @AppFunctionInstruction("危险操作，不可撤回：永久删除点位，级联去掉全部清单关系、行程成员及关联安排，推进行程版本；清单/行程本体及其它点位保留。\n总是两阶段：首次不带 confirmationToken 只返 REQUIRES_CONFIRMATION 与影响明细（不写库），取得用户同意后带 token 重试（2 分钟一次性，变动返 CONFLICT）；删后再调报不存在。")
    @AppFunctionDeclaration(isDescribedByKDoc = false)
    suspend fun deletePlace(
        @AppFunctionInstruction("confirmationToken 首次可省略（省略=只预览不写库），确认阶段必带") params: DeletePlaceParams,
    ): @AppFunctionInstruction("状态信封、名称、版本与计数") DeletePlaceResult =
        AppFunctionErrorMapper.translate {
            AppFunctionEntryGuards.requireGates(this)
            deleteAppOperations.deletePlace(params)
        }

    /**
     * 通过入口门与 [AppFunctionEntryGuards.requireSdkKey] 后委托 [PlaceAppOperations.reverseGeocode]
     * 调用地图 SDK 逆地理编码。
     *
     * @throws AppFunctionDeniedException 用户未同意隐私政策
     * @throws AppFunctionDisabledException 应用「设置 → AI 控制」未开启时拒绝调用
     * @throws AppFunctionPermissionRequiredException 尚未配置腾讯地图 Key；坐标缺失、非有限数或越界抛 AppFunctionInvalidArgumentException
     */
    @AppFunctionInstruction("对 GCJ02 坐标逆地理，返回完整地址、语义化地址、附近 POI 名与省/市/区。需腾讯地图 Key；坐标须成对合法。失败明确报错，不把失败当无地址；省/市/区空串表示服务端未回传该级行政区。")
    @AppFunctionDeclaration(isDescribedByKDoc = false)
    suspend fun reverseGeocode(
        @AppFunctionInstruction("无可省略字段；lat、lng 须成对") params: ReverseGeocodeParams,
    ): @AppFunctionInstruction("地址、语义化地址与省市区") ReverseGeocodeResult =
        AppFunctionErrorMapper.translate {
            AppFunctionEntryGuards.requireGates(this)
            AppFunctionEntryGuards.requireSdkKey(this)
            placeAppOperations.reverseGeocode(params)
        }

    /**
     * 通过入口门后委托 [TripAppOperations.getTrips] 分页查询行程，
     * 并汇总点位数、安排段数与物资统计。
     *
     * @throws AppFunctionDeniedException 用户未同意隐私政策
     * @throws AppFunctionDisabledException 应用「设置 → AI 控制」未开启时拒绝调用
     * @throws AppFunctionInvalidArgumentException offset/limit 非法；limit 大于 200 抛 AppFunctionLimitExceededException
     */
    @AppFunctionInstruction("分页返回全部行程，附点位数、安排段数、物资完成/总数与行程聚合版本。\n未定日期行程 startDate/endDate 为 null；updatedAt 用于 expectedUpdatedAt；hasMore=false 到末页。只读，不需 Key/定位；失败明确报错。")
    @AppFunctionDeclaration(isDescribedByKDoc = false)
    suspend fun getTrips(
        @AppFunctionInstruction("offset 省略=0；limit 省略或 0=50，1..200") params: GetTripsParams,
    ): @AppFunctionInstruction("当前页、总数与分页参数") TripPage =
        AppFunctionErrorMapper.translate {
            AppFunctionEntryGuards.requireGates(this)
            tripAppOperations.getTrips(params)
        }

    /**
     * 通过入口门后委托 [TripAppOperations.createTrip] 在单事务中校验日期与初始点位
     * 并创建行程。
     *
     * @throws AppFunctionDeniedException 用户未同意隐私政策
     * @throws AppFunctionDisabledException 应用「设置 → AI 控制」未开启时拒绝调用
     * @throws AppFunctionInvalidArgumentException requestId/名称/日期非法或复用于不同参数；初始点位缺失抛 1500
     */
    @AppFunctionInstruction("新建行程，可带日期与初始点位；不自动排时间（用 scheduleSegment）。\n日期可空，给了则 startDate/endDate 都须给且结束不早于开始；初始点位去重校验存在，任一缺失整体失败；名称超 20 汉字宽截断回 nameTruncated=true。必须带 requestId。")
    @AppFunctionDeclaration(isDescribedByKDoc = false)
    suspend fun createTrip(
        @AppFunctionInstruction("startDate/endDate 可省略且须成对（省略=无日期）；initialPlaceIds 可省略=空") params: CreateTripParams,
    ): @AppFunctionInstruction("行程摘要与截断标记") CreateTripResult =
        AppFunctionErrorMapper.translate {
            AppFunctionEntryGuards.requireGates(this)
            tripAppOperations.createTrip(params)
        }

    /**
     * 通过入口门后委托 [TripAppOperations.getTripDetails] 组装行程成员、
     * 按日期分组的安排与待安排点位。
     *
     * @throws AppFunctionDeniedException 用户未同意隐私政策
     * @throws AppFunctionDisabledException 应用「设置 → AI 控制」未开启时拒绝调用
     * @throws AppFunctionInvalidArgumentException tripId 为空或行程不存在
     */
    @AppFunctionInstruction("返回行程完整只读详情：摘要、全部点位、按开始日分组的安排、待安排点位。\ndays 只含有安排的日期，按日期升序，段按开始升序；安排最多 500 段，超出 scheduleTruncated=true，scheduleTotal 为截断前总数；trip.updatedAt 与每段 updatedAt 是版本来源；日期时间按对象形态，非 ISO 字符串。")
    @AppFunctionDeclaration(isDescribedByKDoc = false)
    suspend fun getTripDetails(
        @AppFunctionInstruction("无可省略字段") params: GetTripDetailsParams,
    ): @AppFunctionInstruction("行程详情与版本") TripDetails =
        AppFunctionErrorMapper.translate {
            AppFunctionEntryGuards.requireGates(this)
            tripAppOperations.getTripDetails(params)
        }

    /**
     * 通过入口门后委托 [TripAppOperations.updateTrip] 更新名称/日期；
     * 日期变更影响安排时经 ConfirmationStore 两阶段确认后写库。
     *
     * @throws AppFunctionDeniedException 用户未同意隐私政策
     * @throws AppFunctionDisabledException 应用「设置 → AI 控制」未开启时拒绝调用
     * @throws AppFunctionInvalidArgumentException tripId/expectedUpdatedAt/name/dateRange 非法，或一个改动都没给
     */
    @AppFunctionInstruction("修改行程名称/日期；须带行程聚合版本 expectedUpdatedAt（正数）。dateRange 不传=不改，传须 start/end 都给且 end≥start，不能清空已定日期。\n改日期使安排落区间外：首次只返 REQUIRES_CONFIRMATION+受影响段数（不写库），取得用户同意后带 confirmationToken 重试；版本变返 CONFLICT，集合变返 REQUIRES_CONFIRMATION；影响 0 无需 token；相同不推版本。")
    @AppFunctionDeclaration(isDescribedByKDoc = false)
    suspend fun updateTrip(
        @AppFunctionInstruction("name/dateRange 可省略（至少给一个；省略=不改）；dateRange 须整体省略才不改日期") params: UpdateTripParams,
    ): @AppFunctionInstruction("状态信封、行程与影响数字") UpdateTripResult =
        AppFunctionErrorMapper.translate {
            AppFunctionEntryGuards.requireGates(this)
            tripAppOperations.updateTrip(params)
        }

    /**
     * 通过入口门后委托 [TripAppOperations.addPlacesToTrip] 批量建立成员关系，
     * 仅实际新增时推进行程版本。
     *
     * @throws AppFunctionDeniedException 用户未同意隐私政策
     * @throws AppFunctionDisabledException 应用「设置 → AI 控制」未开启时拒绝调用
     * @throws AppFunctionInvalidArgumentException tripId 非法；去重后超过 200 个抛 AppFunctionLimitExceededException
     */
    @AppFunctionInstruction("把已有点位批量加入行程（不排时间）。\n已在行程的计入 alreadyPresent 不报错；行程与点位须全部存在，否则整体失败；去重≤200 个。实际新增才推进行程版本，tripUpdatedAt 为落库后版本；全已存在不写库、版本不变。")
    @AppFunctionDeclaration(isDescribedByKDoc = false)
    suspend fun addPlacesToTrip(
        @AppFunctionInstruction("placeIds 可省略=空；去重后 ≤200 个，须存在") params: AddPlacesToTripParams,
    ): @AppFunctionInstruction("新增数、已存在数与行程版本") AddPlacesToTripResult =
        AppFunctionErrorMapper.translate {
            AppFunctionEntryGuards.requireGates(this)
            tripAppOperations.addPlacesToTrip(params)
        }

    /**
     * 通过入口门后委托 [TripAppOperations.removePlaceFromTrip] 移除成员并按需两阶段确认，
     * 同时清理该行程内关联安排。
     *
     * @throws AppFunctionDeniedException 用户未同意隐私政策
     * @throws AppFunctionDisabledException 应用「设置 → AI 控制」未开启时拒绝调用
     * @throws AppFunctionInvalidArgumentException tripId/placeId/expectedUpdatedAt 非法或行程/点位不存在
     */
    @AppFunctionInstruction("危险操作，不可撤回：移出点位会级联删其在本行程的全部安排（点位/他行程不受影响）。须带行程聚合版本 expectedUpdatedAt（正数）。\n有安排时总是两阶段：首次只返 REQUIRES_CONFIRMATION 与将删段数（不写库），取得用户同意后带 confirmationToken 重试；版本变返 CONFLICT，集合变需重确认；无安排直接执行；点位不在返 ALREADY_ABSENT 不改。")
    @AppFunctionDeclaration(isDescribedByKDoc = false)
    suspend fun removePlaceFromTrip(
        @AppFunctionInstruction("confirmationToken 可省略（省略=仅预览，有安排时确认阶段必带）；expectedUpdatedAt 为行程聚合版本") params: RemovePlaceFromTripParams,
    ): @AppFunctionInstruction("状态信封、删段数与行程版本") RemovePlaceFromTripResult =
        AppFunctionErrorMapper.translate {
            AppFunctionEntryGuards.requireGates(this)
            tripAppOperations.removePlaceFromTrip(params)
        }

    /**
     * 通过入口门后委托 [DeleteAppOperations.deleteTrip]；级联清理成员/安排/物资
     * 与两阶段确认由运营层处理。
     *
     * @throws AppFunctionDeniedException 用户未同意隐私政策
     * @throws AppFunctionDisabledException 应用「设置 → AI 控制」未开启时拒绝调用
     * @throws AppFunctionInvalidArgumentException tripId/expectedUpdatedAt 非法或行程不存在
     */
    @AppFunctionInstruction("危险操作，不可撤回：永久删除行程，级联删全部成员关系/安排/物资；点位与清单保留，其它行程不受影响。\n总是两阶段：首次不带 confirmationToken 只返 REQUIRES_CONFIRMATION 与影响（成员/安排段/物资条数，不写库），取得用户同意后带 token 重试（2 分钟一次性，变动返 CONFLICT）；删后再调报不存在。")
    @AppFunctionDeclaration(isDescribedByKDoc = false)
    suspend fun deleteTrip(
        @AppFunctionInstruction("confirmationToken 首次可省略（省略=只预览不写库），确认阶段必带") params: DeleteTripParams,
    ): @AppFunctionInstruction("状态信封、名称、版本与计数") DeleteTripResult =
        AppFunctionErrorMapper.translate {
            AppFunctionEntryGuards.requireGates(this)
            deleteAppOperations.deleteTrip(params)
        }

    /**
     * 通过入口门后委托 [TripAppOperations.scheduleSegment] 校验时间段并写入安排，
     * 成功后推进版本。
     *
     * @throws AppFunctionDeniedException 用户未同意隐私政策
     * @throws AppFunctionDisabledException 应用「设置 → AI 控制」未开启时拒绝调用
     * @throws AppFunctionInvalidArgumentException 参数/时刻/区间非法或复用于不同参数；行程或点位不存在抛 1500
     */
    @AppFunctionInstruction("给行程里已加入的点位排一段起止日期时间。\n时间必须整分（秒/纳秒=0）、不吸附，可跨天、0 分钟合法，单段最长 30 天，不自动改行程日期；重叠或超出行程日期区间仅 warnings。成功后推进行程版本；必须带 requestId；日期/时间用对象形态，非 ISO 字符串。并发写冲突时自动重试，仍冲突返回 3000 并提示『刚被其他操作修改』，可复用同一 requestId 重试。")
    @AppFunctionDeclaration(isDescribedByKDoc = false)
    suspend fun scheduleSegment(
        @AppFunctionInstruction("无可省略字段；四个时间字段均须给出") params: ScheduleSegmentParams,
    ): @AppFunctionInstruction("安排、警示与行程版本") ScheduleSegmentResult =
        AppFunctionErrorMapper.translate {
            AppFunctionEntryGuards.requireGates(this)
            tripAppOperations.scheduleSegment(params)
        }

    /**
     * 通过入口门后委托 [TripAppOperations.rescheduleSegment] 以段 expectedUpdatedAt
     * 校验并发并更新安排时间。
     *
     * @throws AppFunctionDeniedException 用户未同意隐私政策
     * @throws AppFunctionDisabledException 应用「设置 → AI 控制」未开启时拒绝调用
     * @throws AppFunctionInvalidArgumentException scheduleId/expectedUpdatedAt/时刻/区间非法或安排不存在
     */
    @AppFunctionInstruction("改一段已有安排的时间，行程与点位不变。\n须带该段 updatedAt（正数）；版本变返 CONFLICT。时间规则同 scheduleSegment；重叠/越界仅 warnings；时间相同返 APPLIED 不推版本；日期/时间用对象形态，非 ISO 字符串。")
    @AppFunctionDeclaration(isDescribedByKDoc = false)
    suspend fun rescheduleSegment(
        @AppFunctionInstruction("无可省略字段；四个时间字段均须给出") params: RescheduleSegmentParams,
    ): @AppFunctionInstruction("状态信封、安排与警示") RescheduleSegmentResult =
        AppFunctionErrorMapper.translate {
            AppFunctionEntryGuards.requireGates(this)
            tripAppOperations.rescheduleSegment(params)
        }

    /**
     * 通过入口门后委托 [TripAppOperations.cancelScheduleSegment]；两阶段确认后删除单段安排，
     * 不触碰点位与行程成员。
     *
     * @throws AppFunctionDeniedException 用户未同意隐私政策
     * @throws AppFunctionDisabledException 应用「设置 → AI 控制」未开启时拒绝调用
     * @throws AppFunctionInvalidArgumentException scheduleId/expectedUpdatedAt 非法或安排不存在
     */
    @AppFunctionInstruction("危险操作，不可撤回：移除一段安排，只删该段，不删点位、不移出行程。\n总是两阶段：首次不带 confirmationToken 只返 REQUIRES_CONFIRMATION 与该段快照（不写库），取得用户同意后带 token 重试。须带该段 expectedUpdatedAt（正数）；期间变动返 CONFLICT，预览后变动旧 token 失效需重确认。")
    @AppFunctionDeclaration(isDescribedByKDoc = false)
    suspend fun cancelScheduleSegment(
        @AppFunctionInstruction("confirmationToken 首次可省略（省略=只预览不写库），确认阶段必带") params: CancelScheduleSegmentParams,
    ): @AppFunctionInstruction("状态信封与段快照") CancelScheduleSegmentResult =
        AppFunctionErrorMapper.translate {
            AppFunctionEntryGuards.requireGates(this)
            tripAppOperations.cancelScheduleSegment(params)
        }

    /**
     * 通过入口门后委托 [TripAppOperations.getPackingItems] 按筛选与分页条件
     * 返回行程物资清单。
     *
     * @throws AppFunctionDeniedException 用户未同意隐私政策
     * @throws AppFunctionDisabledException 应用「设置 → AI 控制」未开启时拒绝调用
     * @throws AppFunctionInvalidArgumentException tripId/filter/分页非法或行程不存在；limit 大于 200 抛 1501
     */
    @AppFunctionInstruction("分页查询某行程物资清单，可按 filter 筛选，按清单顺序返回。\ntotal 与 done 为该行程全量，不受 filter 影响；filteredTotal 为当前筛选总数，hasMore 只依据它。行程不存在明确报错；空清单返回空页且总数 0。只读，不需 Key/定位。")
    @AppFunctionDeclaration(isDescribedByKDoc = false)
    suspend fun getPackingItems(
        @AppFunctionInstruction("filter 可省略=ALL（仅大写标准值，见枚举）；offset 省略=0；limit 省略或 0=50，1..200") params: GetPackingItemsParams,
    ): @AppFunctionInstruction("当前页、总数、完成数与筛选总数") PackingPage =
        AppFunctionErrorMapper.translate {
            AppFunctionEntryGuards.requireGates(this)
            tripAppOperations.getPackingItems(params)
        }

    /**
     * 通过入口门后委托 [TripAppOperations.addPackingItem] 处理 requestId 幂等并追加物资，
     * 名称截断与计数由运营层完成。
     *
     * @throws AppFunctionDeniedException 用户未同意隐私政策
     * @throws AppFunctionDisabledException 应用「设置 → AI 控制」未开启时拒绝调用
     * @throws AppFunctionInvalidArgumentException requestId/tripId/rawName 非法或复用于不同参数；行程不存在抛 1500
     */
    @AppFunctionInstruction("给行程追加一条物资，默认未完成，排清单末尾。\n行程须存在；名称 trim 后不能为空；超 100 汉字宽截断回 nameTruncated=true。必须带 requestId，不会重复添加；失败明确报错。")
    @AppFunctionDeclaration(isDescribedByKDoc = false)
    suspend fun addPackingItem(
        @AppFunctionInstruction("无可省略字段；rawName trim 后须非空，超 100 汉字宽截断") params: AddPackingItemParams,
    ): @AppFunctionInstruction("物资、截断标记、完成数与总数") AddPackingItemResult =
        AppFunctionErrorMapper.translate {
            AppFunctionEntryGuards.requireGates(this)
            tripAppOperations.addPackingItem(params)
        }

    /**
     * 通过入口门后委托 [TripAppOperations.setPackingItemDone] 以 expectedUpdatedAt
     * 校验并发并更新完成状态。
     *
     * @throws AppFunctionDeniedException 用户未同意隐私政策
     * @throws AppFunctionDisabledException 应用「设置 → AI 控制」未开启时拒绝调用
     * @throws AppFunctionInvalidArgumentException 任一 id/expectedUpdatedAt/done 非法，或物资不属于该行程
     */
    @AppFunctionInstruction("勾选或取消勾选某条物资；done 必须显式给出（true=已备齐，false=未备齐），省略不默认 false。\n物资须属于该行程；须带该条 expectedUpdatedAt（正数），版本变返 CONFLICT；与当前相同返 APPLIED 不推版本。")
    @AppFunctionDeclaration(isDescribedByKDoc = false)
    suspend fun setPackingItemDone(
        @AppFunctionInstruction("无可省略字段；done 必须显式给出，省略不默认 false") params: SetPackingItemDoneParams,
    ): @AppFunctionInstruction("状态信封与物资") SetPackingItemDoneResult =
        AppFunctionErrorMapper.translate {
            AppFunctionEntryGuards.requireGates(this)
            tripAppOperations.setPackingItemDone(params)
        }

    /**
     * 通过入口门后委托 [DeleteAppOperations.deletePackingItem]；两阶段确认后删除单条物资，
     * 不触碰行程/点位/安排。
     *
     * @throws AppFunctionDeniedException 用户未同意隐私政策
     * @throws AppFunctionDisabledException 应用「设置 → AI 控制」未开启时拒绝调用
     * @throws AppFunctionInvalidArgumentException 任一 id/expectedUpdatedAt 非法，或物资不存在/不属于该行程
     */
    @AppFunctionInstruction("危险操作，不可撤回：删除一条物资；只删该条，不影响行程/点位/安排，不推版本；物资须属于该行程。\n总是两阶段：首次不带 confirmationToken 只返 REQUIRES_CONFIRMATION 与目标名称（不写库），取得用户同意后带 token 重试（2 分钟一次性，被改返 CONFLICT）；删后再调报不存在。")
    @AppFunctionDeclaration(isDescribedByKDoc = false)
    suspend fun deletePackingItem(
        @AppFunctionInstruction("confirmationToken 首次可省略（省略=只预览不写库），确认阶段必带") params: DeletePackingItemParams,
    ): @AppFunctionInstruction("状态信封、名称与计数") DeletePackingItemResult =
        AppFunctionErrorMapper.translate {
            AppFunctionEntryGuards.requireGates(this)
            deleteAppOperations.deletePackingItem(params)
        }

    /**
     * 通过入口门与 [AppFunctionEntryGuards.requireSdkKey] 后委托 [RouteAppOperations.planRoute]
     * 解析端点、调用地图 SDK 算路并缓存方案。
     *
     * @throws AppFunctionDeniedException 用户未同意隐私政策
     * @throws AppFunctionDisabledException 应用「设置 → AI 控制」未开启时拒绝调用
     * @throws AppFunctionPermissionRequiredException 尚未配置腾讯地图 Key；模式/端点/坐标/途经点非法抛 AppFunctionInvalidArgumentException / AppFunctionLimitExceededException
     */
    @AppFunctionInstruction("算路返回 1~3 个方案摘要（秒/米/元、分段链）与私有 routePlanId，无坐标数组。\nmode 仅大写标准值，见枚举；origin/destination 用 PlaceRef，其 placeId 与 lat/lng 二选一，同给报 1001；途经点按序不重排、最多 15 个，超限失败不截断；city、departureAt 仅公交生效，city 缺失自动推断否则报错，departureAt 用 Instant；公交降级/断链见 warnings；需 Key。")
    @AppFunctionDeclaration(isDescribedByKDoc = false)
    suspend fun planRoute(
        @AppFunctionInstruction("wayPoints 可省略（≤15，不重排）；city/departureAt 仅公交生效且可省略（city 省略自动推断）") params: PlanRouteParams,
    ): @AppFunctionInstruction("私有句柄、方案摘要与警示") RoutePlanResult =
        AppFunctionErrorMapper.translate {
            AppFunctionEntryGuards.requireGates(this)
            AppFunctionEntryGuards.requireSdkKey(this)
            routeAppOperations.planRoute(params)
        }

    /**
     * 通过入口门与 [AppFunctionEntryGuards.requireSdkKey] 后委托 [NavigationAppOperations.prepareNavigation]；
     * 断链确认与权限检查由运营层处理。
     *
     * @throws AppFunctionDeniedException 用户未同意隐私政策
     * @throws AppFunctionDisabledException 应用「设置 → AI 控制」未开启时拒绝调用
     * @throws AppFunctionPermissionRequiredException 尚未配置腾讯地图 Key；routePlanId/schemeIndex 无效抛 AppFunctionInvalidArgumentException / AppFunctionElementNotFoundException
     */
    @AppFunctionInstruction("用 planRoute 方案准备导航；不直接返入口、不后台导航。routePlanId/schemeIndex 须来自同次 planRoute；失效/越界失败。\n公交断链/降级两阶段：首轮只返REQUIRES_CONFIRMATION+影响信息且不写库，把影响告知用户并取得用户同意后带 token 重试。缺精确定位返REQUIRES_PERMISSION+缺失权限，授权后同 routePlanId/schemeIndex 重试。READY 时 handoffId 有值，立即 openNavigationEntry。")
    @AppFunctionDeclaration(isDescribedByKDoc = false)
    suspend fun prepareNavigation(
        @AppFunctionInstruction("confirmationToken 首轮可省略（省略=不确认），确认阶段必带") params: PrepareNavigationParams,
    ): @AppFunctionInstruction("状态信封、handoffId 与方案摘要") PrepareNavigationResult =
        AppFunctionErrorMapper.translate {
            AppFunctionEntryGuards.requireGates(this)
            AppFunctionEntryGuards.requireSdkKey(this)
            navigationAppOperations.prepareNavigation(params)
        }

    /**
     * 通过入口门与 [AppFunctionEntryGuards.requireSdkKey] 后委托 [NavigationAppOperations.openNavigationEntry]
     * 领取对应交接的 PendingIntent。
     *
     * @throws AppFunctionDeniedException 用户未同意隐私政策
     * @throws AppFunctionDisabledException 应用「设置 → AI 控制」未开启时拒绝调用
     * @throws AppFunctionPermissionRequiredException 尚未配置腾讯地图 Key；handoffId 无效或入口过期抛 AppFunctionInvalidArgumentException / AppFunctionElementNotFoundException
     */
    @AppFunctionInstruction("领取交用户点击的导航入口（顶层返回 PendingIntent）。\nhandoffId 必须来自同次 prepareNavigation 的 READY；拿到 READY 后立即调用，返回值交用户点，不后台导航。同一 handoffId 可多次领同一入口，用户点开并由跳板启动后作废；新准备使旧交接失效；过期/被替换/已用/无效时失败，需重新准备；读取/创建意外失败按内部错误。")
    @AppFunctionDeclaration(isDescribedByKDoc = false)
    suspend fun openNavigationEntry(
        @AppFunctionInstruction("无可省略字段；handoffId 来自同次 prepareNavigation 的 READY") params: OpenNavigationEntryParams,
    ): @AppFunctionInstruction("可点导航入口 PendingIntent") PendingIntent =
        AppFunctionErrorMapper.translate {
            AppFunctionEntryGuards.requireGates(this)
            AppFunctionEntryGuards.requireSdkKey(this)
            navigationAppOperations.openNavigationEntry(params)
        }

    /**
     * 通过入口门后委托 [NavigationAppOperations.openLocationPermissionEntry] 创建定位授权
     * PendingIntent，不检查当前权限也不建交接。
     *
     * @throws AppFunctionDeniedException 用户未同意隐私政策
     * @throws AppFunctionDisabledException 应用「设置 → AI 控制」未开启时拒绝调用
     * @throws AppFunctionAppUnknownException 创建授权入口失败
     */
    @AppFunctionInstruction("领取定位授权入口（顶层返回 PendingIntent）：缺精确定位且 prepareNavigation 返回 REQUIRES_PERMISSION 时调用，把按钮交用户点。\n点开弹系统授权框，不弹则进应用系统设置页；授权后用同 routePlanId/schemeIndex 重试 prepareNavigation。已授权点开只提示。不检查当前权限、不初始化引擎、不建交接；创建入口意外失败按内部错误。")
    @AppFunctionDeclaration(isDescribedByKDoc = false)
    suspend fun openLocationPermissionEntry(): @AppFunctionInstruction("授权入口 PendingIntent") PendingIntent =
        AppFunctionErrorMapper.translate {
            AppFunctionEntryGuards.requireGates(this)
            navigationAppOperations.openLocationPermissionEntry()
        }
}

/**
 * 分类读取的失败收敛：读取或映射失败统一转内部 `INTERNAL`（入口映射为 AppUnknown），
 * 协程取消原样上抛。抽成独立函数以便单测直接注入失败的读取器。
 */
internal suspend fun loadCategorySummaries(
    load: suspend () -> List<CategoryCountRow>,
): List<CategorySummary> = try {
    load().map { row -> row.category.toCategorySummary(row.placeCount) }
} catch (cancel: CancellationException) {
    throw cancel
} catch (error: Exception) {
    throw AppFunctionFailure.internal("读取分类失败", error)
}
