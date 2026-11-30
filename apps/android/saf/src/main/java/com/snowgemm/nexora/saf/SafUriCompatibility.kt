package com.snowgemm.nexora.saf

import android.net.Uri

/**
 * Matches the Android framework tree-URI path check without requiring API 24.
 */
internal fun Uri.isTreeDocumentUri(): Boolean =
    isTreeDocumentPath(pathSegments)

internal fun isTreeDocumentPath(pathSegments: List<String>): Boolean =
    pathSegments.size >= 2 && pathSegments[0] == "tree"
