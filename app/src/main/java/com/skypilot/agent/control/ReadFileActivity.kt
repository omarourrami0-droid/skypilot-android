package com.skypilot.agent.control

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import kotlinx.coroutines.CompletableDeferred

/**
 * Opens the phone's own file picker for the read_file tool. SkyPilot has no permission for the owner's files: it gets exactly the
 * file that is pressed there, visibly, and only for reading.
 */
class ReadFileActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (state != null) return
        val pick = Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE)
            .putExtra(DocumentsContract.EXTRA_INITIAL_URI, Uri.parse("content://com.android.externalstorage.documents/document/primary%3ADownload"))
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(pick, 1)
        } catch (_: android.content.ActivityNotFoundException) {
            answer(null)
        }
    }

    @Deprecated("The androidx replacement needs a ComponentActivity")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) = answer(data?.data)

    private fun answer(uri: Uri?) {
        picked?.complete(uri)
        finish()
    }

    companion object {
        /** Completed with the chosen file, or with null when the picker was left. */
        @Volatile
        var picked: CompletableDeferred<Uri?>? = null
    }
}
