package com.visualzyzy.chuxingdazi.qa

import androidx.room.withTransaction
import com.visualzyzy.chuxingdazi.data.db.ChuxingdaziDatabase
import com.visualzyzy.chuxingdazi.data.db.entity.ListEntity
import com.visualzyzy.chuxingdazi.data.db.entity.PlaceEntity
import com.visualzyzy.chuxingdazi.data.db.entity.PlaceListEntity
import com.visualzyzy.chuxingdazi.data.db.entity.ScheduleEntity
import com.visualzyzy.chuxingdazi.data.db.entity.TripEntity
import com.visualzyzy.chuxingdazi.data.db.entity.TripPlaceEntity
import com.visualzyzy.chuxingdazi.data.repo.BuiltinCategories
import com.visualzyzy.chuxingdazi.data.repo.BuiltinIds

private const val SAMPLE_TIME = 1_787_616_000_000L
private const val SAMPLE_LIST = "qa-list"

suspend fun seedSamples(db: ChuxingdaziDatabase) {
    db.withTransaction {
        db.categoryDao().insertIgnore(BuiltinCategories.entities(SAMPLE_TIME))

        // 点位选择器按创建时间倒序显示，坐标使用 GCJ-02。
        val north = samplePlace("north", "虚构北站", "虚构晴川路", 31.192660, 121.442514, BuiltinIds.TRANSIT, 6)
        val east = samplePlace("east", "虚构东站", "虚构白榆路", 31.183711, 121.448131, BuiltinIds.TRANSIT, 5)
        val west = samplePlace("west", "虚构西园", "虚构鸣沙路", 31.184551, 121.432245, BuiltinIds.SIGHT, 4)
        val south = samplePlace("south", "虚构南店", "虚构落星路", 31.183069, 121.437566, BuiltinIds.SHOP, 3)
        val firstGallery = samplePlace(
            "first-gallery", "虚构双桥馆", "虚构云雀路", 31.190532, 121.432830, BuiltinIds.SIGHT, 2,
            note = "虚构旧备注",
        )
        val secondGallery = samplePlace(
            "second-gallery", "虚构双桥馆", "虚构绒云路", 31.186971, 121.439419, BuiltinIds.SIGHT, 1,
            visited = true,
        )
        listOf(north, east, west, south, firstGallery, secondGallery).forEach { place ->
            db.placeDao().insert(place)
        }

        db.listDao().insert(
            ListEntity(
                id = SAMPLE_LIST,
                name = "虚构双桥清单",
                color = null,
                createdAt = SAMPLE_TIME,
                updatedAt = SAMPLE_TIME,
            ),
        )
        db.placeListDao().insertIgnore(PlaceListEntity(firstGallery.id, SAMPLE_LIST, SAMPLE_TIME + 1))
        db.placeListDao().insertIgnore(PlaceListEntity(secondGallery.id, SAMPLE_LIST, SAMPLE_TIME))

        val firstTrip = sampleTrip("first", "虚构初程", "2026-12-19", "2026-12-20")
        val multipleTrip = sampleTrip("multiple", "虚构双程", "2026-12-21")
        val packingTrip = sampleTrip("packing", "虚构物资行", "2026-12-22")
        val mapTrip = sampleTrip("map", "虚构图览", "2026-12-23", "2026-12-24")
        val navigationTrip = sampleTrip("navigation", "虚构南北行", "2026-12-26", "2026-12-27")
        listOf(firstTrip, multipleTrip, packingTrip, mapTrip, navigationTrip).forEach { trip ->
            db.tripDao().insert(trip)
        }

        db.tripPlaceDao().insertIgnore(TripPlaceEntity(multipleTrip.id, east.id, SAMPLE_TIME))
        listOf(east, west, south, north).forEachIndexed { index, place ->
            db.tripPlaceDao().insertIgnore(TripPlaceEntity(mapTrip.id, place.id, SAMPLE_TIME + index))
        }
        // 成员顺序与目标日期的出发顺序不同，前一天的安排不得进入当天路线。
        listOf(east, west, north).forEachIndexed { index, place ->
            db.tripPlaceDao().insertIgnore(TripPlaceEntity(navigationTrip.id, place.id, SAMPLE_TIME + index))
        }

        val schedules = listOf(
            sampleSchedule("multiple-east", multipleTrip, east, "2026-12-21", 9 * 60 + 15, 10 * 60 + 20),
            sampleSchedule("map-east", mapTrip, east, "2026-12-23", 9 * 60, 10 * 60),
            sampleSchedule("map-west", mapTrip, west, "2026-12-24", 9 * 60 + 15, 10 * 60 + 20),
            sampleSchedule("map-south", mapTrip, south, "2026-12-24", 13 * 60 + 25, 14 * 60 + 35),
            sampleSchedule("navigation-west", navigationTrip, west, "2026-12-26", 10 * 60, 11 * 60),
            sampleSchedule("navigation-north", navigationTrip, north, "2026-12-27", 9 * 60 + 15, 10 * 60 + 20),
            sampleSchedule("navigation-east", navigationTrip, east, "2026-12-27", 13 * 60 + 25, 14 * 60 + 35),
        )
        schedules.forEach { schedule -> db.scheduleDao().insert(schedule) }
    }
}

private fun samplePlace(
    key: String,
    name: String,
    address: String,
    lat: Double,
    lng: Double,
    categoryId: String,
    order: Int,
    note: String? = null,
    visited: Boolean = false,
): PlaceEntity = PlaceEntity(
    id = "qa-place-$key",
    name = name,
    address = address,
    lat = lat,
    lng = lng,
    categoryId = categoryId,
    iconKey = null,
    color = null,
    note = note,
    source = PlaceEntity.SOURCE_MAP_PICK,
    poiUid = null,
    province = "上海市",
    city = "上海",
    visited = visited,
    visitedAt = SAMPLE_TIME.takeIf { visited },
    createdAt = SAMPLE_TIME + order,
    updatedAt = SAMPLE_TIME + order,
)

private fun sampleTrip(key: String, name: String, start: String, end: String = start): TripEntity = TripEntity(
    id = "qa-trip-$key",
    name = name,
    startDate = start,
    endDate = end,
    createdAt = SAMPLE_TIME,
    updatedAt = SAMPLE_TIME,
)

private fun sampleSchedule(
    key: String,
    trip: TripEntity,
    place: PlaceEntity,
    day: String,
    startMin: Int,
    endMin: Int,
): ScheduleEntity = ScheduleEntity(
    id = "qa-schedule-$key",
    tripId = trip.id,
    placeId = place.id,
    planDate = day,
    startMin = startMin,
    endMin = endMin,
    createdAt = SAMPLE_TIME,
    updatedAt = SAMPLE_TIME,
)
