package com.seemantgeolabs.xpsleep.platform

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts

/** Limit Android's picker to on-device documents. Keep access scoped to the chosen file. */
sealed class LocalDocument<I>(private val picker: ActivityResultContract<I, Uri?>) : ActivityResultContract<I, Uri?>() {
    override fun createIntent(context: Context, input: I): Intent =
        picker.createIntent(context, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
            .addCategory(Intent.CATEGORY_OPENABLE)

    override fun parseResult(resultCode: Int, intent: Intent?): Uri? =
        picker.parseResult(resultCode, intent)?.takeIf { it.scheme == "content" && !it.authority.isNullOrBlank() }
}

class OpenLocalDocument : LocalDocument<Array<String>>(ActivityResultContracts.OpenDocument())
class SaveLocalDocument(type: String) : LocalDocument<String>(ActivityResultContracts.CreateDocument(type))
