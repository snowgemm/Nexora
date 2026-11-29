package com.snowgemm.nexora.saf

import org.junit.Test

class SafImportLimitsTest {
    @Test
    fun defaultLimitsAreValid() {
        SafImportLimits().validate()
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsZeroEntryCount() {
        SafImportLimits(maxEntries = 0).validate()
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsFileLimitGreaterThanEntryLimit() {
        SafImportLimits(maxEntries = 10, maxFiles = 11).validate()
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsLimitsAboveCoreCeilings() {
        SafImportLimits(maxTotalBytes = 4L * 1024 * 1024 * 1024).validate()
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsExcessiveDirectoryDepth() {
        SafImportLimits(maxDepth = 129).validate()
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsExcessiveFreeSpaceReserve() {
        SafImportLimits(minFreeSpaceBytes = 2L * 1024 * 1024 * 1024).validate()
    }
}
