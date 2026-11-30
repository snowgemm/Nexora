package com.snowgemm.nexora.saf

import android.content.Intent
import org.junit.Assert.assertEquals
import org.junit.Test

class SafPersistedGrantTest {
    @Test
    fun readOnlyUseCaseDoesNotPersistAnUnneededWriteGrant() {
        val result = requestedPersistedModeFlags(
            selectionFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            requireRead = true,
            requireWrite = false
        )

        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, result)
    }

    @Test
    fun writeDestinationPersistsOnlyTheRequestedReadWriteModes() {
        val result = requestedPersistedModeFlags(
            selectionFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            requireRead = true,
            requireWrite = true
        )

        assertEquals(
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            result
        )
    }

    @Test(expected = SecurityException::class)
    fun rejectsMissingReadPermission() {
        requestedPersistedModeFlags(
            selectionFlags = Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            requireRead = true,
            requireWrite = false
        )
    }

    @Test(expected = SecurityException::class)
    fun rejectsMissingWritePermission() {
        requestedPersistedModeFlags(
            selectionFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION,
            requireRead = true,
            requireWrite = true
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsAnEmptyPermissionRequest() {
        requestedPersistedModeFlags(
            selectionFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION,
            requireRead = false,
            requireWrite = false
        )
    }
}
