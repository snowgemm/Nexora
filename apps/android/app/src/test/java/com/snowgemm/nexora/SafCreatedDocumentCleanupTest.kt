package com.snowgemm.nexora

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SafCreatedDocumentCleanupTest {
    @Test
    fun deletesDestinationWhenFailureHappensBeforeExportStarts() {
        var deleteCalls = 0

        val deleted = SafCreatedDocumentCleanup.deleteIfNeeded(
            exportAttempted = false,
            gatewayOwnsCleanup = false
        ) {
            deleteCalls += 1
            true
        }

        assertTrue(deleted)
        assertEquals(1, deleteCalls)
    }

    @Test
    fun deletesDestinationWhenGatewayRejectsRequestBeforeItsCleanupScope() {
        var deleteCalls = 0

        val deleted = SafCreatedDocumentCleanup.deleteIfNeeded(
            exportAttempted = true,
            gatewayOwnsCleanup = false
        ) {
            deleteCalls += 1
            true
        }

        assertTrue(deleted)
        assertEquals(1, deleteCalls)
    }

    @Test
    fun doesNotDeleteAgainWhenGatewayAlreadyHandledPartialExport() {
        var deleteCalls = 0

        val deleted = SafCreatedDocumentCleanup.deleteIfNeeded(
            exportAttempted = true,
            gatewayOwnsCleanup = true
        ) {
            deleteCalls += 1
            true
        }

        assertTrue(deleted)
        assertEquals(0, deleteCalls)
    }

    @Test
    fun reportsIncompleteCleanupWhenProviderCannotDeleteDestination() {
        val deleted = SafCreatedDocumentCleanup.deleteIfNeeded(
            exportAttempted = false,
            gatewayOwnsCleanup = false
        ) {
            false
        }

        assertFalse(deleted)
    }

    @Test
    fun reportsIncompleteCleanupWhenProviderThrows() {
        val deleted = SafCreatedDocumentCleanup.deleteIfNeeded(
            exportAttempted = false,
            gatewayOwnsCleanup = false
        ) {
            throw IOException("provider unavailable")
        }

        assertFalse(deleted)
    }
}
