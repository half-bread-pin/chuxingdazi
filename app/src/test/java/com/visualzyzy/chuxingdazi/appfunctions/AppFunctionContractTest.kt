package com.visualzyzy.chuxingdazi.appfunctions

import com.visualzyzy.chuxingdazi.data.appfunctions.model.AddPackingItemParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.AddPlaceParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.AddPlacesToTripParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.CancelScheduleSegmentParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.CategoryFieldInput
import com.visualzyzy.chuxingdazi.data.appfunctions.model.CategoryFieldSummary
import com.visualzyzy.chuxingdazi.data.appfunctions.model.CategorySummary
import com.visualzyzy.chuxingdazi.data.appfunctions.model.CreateCategoryParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.CreateCategoryResult
import com.visualzyzy.chuxingdazi.data.appfunctions.model.CreateListParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.CreateTripParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.DeleteCategoryParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.DeleteListParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.DeletePackingItemParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.DeletePlaceParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.DeleteTripParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.GetListsParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.GetPackingItemsParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.GetPlaceDetailsParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.GetPlacesParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.GetTripDetailsParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.GetTripsParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.OpenNavigationEntryParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.PlaceListRelationParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.PlaceRef
import com.visualzyzy.chuxingdazi.data.appfunctions.model.PlanRouteParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.PrepareNavigationParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.RemovePlaceFromTripParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.UpdateListParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.RescheduleSegmentParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.ReverseGeocodeParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.ScheduleSegmentParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.SearchPlacesParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.SetFieldText
import com.visualzyzy.chuxingdazi.data.appfunctions.model.SetPackingItemDoneParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.UpdateCategoryParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.UpdateCategoryResult
import com.visualzyzy.chuxingdazi.data.appfunctions.model.UpdatePlaceParams
import com.visualzyzy.chuxingdazi.data.appfunctions.model.UpdateTripParams
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 函数模型的编译面契约：KSP 必须为每个对外模型生成序列化工厂，
 * 且所有标量参数保持可空（智能体省略参数时到达的是 null，而不是 Kotlin 默认值）。
 */
class AppFunctionContractTest {

    private val modelPackage = "com.visualzyzy.chuxingdazi.data.appfunctions.model."

    @Test
    fun `本域全部函数模型都由 KSP 生成序列化工厂`() {
        listOf(
            "CategoryFieldSummary",
            "CategorySummary",
            "CategoryFieldInput",
            "CreateCategoryParams",
            "CreateCategoryResult",
            "UpdateCategoryParams",
            "UpdateCategoryResult",
            "GetListsParams",
            "ListSummary",
            "ListPage",
            "CreateListParams",
            "CreateListResult",
            "UpdateListParams",
            "UpdateListResult",
            "PlaceListRelationParams",
            "PlaceListRelationResult",
            "ExportBackupResult",
            "SearchPlacesParams",
            "PlaceCandidate",
            "SearchPlacesResult",
            "AddPlaceParams",
            "PlaceSummary",
            "AddPlaceResult",
            "GetPlacesParams",
            "PlacePage",
            "GetPlaceDetailsParams",
            "ListRefSummary",
            "PlaceFieldValue",
            "PlaceSchedule",
            "PlaceDetails",
            "UpdatePlaceParams",
            "UpdatePlaceResult",
            "ReverseGeocodeParams",
            "ReverseGeocodeResult",
            "SetFieldText",
            "GetTripsParams",
            "TripSummary",
            "TripPage",
            "CreateTripParams",
            "CreateTripResult",
            "GetTripDetailsParams",
            "TripPlaceSummary",
            "ScheduleSummary",
            "TripDaySchedules",
            "TripDetails",
            "TripDateRange",
            "UpdateTripParams",
            "UpdateTripResult",
            "AddPlacesToTripParams",
            "AddPlacesToTripResult",
            "RemovePlaceFromTripParams",
            "RemovePlaceFromTripResult",
            "DeletePlaceParams",
            "DeletePlaceResult",
            "DeleteListParams",
            "DeleteListResult",
            "DeleteTripParams",
            "DeleteTripResult",
            "DeleteCategoryParams",
            "DeleteCategoryResult",
            "DeletePackingItemParams",
            "DeletePackingItemResult",
            "ScheduleSegmentParams",
            "ScheduleSegmentResult",
            "RescheduleSegmentParams",
            "RescheduleSegmentResult",
            "CancelScheduleSegmentParams",
            "ScheduleSnapshot",
            "CancelScheduleSegmentResult",
            "GetPackingItemsParams",
            "PackingItemSummary",
            "PackingPage",
            "AddPackingItemParams",
            "AddPackingItemResult",
            "SetPackingItemDoneParams",
            "SetPackingItemDoneResult",
            "PlaceRef",
            "PlanRouteParams",
            "RouteStepSummary",
            "RouteSchemeSummary",
            "RoutePlanResult",
            "PrepareNavigationParams",
            "PrepareNavigationResult",
            "OpenNavigationEntryParams",
        ).forEach { name ->
            val factory = Class.forName("$modelPackage\$${name}Factory")
            assertTrue(
                "$name 的工厂类型不正确：${factory.name}",
                factory.name.endsWith("\$${name}Factory"),
            )
        }
    }

    @Test
    fun `可空参数省略时保持 null 与空列表语义`() {
        val getLists = GetListsParams(offset = null, limit = null)
        assertNull(getLists.offset)
        assertNull(getLists.limit)

        val createList = CreateListParams(requestId = null, name = null, colorHex = null)
        assertNull(createList.requestId)
        assertNull(createList.name)
        assertNull(createList.colorHex)

        val updateList = UpdateListParams(
            listId = null,
            expectedUpdatedAt = null,
            name = null,
            colorHex = null,
        )
        assertNull(updateList.listId)
        assertNull(updateList.expectedUpdatedAt)
        assertNull(updateList.name)
        assertNull(updateList.colorHex)

        val relation = PlaceListRelationParams(listId = null, placeId = null)
        assertNull(relation.listId)
        assertNull(relation.placeId)

        // 省略 listIds 与空列表等价：平台反序列化保留 null，服务层按空集合处理。
        val addPlace = AddPlaceParams(
            requestId = null,
            name = null,
            lat = null,
            lng = null,
            address = null,
            categoryId = null,
            poiUid = null,
            note = null,
            listIds = null,
        )
        assertNull(addPlace.listIds)
        assertNull(addPlace.lat)

        val search = SearchPlacesParams(keyword = null, city = null, limit = null)
        assertNull(search.keyword)
        assertNull(search.limit)

        val getPlaces = GetPlacesParams(
            nameKeyword = null,
            listId = null,
            categoryId = null,
            visited = null,
            offset = null,
            limit = null,
        )
        assertNull(getPlaces.visited)
        assertNull(getPlaces.limit)

        val details = GetPlaceDetailsParams(placeId = null, scheduleScope = null)
        assertNull(details.scheduleScope)

        val update = UpdatePlaceParams(
            placeId = null,
            expectedUpdatedAt = null,
            name = null,
            note = null,
            categoryId = null,
            visited = null,
        )
        assertNull(update.expectedUpdatedAt)
        assertNull(update.note)

        // SetFieldText 三态：外层 null=不改；value=null=清空。
        assertNull(SetFieldText(value = null).value)

        val reverse = ReverseGeocodeParams(lat = null, lng = null)
        assertNull(reverse.lat)
        assertNull(reverse.lng)

        // 行程域：可选列表与可选容器都要能在省略时保持 null（不得依赖 Kotlin 默认值）。
        val createTrip = CreateTripParams(
            requestId = null,
            name = null,
            startDate = null,
            endDate = null,
            initialPlaceIds = null,
        )
        assertNull(createTrip.initialPlaceIds)
        assertNull(createTrip.startDate)

        val addPlaces = AddPlacesToTripParams(tripId = null, placeIds = null)
        assertNull(addPlaces.placeIds)

        val updateTrip = UpdateTripParams(
            tripId = null,
            expectedUpdatedAt = null,
            name = null,
            dateRange = null,
            confirmationToken = null,
        )
        assertNull(updateTrip.dateRange)
        assertNull(updateTrip.confirmationToken)

        val removePlace = RemovePlaceFromTripParams(
            tripId = null,
            placeId = null,
            expectedUpdatedAt = null,
            confirmationToken = null,
        )
        assertNull(removePlace.expectedUpdatedAt)

        val getTrips = GetTripsParams(offset = null, limit = null)
        assertNull(getTrips.offset)

        assertNull(GetTripDetailsParams(tripId = null).tripId)

        // 安排域：时间四件套、确认 token 与版本都必须可空（省略时保持 null）。
        val schedule = ScheduleSegmentParams(
            requestId = null,
            tripId = null,
            placeId = null,
            startDate = null,
            startTime = null,
            endDate = null,
            endTime = null,
        )
        assertNull(schedule.requestId)
        assertNull(schedule.startTime)
        assertNull(schedule.endTime)

        val reschedule = RescheduleSegmentParams(
            scheduleId = null,
            expectedUpdatedAt = null,
            startDate = null,
            startTime = null,
            endDate = null,
            endTime = null,
        )
        assertNull(reschedule.expectedUpdatedAt)
        assertNull(reschedule.startTime)

        val cancel = CancelScheduleSegmentParams(
            scheduleId = null,
            expectedUpdatedAt = null,
            confirmationToken = null,
        )
        assertNull(cancel.confirmationToken)
        assertNull(cancel.expectedUpdatedAt)

        // 物资域：filter 省略 = ALL；done 省略必须保持 null（不得默认 false）。
        val packing = GetPackingItemsParams(
            tripId = null,
            filter = null,
            offset = null,
            limit = null,
        )
        assertNull(packing.filter)
        assertNull(packing.limit)

        val addPacking = AddPackingItemParams(requestId = null, tripId = null, rawName = null)
        assertNull(addPacking.rawName)

        val setDone = SetPackingItemDoneParams(
            tripId = null,
            itemId = null,
            expectedUpdatedAt = null,
            done = null,
        )
        assertNull(setDone.done)
        assertNull(setDone.expectedUpdatedAt)

        // 路线域：途经点列表与出发时刻省略时必须保持 null（不得依赖 Kotlin 默认值）。
        val route = PlanRouteParams(
            mode = null,
            origin = null,
            destination = null,
            wayPoints = null,
            city = null,
            departureAt = null,
        )
        assertNull(route.wayPoints)
        assertNull(route.departureAt)
        assertNull(route.origin)

        val ref = PlaceRef(placeId = null, lat = null, lng = null)
        assertNull(ref.placeId)
        assertNull(ref.lat)

        // 导航准备：三个参数省略时都必须保持 null（不能把 schemeIndex 省略成 0）。
        val prepare = PrepareNavigationParams(
            routePlanId = null,
            schemeIndex = null,
            confirmationToken = null,
        )
        assertNull(prepare.routePlanId)
        assertNull(prepare.schemeIndex)
        assertNull(prepare.confirmationToken)

        val openEntry = OpenNavigationEntryParams(handoffId = null)
        assertNull(openEntry.handoffId)

        // 删除域：五个函数的 id/版本/token 省略时都必须保持 null（不得默认 0 或空串）。
        val deletePlace = DeletePlaceParams(
            placeId = null,
            expectedUpdatedAt = null,
            confirmationToken = null,
        )
        assertNull(deletePlace.placeId)
        assertNull(deletePlace.expectedUpdatedAt)
        assertNull(deletePlace.confirmationToken)

        val deleteList = DeleteListParams(
            listId = null,
            expectedUpdatedAt = null,
            confirmationToken = null,
        )
        assertNull(deleteList.listId)
        assertNull(deleteList.expectedUpdatedAt)

        val deleteTrip = DeleteTripParams(
            tripId = null,
            expectedUpdatedAt = null,
            confirmationToken = null,
        )
        assertNull(deleteTrip.tripId)
        assertNull(deleteTrip.confirmationToken)

        val deleteCategory = DeleteCategoryParams(
            categoryId = null,
            expectedUpdatedAt = null,
            confirmationToken = null,
        )
        assertNull(deleteCategory.categoryId)
        assertNull(deleteCategory.expectedUpdatedAt)

        val deletePacking = DeletePackingItemParams(
            tripId = null,
            itemId = null,
            expectedUpdatedAt = null,
            confirmationToken = null,
        )
        assertNull(deletePacking.itemId)
        assertNull(deletePacking.confirmationToken)

        // 分类增改：可选参数省略时保持 null（不得落成空串/空列表）。
        val createCategory = CreateCategoryParams(
            requestId = null,
            name = null,
            color = null,
            iconKey = null,
            fields = null,
        )
        assertNull(createCategory.requestId)
        assertNull(createCategory.color)
        assertNull(createCategory.iconKey)
        assertNull(createCategory.fields)

        val updateCategory = UpdateCategoryParams(
            categoryId = null,
            expectedUpdatedAt = null,
            name = null,
            iconKey = null,
            color = null,
            fields = null,
            confirmationToken = null,
        )
        assertNull(updateCategory.categoryId)
        assertNull(updateCategory.expectedUpdatedAt)
        assertNull(updateCategory.fields)
        assertNull(updateCategory.confirmationToken)

        val fieldInput = CategoryFieldInput(
            key = null,
            label = null,
            type = null,
            placeholder = null,
            required = null,
        )
        assertNull(fieldInput.key)
        assertNull(fieldInput.required)
    }

    /**
     * 函数的 @AppFunctionInstruction 注解描述必须真实进入 KSP 生成的 assets XML 且非空。
     *
     * isDescribedByKDoc = false 时描述只取自注解；注解文本为空时函数仍能编译，
     * 但对外 schema 会静默丢失描述；这条用例读取生成产物而不是源码，能拦住这类回归。
     */
    @Test
    fun `36 个对外函数的注解描述均进入生成资产且非空`() {
        val text = generatedAssetText()
        val blocks = appFunctionBlocks(text)
        assertEquals("生成资产必须恰好包含 36 个函数", 36, blocks.size)

        val methods = blocks.map { block ->
            val id = functionId(block)
            val description = Regex("<description>(.*?)</description>", RegexOption.DOT_MATCHES_ALL)
                .find(block)?.groupValues?.get(1)
            assertTrue("$id 的 description 为空", !description.isNullOrBlank())
            id.substringAfterLast('#')
        }
        assertEquals("36 个函数描述必须各对应一个不同方法", 36, methods.toSet().size)
    }

    @Test
    fun `两个导航入口函数顶层返回 Parcelable PendingIntent 且信封不再有 launchIntent`() {
        val text = generatedAssetText()
        val blocks = appFunctionBlocks(text)

        listOf("openNavigationEntry", "openLocationPermissionEntry").forEach { method ->
            val block = blocks.firstOrNull { functionId(it).substringAfterLast('#') == method }
                ?: error("生成资产缺少 $method")
            val response = Regex("<response>(.*?)</response>", RegexOption.DOT_MATCHES_ALL)
                .find(block)?.groupValues?.get(1)
                ?: error("$method 缺少 response")
            val valueType = Regex("<valueType>(.*?)</valueType>", RegexOption.DOT_MATCHES_ALL)
                .find(response)?.groupValues?.get(1)
                ?: error("$method 缺少 valueType")
            assertTrue(
                "$method 的返回类型必须是 Parcelable PendingIntent",
                valueType.contains("<objectQualifiedName>android.app.PendingIntent</objectQualifiedName>"),
            )
            assertTrue("$method 的返回类型必须是 Parcelable 类型码", valueType.contains("<type>13</type>"))
            assertFalse("$method 的 PendingIntent 必须是顶层返回而非列表", valueType.contains("<itemType>"))
            assertFalse(
                "$method 的返回类型不应是自定义序列化对象",
                valueType.contains("<dataTypeReference>"),
            )
        }

        val resultType = Regex("<dataTypes>(.*?)</dataTypes>", RegexOption.DOT_MATCHES_ALL)
            .findAll(text)
            .map { it.groupValues[1] }
            .firstOrNull {
                it.contains(
                    "<name>com.visualzyzy.chuxingdazi.data.appfunctions.model.PrepareNavigationResult</name>",
                )
            }
            ?: error("生成资产缺少 PrepareNavigationResult 数据类型")
        assertFalse(
            "PrepareNavigationResult 不得再包含 launchIntent 属性",
            resultType.contains("<name>launchIntent</name>"),
        )
        assertTrue(resultType.contains("<name>handoffId</name>"))
    }

    private fun generatedAssetText(): String {
        val candidates = listOf(
            "build/generated/ksp/debug/resources/assets/chuxing_app_function_service.xml",
            "app/build/generated/ksp/debug/resources/assets/chuxing_app_function_service.xml",
            "build/generated/ksp/release/resources/assets/chuxing_app_function_service.xml",
            "app/build/generated/ksp/release/resources/assets/chuxing_app_function_service.xml",
        ).map(::File)
        val file = candidates.firstOrNull { it.isFile }
            ?: error("找不到 KSP 生成的功能资产，候选：${candidates.joinToString { it.absolutePath }}")
        return file.readText(Charsets.UTF_8)
    }

    private fun appFunctionBlocks(text: String): List<String> =
        Regex("<appfunction>(.*?)</appfunction>", RegexOption.DOT_MATCHES_ALL)
            .findAll(text)
            .map { it.groupValues[1] }
            .toList()

    private fun functionId(block: String): String =
        Regex("<functionId>([^<]+)</functionId>")
            .find(block)?.groupValues?.get(1)
            ?: error("生成资产缺少 functionId")
}
