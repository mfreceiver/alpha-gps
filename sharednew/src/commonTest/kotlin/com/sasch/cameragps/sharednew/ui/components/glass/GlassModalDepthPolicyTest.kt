package com.sasch.cameragps.sharednew.ui.components.glass

import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.dp
import com.sasch.cameragps.sharednew.ui.theme.GlassRenderMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class GlassModalDepthPolicyTest {
    private val host = GlassOverlayHost()

    private fun entry(
        key: Any = Any(),
        modal: Boolean = true,
        depthRole: OverlayDepthRole = OverlayDepthRole.None,
        pageOwner: Any? = null,
    ): GlassOverlayEntry = GlassOverlayEntry(
        content = {},
        locals = null,
        modal = modal,
        returnFocus = null,
        key = key,
        depthRole = depthRole,
    ).also { it.pageOwner = pageOwner }

    private fun shouldShow(
        pageEligible: Boolean = true,
        layerBudgetAvailable: Boolean = true,
    ): Boolean = shouldShowModalDepth(
        entries = host.entries,
        pageEligible = pageEligible,
        layerBudgetAvailable = layerBudgetAvailable,
    )

    @Test
    fun singleModalDepthEntryActivatesAndDefaultNoneDoesNot() {
        assertFalse(shouldShow())

        val popover = entry(depthRole = OverlayDepthRole.None)
        host.register(popover)
        assertFalse(shouldShow())

        val nonModal = entry(modal = false, depthRole = OverlayDepthRole.Modal)
        host.register(nonModal)
        assertFalse(shouldShow())

        val dialog = entry(depthRole = OverlayDepthRole.Modal)
        host.register(dialog)
        assertTrue(shouldShow())
    }

    @Test
    fun stackedModalDepthStaysActiveUntilLastEligibleEntryBeginsClosing() {
        val lower = entry(depthRole = OverlayDepthRole.Modal).apply {
            shell = OverlayShell(IntRect(0, 0, 100, 100), RectangleShape, 10f)
        }
        val upper = entry(depthRole = OverlayDepthRole.Modal).apply {
            shell = OverlayShell(IntRect(0, 0, 100, 100), RectangleShape, 10f)
        }
        host.register(lower)
        host.register(upper)
        assertTrue(shouldShow())

        host.beginClose(upper)
        assertEquals(OverlayPhase.Exiting, upper.phase)
        assertTrue(shouldShow(), "Lower eligible modal keeps depth active")

        host.finishClose(upper)
        assertTrue(shouldShow())

        host.beginClose(lower)
        assertEquals(OverlayPhase.Exiting, lower.phase)
        assertFalse(shouldShow(), "Last eligible modal entering Exiting weakens depth immediately")

        host.finishClose(lower)
        assertFalse(shouldShow())
        assertTrue(host.entries.isEmpty())
    }

    @Test
    fun opaqueSheetBelowModalDoesNotHoldDepthAfterUpperCloses() {
        val opaqueSheet = entry(depthRole = OverlayDepthRole.None)
        val dialog = entry(depthRole = OverlayDepthRole.Modal)
        host.register(opaqueSheet)
        host.register(dialog)
        assertTrue(shouldShow())

        host.beginClose(dialog)
        assertFalse(shouldShow())
    }

    @Test
    fun reopeningEntryDirectlyRestoresDepthAndSyncsDepthRole() {
        val original = entry(depthRole = OverlayDepthRole.Modal).apply {
            shell = OverlayShell(IntRect(0, 0, 100, 100), RectangleShape, 10f)
        }
        host.register(original)
        assertTrue(shouldShow())

        host.beginClose(original)
        assertFalse(shouldShow())

        // Reusing the retired entry restores depth immediately when set back to Showing.
        original.phase = OverlayPhase.Showing
        original.depthRole = OverlayDepthRole.Modal
        assertTrue(shouldShow())

        // Switching the same entry to opaque (None) drops depth immediately.
        original.depthRole = OverlayDepthRole.None
        assertFalse(shouldShow())
    }

    @Test
    fun retirePageAndDisposeLeaveZeroResidual() {
        val owner = Any()
        val otherOwner = Any()
        val pageEntry = entry(depthRole = OverlayDepthRole.Modal).apply { pageOwner = owner }
        host.setPageDepthEligible(owner, true)
        host.register(pageEntry)
        assertTrue(host.hasDepthEligiblePage)
        assertTrue(shouldShow(pageEligible = host.hasDepthEligiblePage))

        host.retirePage(owner)
        assertFalse(host.hasDepthEligiblePage)
        assertFalse(shouldShow())
        assertTrue(host.entries.isEmpty())

        val otherEntry = entry(depthRole = OverlayDepthRole.Modal).apply { pageOwner = otherOwner }
        host.setPageDepthEligible(otherOwner, true)
        host.register(otherEntry)
        assertTrue(host.hasDepthEligiblePage)
        assertTrue(shouldShow(pageEligible = host.hasDepthEligiblePage))

        host.dispose()
        assertFalse(host.hasDepthEligiblePage)
        assertFalse(shouldShow())
        assertTrue(host.entries.isEmpty())
    }

    @Test
    fun pageEligibilityAndBudgetGateDepthOff() {
        host.register(entry(depthRole = OverlayDepthRole.Modal))
        assertFalse(shouldShow(pageEligible = false, layerBudgetAvailable = true))
        assertFalse(shouldShow(pageEligible = true, layerBudgetAvailable = false))
        assertFalse(shouldShow(pageEligible = false, layerBudgetAvailable = false))
        assertTrue(shouldShow(pageEligible = true, layerBudgetAvailable = true))
    }

    @Test
    fun budgetPolicyRejectsSolidLowRamPowerSaveNavigationAndUnavailableBudget() {
        assertTrue(
            isModalDepthBudgetAvailable(
                renderMode = GlassRenderMode.Blur,
                lowRam = false,
                powerSave = false,
                budgetAvailable = true,
                navigationInProgress = false,
            ),
        )
        assertFalse(
            isModalDepthBudgetAvailable(GlassRenderMode.Solid, lowRam = false, powerSave = false, budgetAvailable = true),
        )
        assertFalse(
            isModalDepthBudgetAvailable(GlassRenderMode.Blur, lowRam = true, powerSave = false, budgetAvailable = true),
        )
        assertFalse(
            isModalDepthBudgetAvailable(GlassRenderMode.Blur, lowRam = false, powerSave = true, budgetAvailable = true),
        )
        assertFalse(
            isModalDepthBudgetAvailable(GlassRenderMode.Blur, lowRam = false, powerSave = false, budgetAvailable = false),
        )
        assertFalse(
            isModalDepthBudgetAvailable(
                GlassRenderMode.Blur,
                lowRam = false,
                powerSave = false,
                budgetAvailable = true,
                navigationInProgress = true,
            ),
        )
    }

    @Test
    fun radiusDefaultsToSixDpAndClampsAtEightDp() {
        assertEquals(6.dp, DefaultModalDepthRadius)
        assertEquals(6.dp, resolveModalDepthRadiusDp())
        assertEquals(0.dp, resolveModalDepthRadiusDp((-2).dp))
        assertEquals(8.dp, resolveModalDepthRadiusDp(12.dp))
    }

    @Test
    fun defaultModalDepthBudgetDeniesExtraBlurLayerUntilOptedIn() {
        assertFalse(ModalDepthBudget().layerBudgetAvailable)
    }

    @Test
    fun ownerBoundEligibilityRejectsModalFromIneligiblePage() {
        val eligibleOwner = Any()
        val ineligibleOwner = Any()
        host.register(entry(pageOwner = ineligibleOwner, depthRole = OverlayDepthRole.Modal))
        assertFalse(
            shouldShowModalDepth(
                entries = host.entries,
                pageEligible = true,
                layerBudgetAvailable = true,
                isPageOwnerEligible = { owner -> owner === eligibleOwner },
            ),
        )
        host.register(entry(pageOwner = eligibleOwner, depthRole = OverlayDepthRole.Modal))
        assertTrue(
            shouldShowModalDepth(
                entries = host.entries,
                pageEligible = false,
                layerBudgetAvailable = true,
                isPageOwnerEligible = { owner -> owner === eligibleOwner },
            ),
        )
    }
}
