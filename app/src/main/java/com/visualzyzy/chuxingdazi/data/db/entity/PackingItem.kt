package com.visualzyzy.chuxingdazi.data.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 行程物资清单（§5.2 packing_item 表，DB v10）。
 *
 * 约定：
 * - 按 trip_id 隔离；删行程时由外键 CASCADE 带走该行程全部清单行；
 * - name 已 trim，最长 100 个汉字宽（UI 与仓库共用 NameLimit 宽度口径）；
 * - is_done 状态只属于本机当前准备进度，备份 DTO 不携带；
 * - sort_order = 新增时该行程 max+1，撤销删除时原值恢复，列表按 (sort_order, created_at) 排。
 */
@Entity(
    tableName = "packing_item",
    foreignKeys = [
        ForeignKey(
            entity = TripEntity::class,
            parentColumns = ["id"],
            childColumns = ["trip_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["trip_id", "sort_order"], name = "idx_packing_trip")],
)
data class PackingItemEntity(
    @PrimaryKey
    val id: String,
    @ColumnInfo(name = "trip_id")
    val tripId: String,
    @ColumnInfo(name = "name")
    val name: String,
    @ColumnInfo(name = "is_done")
    val isDone: Boolean,
    @ColumnInfo(name = "sort_order")
    val sortOrder: Int,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long,
)
