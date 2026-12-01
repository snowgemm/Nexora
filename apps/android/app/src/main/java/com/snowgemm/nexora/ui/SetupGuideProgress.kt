package com.snowgemm.nexora.ui

internal data class SetupGuideProgress(
    val gameDetectionChecked: Boolean,
    val worldsFolderConnected: Boolean,
    val backupSourceConnected: Boolean
) {
    val completedSteps: Int
        get() = listOf(
            gameDetectionChecked,
            worldsFolderConnected,
            backupSourceConnected
        ).count { it }

    val totalSteps: Int = 3
    val fraction: Float
        get() = completedSteps.toFloat() / totalSteps
}
