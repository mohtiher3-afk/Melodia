package com.example.domain

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

data class ImportedAudioMetadata(
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
    val mimeType: String,
    val localFile: File,
    val fileUriString: String
)

object LocalAudioImporter {
    private const val TAG = "LocalAudioImporter"
    private const val MAX_GEMINI_AUDIO_BYTES = 14 * 1024 * 1024 // 14 MB limit for inline Gemini payload

    /**
     * Hard cap for a single imported file. Local playback/transcription do
     * not need more than this, and an unbounded copy can fill the device
     * (a mis-picked video or disk image, for example).
     */
    const val MAX_IMPORT_BYTES: Long = 200L * 1024 * 1024

    const val IMPORTED_DIR_NAME = "imported_audio"

    class ImportTooLargeException(limitBytes: Long) :
        IllegalStateException("Audio file is larger than the ${limitBytes / (1024 * 1024)} MB import limit")

    class NotPlayableAudioException :
        IllegalStateException("Selected file is not playable audio")

    /** True when [sizeBytes] is a non-empty import within [MAX_IMPORT_BYTES]. */
    internal fun isImportSizeAllowed(sizeBytes: Long): Boolean =
        sizeBytes in 1..MAX_IMPORT_BYTES

    /**
     * A file counts as playable audio only when the metadata retriever could
     * read a positive duration and did not report a non-audio MIME type.
     */
    internal fun isPlayableAudioMetadata(mimeType: String?, durationMs: Long): Boolean =
        durationMs > 0 && (mimeType.isNullOrBlank() || mimeType.startsWith("audio/", ignoreCase = true))

    /** Content-addressed destination name: identical bytes map to one file. */
    internal fun contentAddressedFileName(sha256Hex: String, extension: String): String =
        "local_$sha256Hex.$extension"

    /**
     * Streams [input] into [tempFile] while hashing, enforcing the size cap
     * during the copy (declared sizes from content providers can lie).
     * Returns the SHA-256 hex digest. On failure the partial temp file is
     * deleted by the caller.
     */
    internal fun copyWithLimitAndHash(
        input: InputStream,
        tempFile: File,
        maxBytes: Long = MAX_IMPORT_BYTES
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        FileOutputStream(tempFile).use { output ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                total += read
                if (total > maxBytes) throw ImportTooLargeException(maxBytes)
                digest.update(buffer, 0, read)
                output.write(buffer, 0, read)
            }
        }
        if (total == 0L) throw NotPlayableAudioException()
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * Moves a validated [tempFile] to its content-addressed destination in
     * [importedDir]. If that file already exists the temp copy is discarded
     * and the existing file is reused, so importing the same audio twice
     * never stores it twice. Returns the destination and whether it was reused.
     */
    internal fun moveToContentAddressedDestination(
        tempFile: File,
        importedDir: File,
        sha256Hex: String,
        extension: String
    ): Pair<File, Boolean> {
        val destination = File(importedDir, contentAddressedFileName(sha256Hex, extension))
        if (destination.exists() && destination.length() > 0) {
            tempFile.delete()
            return destination to true
        }
        if (!tempFile.renameTo(destination)) {
            tempFile.inputStream().use { input ->
                FileOutputStream(destination).use { output -> input.copyTo(output) }
            }
            tempFile.delete()
        }
        return destination to false
    }

    /**
     * Deletes an imported audio file when its song is deleted, unless other
     * songs still reference the same (deduplicated) file. Only files inside
     * the app's imported-audio directory are ever removed; remote URLs and
     * paths elsewhere on disk are left untouched. Returns true if deleted.
     */
    fun deleteImportedFileIfUnreferenced(
        filesDir: File,
        storedPath: String?,
        otherReferenceCount: Int
    ): Boolean {
        if (storedPath.isNullOrBlank() || otherReferenceCount > 0) return false
        if (storedPath.startsWith("http://") || storedPath.startsWith("https://") ||
            storedPath.startsWith("content://")
        ) return false
        val rawPath = storedPath.removePrefix("file://")
        val file = AppPaths.resolve(filesDir, rawPath)
        val importedDir = File(filesDir, IMPORTED_DIR_NAME).canonicalFile
        val canonical = try {
            file.canonicalFile
        } catch (e: Exception) {
            return false
        }
        if (canonical.parentFile != importedDir) return false
        return canonical.exists() && canonical.delete()
    }

    suspend fun importAudio(context: Context, sourceUri: Uri): Result<ImportedAudioMetadata> =
        withContext(Dispatchers.IO) {
            var tempFile: File? = null
            try {
                // 1. Resolve original display name, declared size and MIME type
                var originalName = "track_${UUID.randomUUID()}"
                var hasDisplayName = false
                var mimeTypeFromResolver: String? = null
                var declaredSize: Long? = null
                try {
                    context.contentResolver.query(sourceUri, null, null, null, null)?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                            if (nameIndex != -1) {
                                val resolvedName = cursor.getString(nameIndex)
                                if (!resolvedName.isNullOrBlank()) {
                                    originalName = resolvedName
                                    hasDisplayName = true
                                }
                            }
                            val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                            if (sizeIndex != -1 && !cursor.isNull(sizeIndex)) {
                                declaredSize = cursor.getLong(sizeIndex)
                            }
                        }
                    }
                    mimeTypeFromResolver = context.contentResolver.getType(sourceUri)
                } catch (e: Exception) {
                    Log.w(TAG, "Failed resolving filename from contentResolver", e)
                }

                // Reject oversized files before copying a single byte; the
                // streaming copy enforces the same cap if the size was absent
                // or understated.
                declaredSize?.let { size ->
                    if (size > MAX_IMPORT_BYTES) throw ImportTooLargeException(MAX_IMPORT_BYTES)
                    if (size == 0L) throw NotPlayableAudioException()
                }

                // 2. Stream into a temp file, hashing for deduplication
                val importedDir = File(context.filesDir, IMPORTED_DIR_NAME).apply { mkdirs() }
                val extension = getExtensionFromNameOrMime(originalName, mimeTypeFromResolver)
                val temp = File(importedDir, ".import_${UUID.randomUUID()}.tmp")
                tempFile = temp
                val sha256 = context.contentResolver.openInputStream(sourceUri)?.use { input ->
                    copyWithLimitAndHash(input, temp)
                } ?: throw IllegalStateException("Cannot open input stream for audio URI")

                // 3. Validate the copy is actually playable audio and extract
                // metadata. A renamed non-audio file fails here and leaves
                // nothing behind in app storage.
                var extractedTitle: String? = null
                var extractedArtist: String? = null
                var extractedAlbum: String? = null
                var extractedDurationMs = 0L
                var extractedMime = mimeTypeFromResolver

                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(temp.absolutePath)
                    extractedTitle = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                    extractedArtist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                    extractedAlbum = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)
                    val durationStr = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    extractedDurationMs = durationStr?.toLongOrNull() ?: 0L
                    val metaMime = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE)
                    if (!metaMime.isNullOrBlank()) {
                        extractedMime = metaMime
                    }
                } catch (e: Exception) {
                    throw NotPlayableAudioException()
                } finally {
                    try {
                        retriever.release()
                    } catch (ignored: Exception) {}
                }
                if (!isPlayableAudioMetadata(extractedMime, extractedDurationMs)) {
                    throw NotPlayableAudioException()
                }

                // 4. Deduplicate: identical bytes reuse the existing copy
                val (destinationFile, reused) =
                    moveToContentAddressedDestination(temp, importedDir, sha256, extension)
                tempFile = null
                if (reused) Log.d(TAG, "Import deduplicated to existing ${destinationFile.name}")

                val finalTitle = when {
                    !extractedTitle.isNullOrBlank() -> extractedTitle.trim()
                    hasDisplayName -> originalName.substringBeforeLast(".").replace("_", " ").trim()
                    else -> "Local Audio Track"
                }

                val finalArtist = when {
                    !extractedArtist.isNullOrBlank() -> extractedArtist.trim()
                    else -> "Local Artist"
                }

                val finalMime = normalizeMimeType(extractedMime, extension)

                Result.success(
                    ImportedAudioMetadata(
                        title = finalTitle,
                        artist = finalArtist,
                        album = extractedAlbum ?: "Local Storage",
                        durationMs = extractedDurationMs,
                        mimeType = finalMime,
                        localFile = destinationFile,
                        fileUriString = destinationFile.toURI().toString()
                    )
                )
            } catch (e: Exception) {
                tempFile?.delete()
                Log.e(TAG, "Error importing audio file", e)
                Result.failure(e)
            }
        }

    /**
     * Whether the file is small enough for an inline Gemini multimodal payload.
     * Larger files are still imported and usable locally, but transcription is skipped.
     */
    fun isWithinTranscriptionLimit(file: File): Boolean =
        file.exists() && file.length() in 1..MAX_GEMINI_AUDIO_BYTES.toLong()

    /**
     * Reads up to 14MB of audio bytes and returns Base64 encoded payload suitable for Gemini multimodal input.
     * Returns null for oversized files instead of silently sending a truncated (corrupt) payload.
     */
    suspend fun getBase64AudioPayload(file: File): String? = withContext(Dispatchers.IO) {
        try {
            if (!file.exists() || file.length() == 0L) return@withContext null
            if (file.length() > MAX_GEMINI_AUDIO_BYTES) {
                Log.w(TAG, "Audio file is ${file.length()} bytes, over the $MAX_GEMINI_AUDIO_BYTES inline limit")
                return@withContext null
            }
            val bytesToRead = file.length().toInt()
            val buffer = ByteArray(bytesToRead)
            file.inputStream().use { input ->
                var totalRead = 0
                while (totalRead < bytesToRead) {
                    val read = input.read(buffer, totalRead, bytesToRead - totalRead)
                    if (read <= 0) break
                    totalRead += read
                }
            }
            Base64.encodeToString(buffer, Base64.NO_WRAP)
        } catch (e: Exception) {
            Log.e(TAG, "Failed reading audio bytes for Gemini", e)
            null
        }
    }

    private fun getExtensionFromNameOrMime(name: String, mime: String?): String {
        val nameExt = name.substringAfterLast(".", "").lowercase(Locale.ROOT)
        if (nameExt in listOf("mp3", "wav", "m4a", "aac", "ogg", "flac")) {
            return nameExt
        }
        return when (mime?.lowercase(Locale.ROOT)) {
            "audio/wav", "audio/x-wav" -> "wav"
            "audio/mp4", "audio/m4a", "audio/aac" -> "m4a"
            "audio/ogg", "audio/opus" -> "ogg"
            "audio/flac", "audio/x-flac" -> "flac"
            else -> "mp3"
        }
    }

    private fun normalizeMimeType(mime: String?, extension: String): String {
        if (!mime.isNullOrBlank() && mime.startsWith("audio/")) {
            return mime
        }
        return when (extension.lowercase(Locale.ROOT)) {
            "wav" -> "audio/wav"
            "m4a", "aac" -> "audio/aac"
            "ogg" -> "audio/ogg"
            "flac" -> "audio/flac"
            else -> "audio/mp3"
        }
    }
}
