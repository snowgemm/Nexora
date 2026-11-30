package com.snowgemm.nexora.saf

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import java.io.IOException

/**
 * A persisted Android URI permission. Store uriString and modeFlags in app settings;
 * the actual grant remains managed by Android and can still be revoked by the provider/user.
 */
data class SafPersistedGrant(
    val uriString: String,
    val modeFlags: Int,
    val isTree: Boolean
) {
    val uri: Uri
        get() = Uri.parse(uriString)

    fun hasPersistedAccess(
        resolver: ContentResolver,
        requireRead: Boolean = true,
        requireWrite: Boolean = false
    ): Boolean {
        return resolver.persistedUriPermissions.any { permission ->
            permission.uri == uri &&
                (!requireRead || permission.isReadPermission) &&
                (!requireWrite || permission.isWritePermission)
        }
    }

    fun requirePersistedAccess(
        resolver: ContentResolver,
        requireRead: Boolean = true,
        requireWrite: Boolean = false
    ) {
        if (!hasPersistedAccess(resolver, requireRead, requireWrite)) {
            throw IOException("The saved Android document permission is no longer available")
        }
    }

    fun release(resolver: ContentResolver) {
        resolver.releasePersistableUriPermission(uri, modeFlags)
    }

    companion object {
        @JvmStatic
        fun persist(
            resolver: ContentResolver,
            selection: SafPickerSelection,
            requireRead: Boolean = true,
            requireWrite: Boolean = false,
            requireTree: Boolean = false
        ): SafPersistedGrant {
            if (selection.uri.scheme != "content") {
                throw IllegalArgumentException("Only Android content:// URIs can be persisted")
            }
            if ((selection.grantFlags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION) == 0) {
                throw SecurityException("The picker did not return a persistable URI grant")
            }
            val persistedModeFlags = requestedPersistedModeFlags(
                selectionFlags = selection.grantFlags,
                requireRead = requireRead,
                requireWrite = requireWrite
            )

            val isTree = DocumentsContract.isTreeUri(selection.uri)
            if (requireTree && !isTree) {
                throw IllegalArgumentException("A directory tree URI is required")
            }

            resolver.takePersistableUriPermission(selection.uri, persistedModeFlags)
            return SafPersistedGrant(
                uriString = selection.uri.toString(),
                modeFlags = persistedModeFlags,
                isTree = isTree
            )
        }
    }
}

internal fun requestedPersistedModeFlags(
    selectionFlags: Int,
    requireRead: Boolean,
    requireWrite: Boolean
): Int {
    if (!requireRead && !requireWrite) {
        throw IllegalArgumentException("At least one persisted access mode is required")
    }
    if (requireRead &&
        (selectionFlags and Intent.FLAG_GRANT_READ_URI_PERMISSION) == 0
    ) {
        throw SecurityException("The picker did not grant read access")
    }
    if (requireWrite &&
        (selectionFlags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION) == 0
    ) {
        throw SecurityException("The picker did not grant write access")
    }

    return (if (requireRead) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0) or
        (if (requireWrite) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
}
