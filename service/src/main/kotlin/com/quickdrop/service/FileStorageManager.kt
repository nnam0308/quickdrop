package com.quickdrop.service

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.documentfile.provider.DocumentFile
import java.io.BufferedOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.DigestOutputStream
import java.security.MessageDigest

/**
 * Handles saving received files to MediaStore (`Downloads/QuickDrop` by default) or
 * user-selected SAF directory tree while preserving nested folder structures.
 * Also traverses selected URIs/folders for sending.
 */
class FileStorageManager(private val context: Context) {

    data class SavedFileResult(
        val uri: Uri,
        val sha256Hex: String,
        val bytesWritten: Long,
    )

    /**
     * Incremental disk writer that streams chunks directly to SAF or MediaStore while
     * computing SHA-256 on the fly, keeping JVM heap usage constant regardless of file size.
     */
    class StreamingFileWriter internal constructor(
        private val uri: Uri,
        private val rawOut: BufferedOutputStream,
        private val digest: MessageDigest,
        private val counting: CountingOutputStream,
        private val onFinish: () -> Unit,
        private val onAbort: () -> Unit,
    ) {
        private var closed = false

        fun write(bytes: ByteArray) {
            if (bytes.isEmpty() || closed) return
            counting.write(bytes, 0, bytes.size)
        }

        fun finish(): SavedFileResult {
            check(!closed) { "StreamingFileWriter already closed" }
            closed = true
            try {
                counting.flush()
                rawOut.flush()
                counting.close()
                onFinish()
            } catch (t: Throwable) {
                runCatching { onAbort() }
                throw t
            }
            return SavedFileResult(uri, digest.digest().joinToString("") { "%02x".format(it) }, counting.bytesWritten)
        }

        fun abort() {
            if (closed) return
            closed = true
            runCatching { counting.close() }
            runCatching { onAbort() }
        }
    }

    fun openStreamingWriter(
        fileName: String,
        mimeType: String,
        parentFolder: String,
        safTreeUriString: String?,
    ): StreamingFileWriter {
        val safeName = sanitizeSegment(fileName).ifBlank { "file_${System.currentTimeMillis()}" }
        val cleanFolder = parentFolder
            .split('/', '\\')
            .map { sanitizeSegment(it) }
            .filter { it.isNotBlank() && it != "." && it != ".." }
            .joinToString("/")

        if (!safTreeUriString.isNullOrBlank()) {
            val safWriter = openSafStreamingWriter(safTreeUriString, safeName, mimeType, cleanFolder)
            if (safWriter != null) return safWriter
        }
        return openMediaStoreStreamingWriter(safeName, mimeType, cleanFolder)
    }

    private fun openSafStreamingWriter(
        treeUriString: String,
        fileName: String,
        mimeType: String,
        relativeFolder: String,
    ): StreamingFileWriter? {
        return runCatching {
            val root = DocumentFile.fromTreeUri(context, Uri.parse(treeUriString)) ?: return null
            var targetDir = root
            if (relativeFolder.isNotEmpty()) {
                for (segment in relativeFolder.split('/')) {
                    targetDir = targetDir.findFile(segment)?.takeIf { it.isDirectory }
                        ?: targetDir.createDirectory(segment)
                        ?: return null
                }
            }
            val safeMime = mimeType.ifBlank { "application/octet-stream" }
            val fileDoc = targetDir.createFile(safeMime, fileName) ?: return null
            val rawOut = context.contentResolver.openOutputStream(fileDoc.uri) ?: run {
                runCatching { fileDoc.delete() }
                return null
            }
            val buffered = BufferedOutputStream(rawOut, STREAM_BUFFER_BYTES)
            val digest = MessageDigest.getInstance("SHA-256")
            val counting = CountingOutputStream(DigestOutputStream(buffered, digest))
            StreamingFileWriter(
                uri = fileDoc.uri,
                rawOut = buffered,
                digest = digest,
                counting = counting,
                onFinish = {},
                onAbort = { fileDoc.delete() },
            )
        }.getOrNull()
    }

    private fun openMediaStoreStreamingWriter(
        fileName: String,
        mimeType: String,
        relativeFolder: String,
    ): StreamingFileWriter {
        val resolver = context.contentResolver
        val basePath = Environment.DIRECTORY_DOWNLOADS + "/QuickDrop" +
            if (relativeFolder.isNotEmpty()) "/$relativeFolder" else ""
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, mimeType.ifBlank { "application/octet-stream" })
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Downloads.RELATIVE_PATH, basePath)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: error("Unable to create MediaStore entry for $fileName")
        val rawOut = resolver.openOutputStream(uri) ?: run {
            runCatching { resolver.delete(uri, null, null) }
            error("Unable to open output stream for $uri")
        }
        val buffered = BufferedOutputStream(rawOut, STREAM_BUFFER_BYTES)
        val digest = MessageDigest.getInstance("SHA-256")
        val counting = CountingOutputStream(DigestOutputStream(buffered, digest))
        return StreamingFileWriter(
            uri = uri,
            rawOut = buffered,
            digest = digest,
            counting = counting,
            onFinish = {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val doneValues = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
                    resolver.update(uri, doneValues, null, null)
                }
            },
            onAbort = {
                resolver.delete(uri, null, null)
            },
        )
    }

    fun saveStream(
        fileName: String,
        mimeType: String,
        parentFolder: String,
        safTreeUriString: String?,
        writer: (OutputStream) -> Unit,
    ): SavedFileResult {
        val safeName = sanitizeSegment(fileName).ifBlank { "file_${System.currentTimeMillis()}" }
        val cleanFolder = parentFolder
            .split('/', '\\')
            .map { sanitizeSegment(it) }
            .filter { it.isNotBlank() && it != "." && it != ".." }
            .joinToString("/")

        if (!safTreeUriString.isNullOrBlank()) {
            val saved = saveToSaf(safTreeUriString, safeName, mimeType, cleanFolder, writer)
            if (saved != null) return saved
        }
        return saveToMediaStore(safeName, mimeType, cleanFolder, writer)
    }

    private fun saveToSaf(
        treeUriString: String,
        fileName: String,
        mimeType: String,
        relativeFolder: String,
        writer: (OutputStream) -> Unit,
    ): SavedFileResult? {
        return runCatching {
            val root = DocumentFile.fromTreeUri(context, Uri.parse(treeUriString)) ?: return null
            var targetDir = root
            if (relativeFolder.isNotEmpty()) {
                for (segment in relativeFolder.split('/')) {
                    targetDir = targetDir.findFile(segment)?.takeIf { it.isDirectory }
                        ?: targetDir.createDirectory(segment)
                        ?: return null
                }
            }
            val safeMime = mimeType.ifBlank { "application/octet-stream" }
            val fileDoc = targetDir.createFile(safeMime, fileName) ?: return null
            val digest = MessageDigest.getInstance("SHA-256")
            var total = 0L
            context.contentResolver.openOutputStream(fileDoc.uri)?.use { rawOut ->
                val counting = CountingOutputStream(DigestOutputStream(rawOut, digest))
                writer(counting)
                counting.flush()
                total = counting.bytesWritten
            } ?: return null
            SavedFileResult(fileDoc.uri, digest.digest().toHex(), total)
        }.getOrNull()
    }

    private fun saveToMediaStore(
        fileName: String,
        mimeType: String,
        relativeFolder: String,
        writer: (OutputStream) -> Unit,
    ): SavedFileResult {
        val resolver = context.contentResolver
        val basePath = Environment.DIRECTORY_DOWNLOADS + "/QuickDrop" +
            if (relativeFolder.isNotEmpty()) "/$relativeFolder" else ""
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, mimeType.ifBlank { "application/octet-stream" })
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Downloads.RELATIVE_PATH, basePath)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: error("Unable to create MediaStore entry for $fileName")
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        try {
            resolver.openOutputStream(uri)?.use { rawOut ->
                val counting = CountingOutputStream(DigestOutputStream(rawOut, digest))
                writer(counting)
                counting.flush()
                total = counting.bytesWritten
            } ?: error("Unable to open output stream for $uri")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val doneValues = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
                resolver.update(uri, doneValues, null, null)
            }
        } catch (t: Throwable) {
            resolver.delete(uri, null, null)
            throw t
        }
        return SavedFileResult(uri, digest.digest().toHex(), total)
    }

    fun resolveDocumentUri(uri: Uri, parentFolder: String = ""): SelectedShareItem {
        val resolver = context.contentResolver
        var name = "shared_file"
        var size = 0L
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (nameIdx >= 0 && !cursor.isNull(nameIdx)) name = cursor.getString(nameIdx)
                if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) size = cursor.getLong(sizeIdx)
            }
        }
        val mime = resolver.getType(uri)
            ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
            ?: "application/octet-stream"
        return SelectedShareItem(
            uri = uri,
            displayName = name,
            sizeBytes = size.coerceAtLeast(0L),
            mimeType = mime,
            parentFolder = parentFolder,
        )
    }

    fun resolveFolderTree(treeUri: Uri): List<SelectedShareItem> {
        val root = DocumentFile.fromTreeUri(context, treeUri) ?: return emptyList()
        val result = mutableListOf<SelectedShareItem>()
        val rootName = root.name?.let(::sanitizeSegment).orEmpty()
        fun walk(dir: DocumentFile, relativePath: String) {
            dir.listFiles().forEach { entry ->
                val entryName = entry.name?.let(::sanitizeSegment).orEmpty()
                if (entry.isDirectory) {
                    val nextPath = if (relativePath.isEmpty()) entryName else "$relativePath/$entryName"
                    walk(entry, nextPath)
                } else if (entry.isFile) {
                    val mime = entry.type
                        ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(entryName.substringAfterLast('.', "").lowercase())
                        ?: "application/octet-stream"
                    result.add(
                        SelectedShareItem(
                            uri = entry.uri,
                            displayName = entryName.ifBlank { "file" },
                            sizeBytes = entry.length().coerceAtLeast(0L),
                            mimeType = mime,
                            parentFolder = relativePath,
                        )
                    )
                }
            }
        }
        walk(root, rootName)
        return result
    }

    fun openInputStream(uri: Uri): InputStream? = context.contentResolver.openInputStream(uri)

    fun createOpenFileIntent(file: CompletedFileRef): Intent {
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(file.uri, file.mimeType.ifBlank { "*/*" })
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    private fun sanitizeSegment(raw: String): String =
        raw.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim()

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    internal class CountingOutputStream(private val delegate: OutputStream) : OutputStream() {
        var bytesWritten: Long = 0L
            private set

        override fun write(b: Int) {
            delegate.write(b)
            bytesWritten++
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            delegate.write(b, off, len)
            bytesWritten += len
        }

        override fun flush() = delegate.flush()
        override fun close() = delegate.close()
    }

    companion object {
        private const val STREAM_BUFFER_BYTES = 32 * 1024
    }
}
