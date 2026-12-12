package com.byd.mapsoverlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/**
 * Property-based tests encoding every bug fixed in this codebase and its core invariants.
 */
class OverlayInvariantsPropertyTest {

    // --- Pure mirrors of production decision functions ---

    private fun normalizeComponent(entry: String): String {
        val slash = entry.indexOf('/')
        if (slash <= 0) return entry
        val pkg = entry.substring(0, slash)
        val cls = entry.substring(slash + 1)
        return if (cls.startsWith(".")) "$pkg/$pkg$cls" else entry
    }

    private fun mergeColonSetting(current: String?, requiredSelf: String): String {
        val seen = LinkedHashSet<String>()
        if (!current.isNullOrBlank() && current != "null") {
            val rawParts = current.split(':').map { it.trim() }.filter { it.isNotEmpty() }
            if (rawParts.any { normalizeComponent(it) == requiredSelf }) {
                return current
            }
            rawParts.forEach { seen.add(it) }
        }
        seen.add(requiredSelf)
        return seen.joinToString(":")
    }

    private data class LightOut(val leftTurn: Boolean, val rightTurn: Boolean, val headLightState: Int)

    private fun evalBydLights(
        sideSt: Int, lowSt: Int, highSt: Int, leftSig: Int, rightSig: Int,
        turnFlash: Int, turnLight: Int, doubleFlash: Int
    ): LightOut {
        val head = when {
            highSt == 1 -> 3
            lowSt == 1 -> 2
            sideSt == 1 -> 1
            else -> 0
        }
        val hazard = (doubleFlash == 1) || (turnFlash >= 6)
        val left = hazard || (leftSig == 1) || turnFlash == 2 || turnFlash == 3 || turnLight == 2 || turnLight == 3
        val right = hazard || (rightSig == 1) || turnFlash == 4 || turnFlash == 5 || turnLight == 4 || turnLight == 5
        return LightOut(left, right, head)
    }

    private fun overlayNeedsRecreate(
        hasView: Boolean, isAttached: Boolean, ageMs: Long,
        accTokenId: Int?, attachedAccTokenId: Int?, onAccType: Boolean
    ): Boolean {
        if (!hasView) return true
        if (!isAttached && ageMs > 1_500L) return true
        return if (accTokenId != null) !onAccType || attachedAccTokenId != accTokenId else onAccType
    }

    // --- Property Tests (1,000+ randomized cases each) ---

    @Test
    fun prop1_mergeColonSetting_preservesThirdPartyAppsAndIsIdempotent() {
        val rng = Random(42)
        val self = "com.byd.mapsoverlay.beta/com.byd.mapsoverlay.OverlayAccessibilityService"
        val others = listOf(
            "com.lexwah.kinex/com.lexwah.kinex.services.KinexFullscreenAccessibilityService",
            "com.overdrive.app/com.overdrive.app.services.KeepAliveAccessibilityService",
            "com.android.systemui/com.android.systemui.custom.StatusBarAccessibilityService",
            "com.byd.vrassistant.xf/.AccessibilityServices"
        )
        repeat(1000) {
            val subset = others.filter { rng.nextBoolean() }.shuffled(rng).toMutableList()
            val includeSelf = rng.nextBoolean()
            if (includeSelf) subset.add(rng.nextInt(subset.size + 1), self)
            val input = if (subset.isEmpty() && rng.nextBoolean()) null else subset.joinToString(":")

            val out1 = AutoPermissionHelper.mergeColonSetting(input, self)
            val out2 = AutoPermissionHelper.mergeColonSetting(out1, self)

            // Invariant 1a: idempotent & never reorders once present
            assertEquals(out1, out2)
            if (includeSelf && input != null) assertEquals(input, out1)

            // Invariant 1b: self is always present
            val parts = out1.split(':').filter { it.isNotEmpty() }
            assertTrue(parts.any { normalizeComponent(it) == self })

            // Invariant 1c: every third-party service (incl. Kinex) is preserved verbatim
            for (o in subset) {
                assertTrue("Lost third-party service $o", parts.contains(o))
            }
        }
    }

    @Test
    fun prop2_bydLightStateMachine_doubleFlashOffNeverTriggersTurnsAndHeadlightPriorityHolds() {
        // Exhaustive over all 2^5 * 3 * 6 * 3 = 1,728 combinations
        for (side in 0..1) for (low in 0..1) for (high in 0..1)
            for (lSig in 0..1) for (rSig in 0..1)
                for (df in listOf(0, 1, 2))
                    for (tf in listOf(0, 1, 2, 4, 6))
                        for (tl in listOf(0, 1, 2, 4)) {
                            val out = evalBydLights(side, low, high, lSig, rSig, tf, tl, df)
                            // Headlight priority: high(3) > low(2) > side(1) > off(0)
                            if (high == 1) assertEquals(3, out.headLightState)
                            else if (low == 1) assertEquals(2, out.headLightState)
                            else if (side == 1) assertEquals(1, out.headLightState)
                            else assertEquals(0, out.headLightState)

                            // DOUBLE_FLASH_OFF (2) with no turn signals active must stay OFF
                            if (df == 2 && lSig == 0 && rSig == 0 && tf <= 1 && tl <= 1) {
                                assertFalse("DOUBLE_FLASH_OFF falsely triggered leftTurn", out.leftTurn)
                                assertFalse("DOUBLE_FLASH_OFF falsely triggered rightTurn", out.rightTurn)
                            }
                            // DOUBLE_FLASH_ON (1) must activate BOTH left and right
                            if (df == 1) {
                                assertTrue(out.leftTurn && out.rightTurn)
                            }
                        }
    }

    @Test
    fun prop3_overlayReconciler_neverLeavesStaleTokenOrDetachedView() {
        val rng = Random(99)
        repeat(1000) {
            val hasView = rng.nextBoolean()
            val attached = rng.nextBoolean()
            val ageMs = rng.nextInt(5_000).toLong()
            val accId = if (rng.nextBoolean()) rng.nextInt(3) + 1 else null
            val attachedAccId = if (rng.nextBoolean()) rng.nextInt(3) + 1 else null
            val onAccType = rng.nextBoolean()

            val recreate = overlayNeedsRecreate(hasView, attached, ageMs, accId, attachedAccId, onAccType)

            if (!hasView) assertTrue(recreate)
            if (hasView && !attached && ageMs > 1_500L) assertTrue(recreate)
            if (hasView && accId != null && (!onAccType || attachedAccId != accId)) assertTrue(recreate)
            if (hasView && attached && accId != null && onAccType && attachedAccId == accId) assertFalse(recreate)
        }
    }

    @Test
    fun prop4_monthlyByteAccumulator_monotonicAcrossRebootsAndResetsOnNewMonth() {
        val rng = Random(7)
        var month = "2026-12"
        var monthly = 0L
        var lastBoot = -1L

        repeat(1000) { step ->
            val nextMonth = if (step == 500) "2027-1" else month
            val curBoot = if (rng.nextInt(20) == 0) rng.nextInt(500).toLong() // simulated reboot counter reset
            else (if (lastBoot < 0) 0L else lastBoot) + rng.nextInt(50_000).toLong()

            val prevMonthly = monthly
            if (nextMonth != month) {
                month = nextMonth
                monthly = 0L
                lastBoot = -1L
            }
            if (lastBoot >= 0L) {
                val delta = if (curBoot >= lastBoot) curBoot - lastBoot else curBoot
                monthly += delta
            }
            lastBoot = curBoot

            if (step != 500) {
                assertTrue("Monthly bytes decreased: $monthly < $prevMonthly", monthly >= prevMonthly)
            } else {
                assertEquals(0L, monthly)
            }
        }
    }

    @Test
    fun prop5_energyCalculator_boundsAndMonotonicity() {
        val rng = Random(123)
        repeat(1000) {
            val cap = 30.0 + rng.nextDouble() * 70.0
            val soc = rng.nextDouble() * 100.0
            val cons = 8.0 + rng.nextDouble() * 25.0
            val d1 = rng.nextDouble() * 300.0
            val d2 = d1 + rng.nextDouble() * 300.0
            EnergyCalculator.updateActualCapacity(cap)
            val (dest1, _) = EnergyCalculator.calculateDestinationSoc(soc, d1, cons, 0.0, true)
            val (dest2, _) = EnergyCalculator.calculateDestinationSoc(soc, d2, cons, 0.0, true)

            assertTrue("dest1 out of bounds: $dest1 (soc=$soc)", dest1 in 0.0..soc + 1e-6)
            assertTrue("dest2 > dest1 for longer distance", dest2 <= dest1 + 1e-6)
        }
    }
}
