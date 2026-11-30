package com.snowgemm.nexora.saf

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import androidx.activity.result.contract.ActivityResultContract

data class SafPickerSelection(
    val uri: Uri,
    val grantFlags: Int
)

data class CreateDocumentRequest(
    val displayName: String,
    val mimeType: String = "application/zip"
)

/** Opens the system folder picker and preserves its returned read/write grant flags. */
class PickTreeContract : ActivityResultContract<Uri?, SafPickerSelection?>() {
    override fun createIntent(context: Context, input: Uri?): Intent {
        return Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
            )
            if (input != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                putExtra(DocumentsContract.EXTRA_INITIAL_URI, input)
            }
        }
    }

    override fun parseResult(resultCode: Int, intent: Intent?): SafPickerSelection? {
        if (resultCode != Activity.RESULT_OK) return null
        val uri = intent?.data ?: return null
        return SafPickerSelection(uri, intent.flags)
    }
}

/** Opens one existing document for import. The request is read-only. */
class PickDocumentContract : ActivityResultContract<Array<String>, SafPickerSelection?>() {
    override fun createIntent(context: Context, input: Array<String>): Intent {
        val mimeTypes = input.filter(String::isNotBlank).distinct()
        return Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = if (mimeTypes.size == 1) mimeTypes.single() else "*/*"
            if (mimeTypes.size > 1) {
                putExtra(Intent.EXTRA_MIME_TYPES, mimeTypes.toTypedArray())
            }
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            )
        }
    }

    override fun parseResult(resultCode: Int, intent: Intent?): SafPickerSelection? {
        if (resultCode != Activity.RESULT_OK) return null
        val uri = intent?.data ?: return null
        return SafPickerSelection(uri, intent.flags)
    }
}

/** Opens the system document picker and allows one or more APK documents. */
class PickDocumentsContract : ActivityResultContract<Array<String>, List<SafPickerSelection>?>() {
    override fun createIntent(context: Context, input: Array<String>): Intent {
        val mimeTypes = input.filter(String::isNotBlank).distinct()
        return Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = if (mimeTypes.size == 1) mimeTypes.single() else "*/*"
            if (mimeTypes.size > 1) {
                putExtra(Intent.EXTRA_MIME_TYPES, mimeTypes.toTypedArray())
            }
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            )
        }
    }

    override fun parseResult(
        resultCode: Int,
        intent: Intent?
    ): List<SafPickerSelection>? {
        if (resultCode != Activity.RESULT_OK || intent == null) return null
        val uris = LinkedHashSet<Uri>()
        val clipData = intent.clipData
        if (clipData != null) {
            for (index in 0 until clipData.itemCount) {
                clipData.getItemAt(index).uri?.let(uris::add)
            }
        }
        intent.data?.let(uris::add)
        if (uris.isEmpty()) return null
        return uris.map { uri -> SafPickerSelection(uri, intent.flags) }
    }
}

/** Opens the system Save As picker and returns the URI and write-grant flags. */
class CreateDocumentContract : ActivityResultContract<CreateDocumentRequest, SafPickerSelection?>() {
    override fun createIntent(context: Context, input: CreateDocumentRequest): Intent {
        require(input.displayName.isNotBlank()) { "A suggested document name is required" }
        require(input.mimeType.isNotBlank()) { "A MIME type is required" }
        PortableDocumentName.validateSegment(input.displayName)
        return Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = input.mimeType
            putExtra(Intent.EXTRA_TITLE, input.displayName)
            addFlags(
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            )
        }
    }

    override fun parseResult(resultCode: Int, intent: Intent?): SafPickerSelection? {
        if (resultCode != Activity.RESULT_OK) return null
        val uri = intent?.data ?: return null
        return SafPickerSelection(uri, intent.flags)
    }
}
