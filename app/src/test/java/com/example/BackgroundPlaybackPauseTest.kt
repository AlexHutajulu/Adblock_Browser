package com.example

import com.example.ui.components.buildBackgroundPlaybackDocStartScript
import com.example.ui.components.buildBackgroundPlaybackSyncScript
import com.example.ui.components.buildBackgroundTransitionResumeScript
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackgroundPlaybackPauseTest {

    @Test
    fun docStartScriptDoesNotAutoResumeForegroundPauseBasedOnTouchHeuristic() {
        val script = buildBackgroundPlaybackDocStartScript(enabled = true)
        assertFalse(
            "Foreground pause must not depend on fragile 850ms lastUserActionTs touch heuristic",
            script.contains("lastUserActionTs")
        )
        assertTrue(
            "Pause handler must gate auto-resume strictly on explicit background transition window",
            script.contains("__alexBgTransitionUntil")
        )
        assertTrue(
            "Pause handler must clear __alexKeepPlaying on regular pauses",
            script.contains("v.__alexKeepPlaying = false;")
        )
    }

    @Test
    fun docStartScriptRespectsDisabledBackgroundPlaybackFlag() {
        val disabledScript = buildBackgroundPlaybackDocStartScript(enabled = false)
        assertTrue(disabledScript.contains("window.__alexBgPlaybackEnabled = false;"))
        assertTrue(disabledScript.contains("if (window.__alexBgPlaybackEnabled === true)"))

        val syncOff = buildBackgroundPlaybackSyncScript(enabled = false)
        assertTrue(syncOff.contains("window.__alexBgPlaybackEnabled = false;"))
        assertTrue(syncOff.contains("window.__alexBgTransitionUntil = 0;"))
        assertTrue(syncOff.contains("v.__alexKeepPlaying = false;"))
    }

    @Test
    fun backgroundTransitionResumeScriptGuardsOnEnabledAndExplicitPause() {
        val resumeScript = buildBackgroundTransitionResumeScript()
        assertTrue(resumeScript.contains("if (window.__alexBgPlaybackEnabled !== true) return;"))
        assertTrue(resumeScript.contains("window.__alexBgTransitionUntil = Date.now() + 1200;"))
        assertTrue(resumeScript.contains("window.__alexExplicitMediaPause !== true"))
    }
}
