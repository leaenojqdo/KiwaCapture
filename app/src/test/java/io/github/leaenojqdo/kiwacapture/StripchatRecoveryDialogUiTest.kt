package io.github.leaenojqdo.kiwacapture

import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import io.github.leaenojqdo.kiwacapture.engine.RecoveryCandidate
import io.github.leaenojqdo.kiwacapture.engine.RecoveryDiagnostics
import io.github.leaenojqdo.kiwacapture.engine.RecoveryResourceSource
import io.github.leaenojqdo.kiwacapture.ui.screens.RecoveryInspectionPhase
import io.github.leaenojqdo.kiwacapture.ui.screens.RecoverySubmitState
import io.github.leaenojqdo.kiwacapture.ui.screens.StripchatRecoveryDialogScaffold
import io.github.leaenojqdo.kiwacapture.ui.theme.KiwaCaptureTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StripchatRecoveryDialogUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `submit button disabled with clear diagnostics when no candidate is found`() {
        composeRule.setContent {
            KiwaCaptureTheme {
                StripchatRecoveryDialogScaffold(
                    username = "demo",
                    diagnostics = RecoveryDiagnostics(
                        mediaResourcesCount = 3,
                        candidatePlaylistCount = 0,
                        lastDiscardReason = "2 segmento multimedia · 1 API o página",
                        videoElementCount = 1,
                        sawBlobVideoSource = true
                    ),
                    inspectionPhase = RecoveryInspectionPhase.NO_CANDIDATE,
                    inspectionError = null,
                    submitState = RecoverySubmitState.Idle,
                    onDismiss = {},
                    onRescan = {},
                    onReload = {},
                    onSubmit = {},
                    webViewSlot = { Text("WebView slot") }
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("recovery_submit_button").assertIsNotEnabled()
        composeRule.onNodeWithTag("recovery_inspection_status")
            .assertIsDisplayed()
            .assertTextContains("no se encontró ninguna playlist HLS", substring = true)
        composeRule.onNodeWithTag("recovery_discard_summary")
            .assertIsDisplayed()
            .assertTextContains("segmento multimedia", substring = true)
    }

    @Test
    fun `submit button enables on valid candidate, blocks duplicate tap while sending, retains state on error, and distinguishes bridge acceptance`() {
        val candidate = RecoveryCandidate(
            url = "https://media-hls.doppiocdn.com/b-hls-01/123/123.m3u8?pkey=SECRET_KEY_VALUE",
            score = 450,
            source = RecoveryResourceSource.PERFORMANCE_API,
            sanitizedDisplay = "media-hls.doppiocdn.com/b-hls-01/123/123.m3u8?+1 param. ocultos",
            hasExplicitM3u8 = true
        )
        var submitState by mutableStateOf<RecoverySubmitState>(RecoverySubmitState.Idle)
        var submitCount = 0
        var rescanCount = 0
        var dismissCount = 0

        composeRule.setContent {
            KiwaCaptureTheme {
                StripchatRecoveryDialogScaffold(
                    username = "demo",
                    diagnostics = RecoveryDiagnostics(
                        mediaResourcesCount = 2,
                        candidatePlaylistCount = 1,
                        bestCandidate = candidate,
                        observedResourceUrls = listOf(candidate.url),
                        videoElementCount = 1
                    ),
                    inspectionPhase = RecoveryInspectionPhase.CANDIDATE_READY,
                    inspectionError = null,
                    submitState = submitState,
                    onDismiss = { dismissCount++ },
                    onRescan = { rescanCount++ },
                    onReload = {},
                    onSubmit = {
                        submitCount++
                        submitState = RecoverySubmitState.Sending
                    },
                    webViewSlot = { Text("WebView slot") }
                )
            }
        }
        composeRule.waitForIdle()

        // Candidate shown without secret pkey value
        composeRule.onNodeWithTag("recovery_candidate_summary")
            .assertIsDisplayed()
            .assertTextContains("param. ocultos", substring = true)
        composeRule.onNodeWithTag("recovery_submit_button").assertIsEnabled().performClick()
        composeRule.waitForIdle()
        assertEquals(1, submitCount)
        assertEquals(0, dismissCount)

        // While sending, button is disabled to block duplicates
        composeRule.onNodeWithTag("recovery_submit_button").assertIsNotEnabled()
        composeRule.onNodeWithTag("recovery_submit_status")
            .assertTextContains("Enviando", substring = true)

        // On failure, state is preserved and button re-enables for retry
        submitState = RecoverySubmitState.Failed("AAR sin soporte")
        composeRule.waitForIdle()
        assertEquals(0, dismissCount)
        composeRule.onNodeWithTag("recovery_submit_button").assertIsEnabled()
        composeRule.onNodeWithTag("recovery_submit_status")
            .assertTextContains("AAR sin soporte", substring = true)
        composeRule.onNodeWithTag("recovery_candidate_summary").assertIsDisplayed()

        // On bridge acceptance, message clarifies capture is NOT yet confirmed and duplicate send is blocked
        submitState = RecoverySubmitState.AcceptedByBridge(candidate.url)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("recovery_submit_button").assertIsNotEnabled()
        composeRule.onNodeWithTag("recovery_submit_status")
            .assertTextContains("NO confirma aún", substring = true)

        // Rescan action works without reloading/closing
        composeRule.onNodeWithTag("recovery_rescan_button").performClick()
        composeRule.waitForIdle()
        assertEquals(1, rescanCount)
    }
}
