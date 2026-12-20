package io.github.leaenojqdo.kiwacapture.domain.sync

/**
 * Architectural contract reserved for future optional KiwaSync integration.
 * No KiwaSync dependency or network behavior is implemented in this phase.
 *
 * Mandatory future invariant:
 * 1. Only upload closed, completed recordings (never active or unverified recovery files).
 * 2. Verify remote copy existence.
 * 3. Verify remote byte size and SHA-256 digest match the local source.
 * 4. Only after full remote verification may the caller delete the local copy.
 */
interface RemoteArchiveUploader {
    data class RemoteVerification(
        val remoteId: String,
        val verifiedSizeBytes: Long,
        val verifiedSha256: String
    )

    suspend fun uploadCompletedRecording(
        fileName: String,
        localSizeBytes: Long,
        localSha256: String
    ): Result<RemoteVerification>
}
