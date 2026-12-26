package ai.daylight.assistant.ui

import ai.daylight.assistant.data.preferences.AppPreferences
import ai.daylight.assistant.data.preferences.SettingsState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LiveVoiceSettingsTest {
    @get:Rule val rule = createComposeRule()

    @Test fun optInSelectAndReturnToClassicWithoutLosingEitherVoice() {
        val prefs = AppPreferences(RuntimeEnvironment.getApplication())
        val original = runBlocking { prefs.state.first() }
        var state by mutableStateOf(original)
        var loads = 0
        rule.setContent {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                LiveVoiceSettings(state, { enabled ->
                    runBlocking { prefs.setGeminiLive(enabled); state = prefs.state.first() }
                }, {}, { id ->
                    runBlocking { prefs.setLiveVoice(id); state = prefs.state.first() }
                }, { loads++; listOf("Kore", "Puck") })
            }
        }
        val toggle = rule.onNodeWithTag("gemini_live_toggle")
        toggle.assertIsOff()
        assertThat(loads).isEqualTo(0)
        toggle.performClick()
        rule.onNodeWithTag("live_voice_Puck").performScrollTo().performClick().assertIsSelected()
        toggle.performScrollTo().performClick().assertIsOff()
        val saved: SettingsState = runBlocking { prefs.state.first() }
        assertThat(saved.liveVoice).isEqualTo("Puck")
        assertThat(saved.fishVoiceId).isEqualTo(original.fishVoiceId)
        assertThat(saved.chatProvider).isEqualTo(original.chatProvider)
        toggle.performClick()
        rule.onNodeWithTag("live_voice_Puck").assertIsSelected()
    }
}
