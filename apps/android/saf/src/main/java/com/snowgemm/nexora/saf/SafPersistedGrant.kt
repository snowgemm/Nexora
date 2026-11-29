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
        private const val MODE_FLAGS =
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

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
            val grantedModeFlags = selection.grantFlags and MODE_FLAGS
            if ((selection.grantFlags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION) == 0) {
                throw SecurityException("The picker did not return a persistable URI grant")
            }
            if (requireRead && (grantedModeFlags and Intent.FLAG_GRANT_READ_URI_PERMISSION) == 0) {
                throw SecurityException("The picker did not grant read access")
            }
            if (requireWrite && (grantedModeFlags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION) == 0) {
                throw SecurityException("The picker did not grant write access")
            }
            if (grantedModeFlags == 0) {
                throw SecurityException("The picker returned no read/write permission")
            }

            val isTree = DocumentsContract.isTreeUri(selection.uri)
            if (requireTree && !isTree) {
                throw IllegalArgumentException("A directory tree URI is required")
            }

            resolver.takePersistableUriPermission(selection.uri, grantedModeFlags)
            return SafPersistedGrant(
                uriString = selection.uri.toString(),
                modeFlags = grantedModeFlags,
                isTree = isTree
            )
        }
    }
}
