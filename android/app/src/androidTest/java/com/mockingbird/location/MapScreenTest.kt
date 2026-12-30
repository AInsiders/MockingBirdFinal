package com.mockingbird.location

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mockingbird.location.data.*
import com.mockingbird.location.ui.components.*
import com.mockingbird.location.ui.theme.MockingbirdTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MapScreenTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test fun allFiveModesUseOneSelectorAndPreserveRouteTool() {
        val tabs = listOf("Fixed", "Route", "Random", "Zones", "Joystick")
        for (name in tabs + tabs.reversed()) {
            ui.onAllNodesWithText(name).assertCountEquals(1)
            ui.onNodeWithText(name).assertIsDisplayed().performClick()
            ui.onNodeWithText(name).assertIsSelected()
            ui.onAllNodesWithContentDescription("Current location").assertCountEquals(1)
            if (name == "Route") ui.onNodeWithText("Slow").performClick()
        }
        ui.onNodeWithText("Route").performClick()
        ui.onNodeWithText("Slow").assertIsSelected()
        ui.onNodeWithText("Speed at point").assertIsDisplayed()
    }

    @Test fun offlineWorldSearchReturnsASelectableCity() {
        ui.onNodeWithText("World").performClick()
        ui.onNodeWithText("Search cities, states or countries").performTextInput("Tokyo")
        ui.waitUntil(15000) { ui.onAllNodesWithText("Japan", substring = true).fetchSemanticsNodes().isNotEmpty() }
        ui.onAllNodes(hasText("Tokyo") and !hasSetTextAction()).onFirst()
            .assert(hasText("Streets and trails")).performClick()
        ui.onNodeWithText("Use point").assertIsEnabled().performClick()
        ui.onNodeWithText("35.68950", substring = true).assertIsDisplayed()
        ui.onNodeWithContentDescription("Current location").performClick()
        ui.onNodeWithText("35.68950", substring = true).assertIsDisplayed()
    }

    @Test fun offlineWorldSearchFindsTennesseeAndNashvilleStreetDetail() {
        ui.onNodeWithText("World").performClick()
        val search = ui.onNode(hasSetTextAction())
        search.performTextInput("Tennessee")
        ui.waitUntil(15000) {
            ui.onAllNodesWithText("State · United States", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNode(hasText("Tennessee") and !hasSetTextAction()).performClick()
        ui.onNodeWithText("Use point").assertIsEnabled()
        search.performTextInput("Nashville, TN")
        ui.waitUntil(15000) { ui.onAllNodesWithText("Streets and trails").fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasText("Nashville") and !hasSetTextAction()).performClick()
        ui.onNodeWithText("Use point").assertIsEnabled().performClick()
        ui.onNodeWithText("36.16", substring = true).assertIsDisplayed()
    }

    @Test fun zoneEditorKeepsItsFirstMapWhenSwitchingViews() {
        ui.onNodeWithText("Zones").performClick()
        ui.onNode(hasText("New zone") or hasText("Create zone")).performClick()
        ui.onNodeWithText("1 of 2 · Entry area").assertIsDisplayed()
        ui.onNodeWithText("Next · Automation").performClick()
        ui.onNodeWithText("2 of 2 · Automation").assertIsDisplayed()
        ui.onNodeWithText("Wander").performClick()
        ui.onNodeWithText("Random").performClick()
        ui.onNodeWithText("Zones").performClick()
        ui.onNodeWithText("Wander").assertIsSelected()
        ui.onNodeWithText("Back").performClick()
        ui.onNodeWithText("1 of 2 · Entry area").assertIsDisplayed()
    }

    @Test fun edgeSizingAndAutomationAreIndependentAndCanBeCancelled() {
        ui.onNodeWithText("Zones").performClick()
        ui.onNode(hasText("New zone") or hasText("Create zone")).performClick()
        ui.onNodeWithText("Set edge").performClick().assertIsSelected()
        ui.onNodeWithText("World").assertDoesNotExist()
        ui.onNodeWithText("Next · Automation").performClick()
        ui.onNodeWithText("Hold").assertIsSelected()
        ui.onNodeWithText("World").assertIsDisplayed()
        ui.onNodeWithText("Back").performClick()
        ui.onNodeWithText("Set edge").assertIsSelected()
        ui.onNodeWithText("Cancel").performClick()
        ui.onNodeWithText("Trigger zones").assertIsDisplayed()
    }

    @Test fun randomEditorValidatesPreciseRadiusAndRestoresTheDraft() {
        ui.onNodeWithText("Random").performClick()
        ui.onNodeWithText("Scatter").performScrollTo().performClick()
        ui.onNodeWithContentDescription("Edit Area radius").performScrollTo().performClick()
        ui.onNode(hasSetTextAction()).performTextReplacement("2")
        ui.onNodeWithText("Apply").assertIsNotEnabled()
        ui.onNode(hasSetTextAction()).performTextReplacement("275")
        ui.onNodeWithText("Apply").assertIsEnabled().performClick()
        ui.onNodeWithText("Fixed").performClick()
        ui.onNodeWithText("Random").performClick()
        ui.onNodeWithText("Scatter").assertIsSelected()
        ui.onNodeWithText("275 m").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("Walk").performScrollTo().performClick()
        ui.onNodeWithText("Walking speed").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("Update interval").assertDoesNotExist()
    }

    @Test fun interruptedWatchDoesNotShowAReadyHeading() {
        val state = SimulationSnapshot(message = "GPS was turned off. Enable location before arming again.",
            mockProviderReady = true)
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent { MockingbirdTheme { StatusBanner(state) } }
        }
        ui.onNodeWithText("GPS was turned off.", substring = true).assertIsDisplayed()
        ui.onNodeWithText("Ready to simulate").assertDoesNotExist()
    }

    @Test fun realReadbackDuringSimulationShowsVisibleWarning() {
        val snapshot = SimulationSnapshot(
            SimulationMode.FIXED, RunState.RUNNING, GeoPoint(35.6895, 139.6917), message = "Running",
            mockProviderReady = true, report = LocationReport(FixState.EXPOSED, GeoPoint(0.0, 0.0), "network")
        )
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                MockingbirdTheme {
                    CompositionLocalProvider(LocalSimulation provides snapshot) {
                        Surface { Column { LocationIndicator(); StatusBanner(snapshot) } }
                    }
                }
            }
        }
        ui.onNodeWithText("Fixed · Real visible").assertIsDisplayed()
        ui.onNodeWithText("Real location visible through network.").assertIsDisplayed()
    }
}
