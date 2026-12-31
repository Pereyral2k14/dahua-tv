package com.dahuatv.viewer.ui

enum class GridMode(
    val cameraCount: Int,
    val columns: Int,
    val rows: Int,
    val label: String
) {
    SINGLE(cameraCount = 1, columns = 1, rows = 1, label = "1 Cám"),
    QUAD(cameraCount = 4, columns = 2, rows = 2, label = "4 Cám"),
    EIGHT(cameraCount = 8, columns = 3, rows = 3, label = "8 Cám"),
    SIXTEEN(cameraCount = 16, columns = 4, rows = 4, label = "16 Cám");

    companion object {
        fun fromName(name: String): GridMode {
            return entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: QUAD
        }
    }
}
