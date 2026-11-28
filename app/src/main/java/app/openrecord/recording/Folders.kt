package app.openrecord.recording

import android.net.Uri
import android.provider.DocumentsContract

/** Storage locations and SAF helpers for OpenRecord. */
object Folders {
    const val APP = "OpenRecord"
    const val VIDEO_REL = "Movies/$APP"
    const val AUDIO_REL = "Music/$APP"

    fun pretty(tree: Uri): String {
        val id = try { DocumentsContract.getTreeDocumentId(tree) } catch (_: Exception) { return tree.toString() }
        val i = id.indexOf(':')
        if (i < 0) return id
        val volume = id.substring(0, i)
        val path = id.substring(i + 1)
        val label = if (volume == "primary") "Internal storage" else "SD card ($volume)"
        return if (path.isEmpty()) label else "$label/$path"
    }
}
