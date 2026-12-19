package com.example.domain

import android.content.Context
import java.io.File

/**
 * Stored file references (song audio, cover art) are kept relative to the
 * app's files directory, e.g. `imported_audio/local_123_track.mp3` or
 * `covers/cover_neon_123.png`. Absolute paths embed the device/user profile
 * (`/data/user/0/<package>/files/...`) and break when data is restored on
 * another device, even when the files themselves were backed up.
 *
 * [resolve] also repairs legacy absolute paths: if the stored file no longer
 * exists at its recorded location but the part after `/files/` exists under
 * the current files directory, that file is used.
 */
object AppPaths {

    /** Path of [file] relative to [filesDir], or its absolute path if outside it. */
    fun relativeToFilesDir(filesDir: File, file: File): String {
        val base = filesDir.absolutePath.trimEnd('/')
        val path = file.absolutePath
        return if (path.startsWith("$base/")) path.removePrefix("$base/") else path
    }

    /** Resolves a stored relative or legacy absolute path to a [File]. */
    fun resolve(filesDir: File, storedPath: String): File {
        val asStored = File(storedPath)
        if (!asStored.isAbsolute) return File(filesDir, storedPath)
        if (asStored.exists()) return asStored
        val marker = "/files/"
        val index = storedPath.indexOf(marker)
        if (index >= 0) {
            val repaired = File(filesDir, storedPath.substring(index + marker.length))
            if (repaired.exists()) return repaired
        }
        return asStored
    }

    fun resolve(context: Context, storedPath: String): File =
        resolve(context.filesDir, storedPath)

    fun resolvePath(context: Context, storedPath: String): String =
        resolve(context, storedPath).absolutePath
}
