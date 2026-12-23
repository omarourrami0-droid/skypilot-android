package com.skypilot.agent

import com.skypilot.agent.ui.SkyPilotPalette
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Verifies WCAG 2.1 AA contrast (>= 4.5:1) for every Flight Deck Dark & Light primitive pair.
 */
class PaletteContrastTest {

    private fun linearChannel(byteVal: Int): Double {
        val c = byteVal / 255.0
        return if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }

    private fun relativeLuminance(argb: Long): Double {
        val r = ((argb shr 16) and 0xFF).toInt()
        val g = ((argb shr 8) and 0xFF).toInt()
        val b = (argb and 0xFF).toInt()
        return 0.2126 * linearChannel(r) + 0.7152 * linearChannel(g) + 0.0722 * linearChannel(b)
    }

    private fun contrastRatio(fg: Long, bg: Long): Double {
        val l1 = relativeLuminance(fg)
        val l2 = relativeLuminance(bg)
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }

    private fun assertAA(label: String, fg: Long, bg: Long, minRatio: Double = 4.5) {
        val ratio = contrastRatio(fg, bg)
        assertTrue(
            "$label contrast ratio was ${"%.2f".format(ratio)}:1 (expected >= $minRatio:1)",
            ratio >= minRatio
        )
    }

    @Test
    fun darkFlightDeckMeetsWcagAA() {
        val d = SkyPilotPalette.Dark
        assertAA("dark text on canvas", d.text, d.canvas)
        assertAA("dark text on surface1", d.text, d.surface1)
        assertAA("dark text on surface2", d.text, d.surface2)
        assertAA("dark text2 on canvas", d.text2, d.canvas)
        assertAA("dark text2 on surface1", d.text2, d.surface1)
        assertAA("dark text2 on surface3", d.text2, d.surface3)
        assertAA("dark primary on canvas", d.primary, d.canvas)
        assertAA("dark onPrimary on primary", d.onPrimary, d.primary)
        assertAA("dark onPrimaryContainer on primaryContainer", d.onPrimaryContainer, d.primaryContainer)
        assertAA("dark runway on canvas", d.runway, d.canvas)
        assertAA("dark onRunway on runway", d.onRunway, d.runway)
        assertAA("dark beacon on canvas", d.beacon, d.canvas)
        assertAA("dark antiCollision on canvas", d.antiCollision, d.canvas)
        assertAA("dark onAntiCollision on antiCollision", d.onAntiCollision, d.antiCollision)
        assertAA("dark onAntiCollisionContainer on antiCollisionContainer", d.onAntiCollisionContainer, d.antiCollisionContainer)
    }

    @Test
    fun lightFlightDeckMeetsWcagAA() {
        val l = SkyPilotPalette.Light
        assertAA("light text on canvas", l.text, l.canvas)
        assertAA("light text on surface1", l.text, l.surface1)
        assertAA("light text on surface2", l.text, l.surface2)
        assertAA("light text2 on canvas", l.text2, l.canvas)
        assertAA("light text2 on surface1", l.text2, l.surface1)
        assertAA("light text2 on surface2", l.text2, l.surface2)
        assertAA("light primary on canvas", l.primary, l.canvas)
        assertAA("light onPrimary on primary", l.onPrimary, l.primary)
        assertAA("light onPrimaryContainer on primaryContainer", l.onPrimaryContainer, l.primaryContainer)
        assertAA("light runway on canvas", l.runway, l.canvas)
        assertAA("light onRunway on runway", l.onRunway, l.runway)
        assertAA("light beacon on canvas", l.beacon, l.canvas)
        assertAA("light antiCollision on canvas", l.antiCollision, l.canvas)
        assertAA("light onAntiCollision on antiCollision", l.onAntiCollision, l.antiCollision)
        assertAA("light onAntiCollisionContainer on antiCollisionContainer", l.onAntiCollisionContainer, l.antiCollisionContainer)
    }

    @Test
    fun workingAndWaitingFieldsMeetWcagAA() {
        for ((name, p) in listOf("dark" to SkyPilotPalette.Dark, "light" to SkyPilotPalette.Light)) {
            assertAA("$name onGo on go", p.onGo, p.go)
            assertAA("$name onGoMuted on go", p.onGoMuted, p.go)
            assertAA("$name onHold on hold", p.onHold, p.hold)
            assertAA("$name beacon on beaconContainer", p.beacon, p.beaconContainer)
            assertAA("$name runway on runwayContainer", p.runway, p.runwayContainer)
        }
    }
}
