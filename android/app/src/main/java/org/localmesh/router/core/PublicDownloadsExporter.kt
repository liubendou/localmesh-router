package org.localmesh.router.core

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.compose.runtime.Immutable
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import java.io.File
import java.util.Locale
import java.util.UUID

@Immutable
data class ReceivedFileItem(
    val name: String,
    val sizeBytes: Long,
    val modifiedMs: Long,
    val sourceTag: String,
    val publicUri: String? = null,
    val mimeType: String = "*/*",
)

data class AirdropImportResult(
    val savedCount: Int,
    val firstFileName: String? = null,
    val error: String? = null,
)

/**
 * Exports received files from app-private `receive_dir` & `receive_dir/airdrop/`
 * into the user-visible public `Downloads/LocalMesh` directory via `MediaStore.Downloads`
 * (zero storage permission needed on Android 10–16).
 */
object PublicDownloadsExporter {

    private const val PREFS_NAME = "localmesh_export_index"
    private const val PUBLIC_SUBDIR = "LocalMesh"
    private const val MAX_SINGLE_FILE_BYTES = 512L * 1024L * 1024L // 512 MiB safety guard

    fun resolveReceiveDir(context: Context): File =
        File(context.getExternalFilesDir(null) ?: context.filesDir, "LocalMeshReceived").apply { mkdirs() }

    fun resolveAirdropDir(context: Context): File =
        File(resolveReceiveDir(context), "airdrop").apply { mkdirs() }

    fun exportAndListReceivedFiles(context: Context): ImmutableList<ReceivedFileItem> {
        val receiveDir = resolveReceiveDir(context)
        val airdropDir = File(receiveDir, "airdrop")
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        val candidates = ArrayList<Pair<File, String>>()
        collectEligibleFiles(receiveDir, "LocalMesh", candidates)
        collectEligibleFiles(airdropDir, "空投墙", candidates)

        if (candidates.isEmpty()) return persistentListOf()

        val sorted = candidates.sortedByDescending { it.first.lastModified() }.take(60)
        val editor = prefs.edit()
        var prefsDirty = false

        val items = sorted.map { (file, sourceTag) ->
            val key = dedupKey(file.name, file.length())
            val mime = guessMimeType(file.name)
            var savedUri = prefs.getString(key, null)

            if (savedUri.isNullOrBlank() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                savedUri = exportFileToMediaStore(context, file, mime)
                if (!savedUri.isNullOrBlank()) {
                    editor.putString(key, savedUri)
                    prefsDirty = true
                }
            }

            ReceivedFileItem(
                name = file.name,
                sizeBytes = file.length(),
                modifiedMs = file.lastModified(),
                sourceTag = sourceTag,
                publicUri = savedUri,
                mimeType = mime,
            )
        }

        if (prefsDirty) {
            editor.apply()
        }
        return items.toImmutableList()
    }

    fun saveSharedContentToAirdrop(
        context: Context,
        uris: List<Uri>,
        sharedText: String?,
    ): AirdropImportResult {
        val airdropDir = resolveAirdropDir(context)
        var saved = 0
        var firstName: String? = null
        var lastError: String? = null

        for ((idx, uri) in uris.withIndex()) {
            try {
                val rawName = resolveDisplayName(context, uri) ?: "shared_${System.currentTimeMillis()}_${idx + 1}"
                val safeName = sanitizeDropFileName(rawName)
                val target = resolveUniqueTarget(airdropDir, safeName)
                var copiedBytes = 0L
                val stream = context.contentResolver.openInputStream(uri)
                if (stream == null) {
                    lastError = "无法读取分享文件：$safeName"
                    continue
                }
                stream.use { input ->
                    target.outputStream().use { output ->
                        val buffer = ByteArray(16 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            copiedBytes += read
                            if (copiedBytes > MAX_SINGLE_FILE_BYTES) {
                                throw IllegalStateException("单个文件超过 512 MB 安全上限")
                            }
                            output.write(buffer, 0, read)
                        }
                    }
                }
                if (firstName == null) firstName = target.name
                saved++
            } catch (e: Exception) {
                lastError = e.message ?: e.javaClass.simpleName
            }
        }

        if (!sharedText.isNullOrBlank() && uris.isEmpty()) {
            try {
                val name = "剪贴板_${System.currentTimeMillis() % 100000}.txt"
                val target = resolveUniqueTarget(airdropDir, name)
                target.writeText(sharedText, Charsets.UTF_8)
                firstName = target.name
                saved++
            } catch (e: Exception) {
                lastError = e.message ?: e.javaClass.simpleName
            }
        }

        return AirdropImportResult(
            savedCount = saved,
            firstFileName = firstName,
            error = if (saved == 0) lastError else null,
        )
    }

    fun dedupKey(name: String, sizeBytes: Long): String = "${name.trim()}:$sizeBytes"

    fun sanitizeDropFileName(raw: String): String {
        val base = File(raw).name
            .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_")
            .trim()
            .trimStart('.')
            .take(120)
        return base.ifBlank { "file_${UUID.randomUUID().toString().take(8)}" }
    }

    private fun collectEligibleFiles(dir: File, tag: String, out: MutableList<Pair<File, String>>) {
        if (!dir.exists() || !dir.isDirectory) return
        val children = dir.listFiles() ?: return
        for (file in children) {
            if (!file.isFile) continue
            val name = file.name
            if (name.startsWith(".") || name.endsWith(".part") || name.endsWith(".lmeshmeta")) continue
            if (file.length() <= 0L) continue
            out.add(file to tag)
        }
    }

    private fun exportFileToMediaStore(context: Context, source: File, mimeType: String): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        return runCatching {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, sanitizeDropFileName(source.name))
                put(MediaStore.Downloads.MIME_TYPE, mimeType)
                put(
                    MediaStore.Downloads.RELATIVE_PATH,
                    "${Environment.DIRECTORY_DOWNLOADS}/$PUBLIC_SUBDIR",
                )
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
            try {
                resolver.openOutputStream(uri)?.use { out ->
                    source.inputStream().use { input ->
                        input.copyTo(out)
                    }
                } ?: run {
                    resolver.delete(uri, null, null)
                    return null
                }
                val done = ContentValues().apply {
                    put(MediaStore.Downloads.IS_PENDING, 0)
                }
                resolver.update(uri, done, null, null)
                uri.toString()
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw e
            }
        }.getOrNull()
    }

    private fun resolveUniqueTarget(dir: File, safeName: String): File {
        var target = File(dir, safeName)
        if (!target.exists()) return target
        val dot = safeName.lastIndexOf('.')
        val stem = if (dot > 0) safeName.substring(0, dot) else safeName
        val ext = if (dot > 0) safeName.substring(dot) else ""
        var counter = 1
        while (target.exists() && counter < 200) {
            target = File(dir, "${stem}_$counter$ext")
            counter++
        }
        return target
    }

    private fun resolveDisplayName(context: Context, uri: Uri): String? {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) return cursor.getString(idx)
                    }
                }
        }
        return uri.lastPathSegment
    }

    private fun guessMimeType(fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.US)
        if (ext.isEmpty()) return "application/octet-stream"
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }
}
