package io.github.leaenojqdo.kiwacapture.storage

import android.content.Context
import android.os.StatFs
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.FFprobeKit
import com.arthenica.ffmpegkit.ReturnCode
import org.json.JSONObject
import java.io.File
import java.util.Locale

internal data class PreparedRecording(
    val file: File,
    val displayName: String,
    val temporaryFile: File?
)

/**
 * Converts completed MPEG-TS/fMP4 recordings into a single Matroska container.
 * Streams are copied bit-for-bit: no video/audio encoder is invoked.
 */
internal object AndroidRecordingFinalizer {
    fun prepare(context: Context, source: File): PreparedRecording {
        val displayName = outputNameFor(source.name)
        if (displayName == source.name) {
            return PreparedRecording(source, displayName, null)
        }

        if (!source.isFile || source.length() <= 0L) {
            throw IllegalStateException("La grabación de origen está vacía o no existe.")
        }
        val requiredSpace = source.length() + MIN_FREE_SPACE_BYTES
        val availableSpace = StatFs(context.cacheDir.absolutePath).availableBytes
        if (availableSpace < requiredSpace) {
            throw IllegalStateException(
                "Espacio insuficiente para remuxear a MKV: se necesitan aproximadamente $requiredSpace bytes libres."
            )
        }

        val temporary = File.createTempFile("kiwacapture-remux-", ".mkv", context.cacheDir)
        try {
            val session = FFmpegKit.executeWithArguments(
                remuxArguments(source.absolutePath, temporary.absolutePath)
            )
            if (!ReturnCode.isSuccess(session.returnCode)) {
                val detail = session.output.orEmpty().takeLast(MAX_ERROR_CHARS)
                    .ifBlank { session.failStackTrace.orEmpty() }
                throw IllegalStateException(
                    "FFmpeg no pudo remuxear ${source.name} a MKV (rc=${session.returnCode}): ${detail.ifBlank { "sin detalle" }}"
                )
            }

            validateMkv(temporary)
            return PreparedRecording(temporary, displayName, temporary)
        } catch (error: Throwable) {
            temporary.delete()
            throw error
        }
    }

    internal fun outputNameFor(sourceName: String): String {
        val extension = sourceName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return when (extension) {
            "mkv" -> sourceName
            "mp4", "ts" -> sourceName.substringBeforeLast('.') + ".mkv"
            // Keep non-recording/recovery sidecar files untouched.
            else -> sourceName
        }
    }

    internal fun remuxArguments(inputPath: String, outputPath: String): Array<String> = arrayOf(
        "-hide_banner",
        "-loglevel", "error",
        "-nostdin",
        "-y",
        "-fflags", "+genpts",
        "-i", inputPath,
        "-map", "0:v?",
        "-map", "0:a?",
        "-map_metadata", "0",
        "-c", "copy",
        "-avoid_negative_ts", "make_zero",
        "-f", "matroska",
        outputPath
    )

    private fun validateMkv(file: File) {
        if (!file.isFile || file.length() <= 0L) {
            throw IllegalStateException("FFmpeg terminó sin generar un MKV válido.")
        }

        val probe = FFprobeKit.executeWithArguments(
            arrayOf(
                "-v", "error",
                "-show_format",
                "-show_streams",
                "-show_entries", "format=duration,format_name:stream=codec_type",
                "-of", "json",
                file.absolutePath
            )
        )
        if (!ReturnCode.isSuccess(probe.returnCode)) {
            throw IllegalStateException(
                "FFprobe rechazó el MKV generado: ${probe.output.orEmpty().takeLast(MAX_ERROR_CHARS)}"
            )
        }

        val metadata = runCatching { JSONObject(probe.output.orEmpty()) }.getOrElse {
            throw IllegalStateException("FFprobe devolvió metadatos ilegibles para el MKV.", it)
        }
        val format = metadata.optJSONObject("format")
            ?: throw IllegalStateException("FFprobe no devolvió información del contenedor.")
        if (!format.optString("format_name").contains("matroska")) {
            throw IllegalStateException("El archivo generado no fue reconocido como contenedor Matroska.")
        }
        val duration = format.optString("duration").toDoubleOrNull()
        if (duration == null || !duration.isFinite() || duration <= 0.0) {
            throw IllegalStateException("El MKV generado no tiene una duración válida (mayor que 0).")
        }

        val streams = metadata.optJSONArray("streams")
            ?: throw IllegalStateException("El MKV generado no contiene pistas multimedia.")
        val hasVideo = (0 until streams.length()).any { index ->
            streams.optJSONObject(index)?.optString("codec_type") == "video"
        }
        if (!hasVideo) {
            throw IllegalStateException("El MKV generado no contiene una pista de vídeo.")
        }
    }

    private const val MAX_ERROR_CHARS = 3000
    private const val MIN_FREE_SPACE_BYTES = 64L * 1024L * 1024L
}
