package com.dahuatv.viewer.data

import com.dahuatv.viewer.ui.GridMode
import java.util.UUID

data class CameraSlotRef(
    val dvrId: String,
    val channel: Int
)

data class CustomView(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val gridMode: GridMode = GridMode.QUAD,
    val slots: List<CameraSlotRef?> = List(gridMode.cameraCount) { null }
) {
    fun normalizedSlots(): List<CameraSlotRef?> {
        val count = gridMode.cameraCount
        return List(count) { idx -> slots.getOrNull(idx) }
    }

    fun activeCameraCount(validDvrIds: Set<String>): Int {
        return normalizedSlots().count { it != null && it.dvrId in validDvrIds }
    }
}
