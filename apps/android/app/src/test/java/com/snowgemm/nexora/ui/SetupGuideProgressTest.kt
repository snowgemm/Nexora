package com.snowgemm.nexora.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupGuideProgressTest {
    @Test
    fun reportsNoCompletedStepsForFreshInstall() {
        val progress = SetupGuideProgress(
            gameDetectionChecked = false,
            worldsFolderConnected = false,
            backupSourceConnected = false
        )

        assertEquals(0, progress.completedSteps)
        assertEquals(3, progress.totalSteps)
        assertEquals(0f, progress.fraction)
        assertFalse(progress.fraction > 0f)
    }

    @Test
    fun countsOnlyVerifiedSetupSteps() {
        val progress = SetupGuideProgress(
            gameDetectionChecked = true,
            worldsFolderConnected = false,
            backupSourceConnected = true
        )

        assertEquals(2, progress.completedSteps)
        assertEquals(2f / 3f, progress.fraction, 0.0001f)
    }

    @Test
    fun reportsAllStepsComplete() {
        val progress = SetupGuideProgress(
            gameDetectionChecked = true,
            worldsFolderConnected = true,
            backupSourceConnected = true
        )

        assertEquals(progress.totalSteps, progress.completedSteps)
        assertTrue(progress.fraction == 1f)
    }
}
