package com.sasch.cameragps.sharednew.ui.remote

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.test.ComposeUiTestConfig
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertNull

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VisibleBatchPlanComposeTest {
    @get:Rule val compose = createComposeRule(ComposeUiTestConfig())

    @Test fun busyUpdatesDoNotReplanAndCompletionUsesLatestSavedSet() {
        var busy by mutableStateOf(false)
        var saved by mutableStateOf(emptySet<Int>())
        var calls = 0
        var previousCalls = 0
        var result: Int? = null
        compose.setContent {
            remember(saved) { previousCalls++; saved.size }
            result = rememberVisibleBatchPlan(busy, 1, 1, saved) { calls++; saved.size }
        }
        compose.runOnIdle { assertEquals(1, calls); assertEquals(0, result); busy = true }
        compose.runOnIdle { assertNull(result) }
        repeat(1000) { i ->
            compose.runOnIdle { saved = saved + i }
        }
        compose.runOnIdle { assertEquals(1, calls); busy = false }
        compose.runOnIdle {
            assertEquals(2, calls); assertEquals(1000, result)
            assertEquals(1001, previousCalls)
            println("batch plan 1000 busy updates: previous=$previousCalls current=$calls (includes initial and completion)")
        }
    }
}
