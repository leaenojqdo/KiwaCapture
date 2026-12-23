package io.github.leaenojqdo.kiwacapture

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import io.github.leaenojqdo.kiwacapture.ui.KiwaUiState
import io.github.leaenojqdo.kiwacapture.ui.screens.SettingsScreen
import io.github.leaenojqdo.kiwacapture.ui.theme.KiwaCaptureTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AccountSessionsUiTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun cardsRemainIndependentAndDeletionIsNotOfferedWithoutRuntimeSupport() {
        composeRule.setContent {
            KiwaCaptureTheme {
                SettingsScreen(
                    uiState = KiwaUiState(),
                    onUpdateSettings = {},
                    onSaveSafFolder = { _, _ -> },
                    onResetFolder = {},
                    onSaveSecrets = { _, _, _ -> },
                    onClearSecrets = {},
                    onRefreshBattery = {},
                    onOpenAccount = {},
                    onDeleteAccount = {},
                    selectiveDeleteSupported = false,
                    cookieInfoSupported = false
                )
            }
        }

        composeRule.onNodeWithTag("account_open_stripchat").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("account_delete_stripchat").assertIsNotEnabled()
        composeRule.onNodeWithTag("account_open_chaturbate").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("account_delete_chaturbate").assertIsNotEnabled()
    }
}
