package com.visualzyzy.chuxingdazi.appfunctions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 函数标识契约：KSP 生成的具体 Service 必须以 `类全名#方法名` 作为函数 id，
 * 且类名不可被 KotlinPoet 的标识符转义污染（包名含 Kotlin 软关键字会带出反引号）。
 *
 * 快照覆盖当前已开放的全部函数；新增/删除对外函数时必须同步本清单。
 */
class AppFunctionIdContractTest {

    private val expectedIds = setOf(
        "getCategories",
        "createCategory",
        "updateCategory",
        "getLists",
        "createList",
        "updateList",
        "addPlaceToList",
        "removePlaceFromList",
        "exportBackup",
        "searchPlaces",
        "addPlace",
        "getPlaces",
        "getPlaceDetails",
        "updatePlace",
        "reverseGeocode",
        "getTrips",
        "createTrip",
        "getTripDetails",
        "updateTrip",
        "addPlacesToTrip",
        "removePlaceFromTrip",
        "deletePlace",
        "deleteList",
        "deleteTrip",
        "deleteCategory",
        "deletePackingItem",
        "scheduleSegment",
        "rescheduleSegment",
        "cancelScheduleSegment",
        "getPackingItems",
        "addPackingItem",
        "setPackingItemDone",
        "planRoute",
        "prepareNavigation",
        "openNavigationEntry",
        "openLocationPermissionEntry",
    )

    @Test
    fun `对外函数清单快照为 36 个且 id 形态干净`() {
        val ids = setOf(
            ChuxingAppFunctionService.FUNCTION_ID_GET_CATEGORIES,
            ChuxingAppFunctionService.FUNCTION_ID_CREATE_CATEGORY,
            ChuxingAppFunctionService.FUNCTION_ID_UPDATE_CATEGORY,
            ChuxingAppFunctionService.FUNCTION_ID_GET_LISTS,
            ChuxingAppFunctionService.FUNCTION_ID_CREATE_LIST,
            ChuxingAppFunctionService.FUNCTION_ID_UPDATE_LIST,
            ChuxingAppFunctionService.FUNCTION_ID_ADD_PLACE_TO_LIST,
            ChuxingAppFunctionService.FUNCTION_ID_REMOVE_PLACE_FROM_LIST,
            ChuxingAppFunctionService.FUNCTION_ID_EXPORT_BACKUP,
            ChuxingAppFunctionService.FUNCTION_ID_SEARCH_PLACES,
            ChuxingAppFunctionService.FUNCTION_ID_ADD_PLACE,
            ChuxingAppFunctionService.FUNCTION_ID_GET_PLACES,
            ChuxingAppFunctionService.FUNCTION_ID_GET_PLACE_DETAILS,
            ChuxingAppFunctionService.FUNCTION_ID_UPDATE_PLACE,
            ChuxingAppFunctionService.FUNCTION_ID_REVERSE_GEOCODE,
            ChuxingAppFunctionService.FUNCTION_ID_GET_TRIPS,
            ChuxingAppFunctionService.FUNCTION_ID_CREATE_TRIP,
            ChuxingAppFunctionService.FUNCTION_ID_GET_TRIP_DETAILS,
            ChuxingAppFunctionService.FUNCTION_ID_UPDATE_TRIP,
            ChuxingAppFunctionService.FUNCTION_ID_ADD_PLACES_TO_TRIP,
            ChuxingAppFunctionService.FUNCTION_ID_REMOVE_PLACE_FROM_TRIP,
            ChuxingAppFunctionService.FUNCTION_ID_DELETE_PLACE,
            ChuxingAppFunctionService.FUNCTION_ID_DELETE_LIST,
            ChuxingAppFunctionService.FUNCTION_ID_DELETE_TRIP,
            ChuxingAppFunctionService.FUNCTION_ID_DELETE_CATEGORY,
            ChuxingAppFunctionService.FUNCTION_ID_DELETE_PACKING_ITEM,
            ChuxingAppFunctionService.FUNCTION_ID_SCHEDULE_SEGMENT,
            ChuxingAppFunctionService.FUNCTION_ID_RESCHEDULE_SEGMENT,
            ChuxingAppFunctionService.FUNCTION_ID_CANCEL_SCHEDULE_SEGMENT,
            ChuxingAppFunctionService.FUNCTION_ID_GET_PACKING_ITEMS,
            ChuxingAppFunctionService.FUNCTION_ID_ADD_PACKING_ITEM,
            ChuxingAppFunctionService.FUNCTION_ID_SET_PACKING_ITEM_DONE,
            ChuxingAppFunctionService.FUNCTION_ID_PLAN_ROUTE,
            ChuxingAppFunctionService.FUNCTION_ID_PREPARE_NAVIGATION,
            ChuxingAppFunctionService.FUNCTION_ID_OPEN_NAVIGATION_ENTRY,
            ChuxingAppFunctionService.FUNCTION_ID_OPEN_LOCATION_PERMISSION_ENTRY,
        )

        assertEquals(36, ids.size)
        assertEquals(expectedIds, ids.map { it.substringAfterLast('#') }.toSet())
        ids.forEach { id ->
            assertTrue(
                "函数 id 必须由类全名与方法名组成：$id",
                id.startsWith(
                    "com.visualzyzy.chuxingdazi.appfunctions.BaseChuxingAppFunctionService#",
                ),
            )
            assertTrue("函数 id 不应含反引号：$id", !id.contains("`"))
        }
    }

    @Test
    fun `getCategories 的函数 id 为干净的类全名加方法名`() {
        val id = ChuxingAppFunctionService.FUNCTION_ID_GET_CATEGORIES

        assertEquals(
            "com.visualzyzy.chuxingdazi.appfunctions.BaseChuxingAppFunctionService#getCategories",
            id,
        )
        assertTrue(!id.contains("`"))
    }

    @Test
    fun `生成的服务继承抽象基类`() {
        assertTrue(
            BaseChuxingAppFunctionService::class.java.isAssignableFrom(
                ChuxingAppFunctionService::class.java,
            ),
        )
    }
}
