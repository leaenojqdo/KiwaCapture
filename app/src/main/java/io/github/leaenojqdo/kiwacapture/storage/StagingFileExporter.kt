package io.github.leaenojqdo.kiwacapture.storage

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import io.github.leaenojqdo.kiwacapture.domain.model.StagedFileEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.DigestInputStream
import java.security.MessageDigest

/**
 * Manages KiwaCapture's app-private staging root passed to the Go engine.
 * Never converts or passes SAF `content://` URIs into Go.
 */
class StagingDirectories(val rootDir: File) {
    val completedDir: File get() = File(rootDir, "completed")
    val recoveryDir: File get() = File(rootDir, "recovery")

    fun ensureExists() {
        rootDir.mkdirs()
        completedDir.mkdirs()
        recoveryDir.mkdirs()
    }

    fun resolveSafeFile(entry: StagedFileEntry): File {
        val cleanName = requireSafeBasename(entry.name)
        val baseDir = if (entry.isRecovery) recoveryDir else completedDir
        val canonicalBase = baseDir.canonicalFile
        val target = File(canonicalBase, cleanName).canonicalFile
        val basePrefix = canonicalBase.path.trimEnd(File.separatorChar) + File.separatorChar
        if (!target.path.startsWith(basePrefix)) {
            throw SecurityException("Ruta fuera del directorio de staging: $cleanName")
        }
        return target
    }

    fun totalStagingBytes(): Long {
        if (!rootDir.exists()) return 0L
        return rootDir.walkTopDown()
            .filter { it.isFile }
            .sumOf { it.length() }
    }

    companion object {
        fun forContext(context: Context): StagingDirectories {
            return StagingDirectories(File(context.filesDir, "kiwacapture/staging"))
        }

        fun requireSafeBasename(rawName: String): String {
            val trimmed = rawName.trim()
            if (trimmed.isEmpty() ||
                trimmed == "." ||
                trimmed == ".." ||
                trimmed.contains('/') ||
                trimmed.contains('\\') ||
                trimmed.contains('\u0000')
            ) {
                throw SecurityException("Nombre de archivo no válido: $rawName")
            }
            return trimmed
        }
    }
}

sealed interface ExportTarget {
    data object DefaultMediaStore : ExportTarget
    data class SafTree(val treeUri: Uri, val displayLabel: String) : ExportTarget
}

data class ExportOutcome(
    val fileName: String,
    val destinationUri: Uri,
    val destinationLabel: String,
    val bytesCopied: Long,
    val sha256: String
)

/**
 * Copies closed staging files (completed or recovery) into MediaStore or SAF,
 * verifies exact byte length and SHA-256 read-back digest, and only then invokes
 * the engine's exact-metadata deletion callback. On any failure, source is preserved.
 */
class StagingFileExporter(
    private val context: Context,
    private val staging: StagingDirectories
) {
    suspend fun exportAndVerify(
        entry: StagedFileEntry,
        target: ExportTarget,
        onVerifiedDeleteSource: suspend (name: String, expectedSize: Long, expectedModifiedAt: Long) -> Unit
    ): Result<ExportOutcome> = withContext(Dispatchers.IO) {
        runCatching {
            val sourceFile = staging.resolveSafeFile(entry)
            if (!sourceFile.exists() || !sourceFile.isFile) {
                throw IllegalStateException("El archivo de origen ya no existe en staging: ${entry.name}")
            }
            val actualSize = sourceFile.length()
            if (entry.sizeBytes > 0 && actualSize != entry.sizeBytes) {
                throw IllegalStateException(
                    "El tamaño de origen cambió (esperado=${entry.sizeBytes}, actual=$actualSize)."
                )
            }

            // Always publish ordinary recordings as MKV. The original staging file is
            // untouched until the converted output has been copied and SHA-256 verified.
            val prepared = AndroidRecordingFinalizer.prepare(context, sourceFile)
            try {
                val mimeType = guessMimeType(prepared.displayName)
                val outcome = when (target) {
                    ExportTarget.DefaultMediaStore -> copyToMediaStore(prepared.file, prepared.displayName, mimeType)
                    is ExportTarget.SafTree -> copyToSafTree(prepared.file, target, prepared.displayName, mimeType)
                }

                // Delete the original Go-engine file only after export verification succeeds.
                onVerifiedDeleteSource(entry.name, entry.sizeBytes, entry.modifiedAtNanos)
                outcome
            } finally {
                prepared.temporaryFile?.delete()
            }
        }.onFailure { error ->
            if (error is CancellationException) throw error
        }
    }

    private fun copyToMediaStore(source: File, displayName: String, mimeType: String): ExportOutcome {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Video.Media.MIME_TYPE, mimeType)
            put(MediaStore.Video.Media.RELATIVE_PATH, DEFAULT_RELATIVE_PATH)
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("No se pudo crear la entrada en MediaStore.")

        try {
            val verification = copyAndVerifyStream(
                source = source,
                openOut = {
                    resolver.openOutputStream(uri, "w")
                        ?: throw IllegalStateException("No se pudo abrir flujo de salida en MediaStore.")
                },
                openInForVerify = {
                    resolver.openInputStream(uri)
                        ?: throw IllegalStateException("No se pudo reabrir archivo para verificar SHA-256.")
                }
            )
            val commitValues = ContentValues().apply {
                put(MediaStore.Video.Media.IS_PENDING, 0)
            }
            val publishedRows = resolver.update(uri, commitValues, null, null)
            if (publishedRows != 1) {
                throw IllegalStateException(
                    "MediaStore no confirmó la publicación del archivo (filas actualizadas=$publishedRows)."
                )
            }
            return ExportOutcome(
                fileName = displayName,
                destinationUri = uri,
                destinationLabel = "$DEFAULT_RELATIVE_PATH/$displayName",
                bytesCopied = verification.bytesCopied,
                sha256 = verification.sha256Hex
            )
        } catch (ex: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw ex
        }
    }

    private fun copyToSafTree(
        source: File,
        target: ExportTarget.SafTree,
        displayName: String,
        mimeType: String
    ): ExportOutcome {
        val resolver = context.contentResolver
        val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(
            target.treeUri,
            DocumentsContract.getTreeDocumentId(target.treeUri)
        )
        val createdUri = DocumentsContract.createDocument(resolver, parentDocUri, mimeType, displayName)
            ?: throw IllegalStateException("No se pudo crear el archivo en la carpeta SAF seleccionada.")

        try {
            val verification = copyAndVerifyStream(
                source = source,
                openOut = {
                    resolver.openOutputStream(createdUri, "w")
                        ?: throw IllegalStateException("No se pudo abrir flujo de salida SAF.")
                },
                openInForVerify = {
                    resolver.openInputStream(createdUri)
                        ?: throw IllegalStateException("No se pudo reabrir archivo SAF para verificar SHA-256.")
                }
            )
            return ExportOutcome(
                fileName = displayName,
                destinationUri = createdUri,
                destinationLabel = "${target.displayLabel}/$displayName",
                bytesCopied = verification.bytesCopied,
                sha256 = verification.sha256Hex
            )
        } catch (ex: Throwable) {
            runCatching { DocumentsContract.deleteDocument(resolver, createdUri) }
            throw ex
        }
    }

    fun deletePersistedSafUri(resolver: ContentResolver, uri: Uri) {
        runCatching { DocumentsContract.deleteDocument(resolver, uri) }
    }

    private fun guessMimeType(name: String): String {
        return when (name.substringAfterLast('.', "").lowercase()) {
            "mp4", "m4s" -> "video/mp4"
            "ts" -> "video/mp2t"
            "mkv" -> "video/x-matroska"
            else -> "application/octet-stream"
        }
    }

    companion object {
        const val DEFAULT_RELATIVE_PATH = "Movies/KiwaCapture"

        data class VerificationResult(val bytesCopied: Long, val sha256Hex: String)

        fun copyAndVerifyStream(
            source: File,
            openOut: () -> OutputStream,
            openInForVerify: () -> InputStream
        ): VerificationResult {
            val initialSize = source.length()
            if (initialSize <= 0L) {
                throw IllegalStateException("El archivo de origen está vacío; no se exportará como grabación válida.")
            }
            val initialModifiedAt = source.lastModified()
            val sourceDigest = MessageDigest.getInstance("SHA-256")
            var copied = 0L
            val buffer = ByteArray(64 * 1024)

            FileInputStream(source).use { rawIn ->
                DigestInputStream(rawIn, sourceDigest).use { digestIn ->
                    openOut().use { out ->
                        while (true) {
                            val read = digestIn.read(buffer)
                            when {
                                read < 0 -> break
                                read == 0 -> {
                                    val single = digestIn.read()
                                    if (single < 0) break
                                    out.write(single)
                                    copied++
                                }
                                else -> {
                                    out.write(buffer, 0, read)
                                    copied += read
                                }
                            }
                        }
                        out.flush()
                    }
                }
            }

            if (copied != initialSize ||
                source.length() != initialSize ||
                source.lastModified() != initialModifiedAt
            ) {
                throw IllegalStateException(
                    "El archivo de origen cambió durante la exportación (copiados=$copied, tamaño inicial=$initialSize)."
                )
            }

            val destDigest = MessageDigest.getInstance("SHA-256")
            var verifiedBytes = 0L
            openInForVerify().use { rawDest ->
                DigestInputStream(rawDest, destDigest).use { digestIn ->
                    while (true) {
                        val read = digestIn.read(buffer)
                        when {
                            read < 0 -> break
                            read == 0 -> {
                                val single = digestIn.read()
                                if (single < 0) break
                                verifiedBytes++
                            }
                            else -> verifiedBytes += read
                        }
                    }
                }
            }

            val srcHex = sourceDigest.digest().toHex()
            val dstHex = destDigest.digest().toHex()
            if (verifiedBytes != initialSize || srcHex != dstHex) {
                throw IllegalStateException("La verificación SHA-256 falló; se conserva el archivo de origen.")
            }

            return VerificationResult(bytesCopied = copied, sha256Hex = dstHex)
        }

        private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
    }
}
