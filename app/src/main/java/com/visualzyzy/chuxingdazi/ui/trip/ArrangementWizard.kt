package com.visualzyzy.chuxingdazi.ui.trip

import com.visualzyzy.chuxingdazi.data.db.entity.PlaceEntity

internal data class ArrangementWizard(
    private val places: List<PlaceEntity>,
    private val index: Int = 0,
) {
    val current: PlaceEntity get() = places[index]
    val progress: String get() = "第 ${index + 1} 项，共 ${places.size} 项"

    fun finish(placeId: String, completed: Boolean): ArrangementWizard? = when {
        current.id != placeId || !completed -> this
        index + 1 < places.size -> copy(index = index + 1)
        else -> null
    }
}
