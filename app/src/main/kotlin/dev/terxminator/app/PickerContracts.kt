package dev.terxminator.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.result.contract.ActivityResultContracts

/**
 * Selectores del sistema. Con [excludeHome] no ofrecen la carpeta personal: copiarla dentro de sí misma no
 * acabaría nunca, y sobrescribir un archivo con él mismo lo vaciaría.
 */
class PickFiles(private val excludeHome: Boolean) : ActivityResultContracts.OpenMultipleDocuments() {
    override fun createIntent(context: Context, input: Array<String>) = super.createIntent(context, input).excludingHome(excludeHome)
}

class PickFolder(private val excludeHome: Boolean) : ActivityResultContracts.OpenDocumentTree() {
    override fun createIntent(context: Context, input: Uri?) = super.createIntent(context, input).excludingHome(excludeHome)
}

private fun Intent.excludingHome(exclude: Boolean) = putExtra(DocumentsContract.EXTRA_EXCLUDE_SELF, exclude)
