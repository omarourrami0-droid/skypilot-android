package com.skypilot.agent.ui

/**
 * Flight Deck primitive palette (layer 1 of the token system).
 *
 * Plain ARGB `Long` values so both Compose (`Color(value)`) and the View-based floating HUD
 * (`value.toInt()`) read from one source. Semantic roles live in [SkyPilotTheme]; never use these
 * directly inside screen composables.
 *
 * The world is an airport apron: concrete and asphalt neutrals, the lime of a hi-vis vest, the orange of a lit wand.
 * Two colours carry meaning and nothing else may use them as decoration:
 * [Scheme.go] = SkyPilot is working, [Scheme.hold] = it waits for you.
 * Every text pair meets WCAG AA, verified by PaletteContrastTest.
 */
object SkyPilotPalette {

    /** One complete set of Flight Deck primitives for a single appearance. */
    data class Scheme(
        val canvas: Long,
        val surface1: Long,
        val surface2: Long,
        val surface3: Long,
        val hairline: Long,
        val outline: Long,
        val text: Long,
        val text2: Long,
        val primary: Long,
        val onPrimary: Long,
        val primaryContainer: Long,
        val onPrimaryContainer: Long,
        val runway: Long,
        val onRunway: Long,
        val runwayContainer: Long,
        val beacon: Long,
        val beaconContainer: Long,
        val antiCollision: Long,
        val onAntiCollision: Long,
        val antiCollisionContainer: Long,
        val onAntiCollisionContainer: Long,
        val contrail: Long,
        val go: Long,
        val onGo: Long,
        val onGoMuted: Long,
        val hold: Long,
        val onHold: Long
    )

    val Dark = Scheme(
        canvas = 0xFF14181A,
        surface1 = 0xFF1C2225,
        surface2 = 0xFF252C30,
        surface3 = 0xFF2F383C,
        hairline = 0xFF2C3438,
        outline = 0xFF64727A,
        text = 0xFFF1F5F3,
        text2 = 0xFFA9B5B3,
        primary = 0xFFD3F03C,
        onPrimary = 0xFF14181A,
        primaryContainer = 0xFF333C12,
        onPrimaryContainer = 0xFFE8FA8F,
        runway = 0xFFA9D94A,
        onRunway = 0xFF14181A,
        runwayContainer = 0xFF2C3712,
        beacon = 0xFFFF9A5C,
        beaconContainer = 0xFF42240F,
        antiCollision = 0xFFFF8A7A,
        onAntiCollision = 0xFF2B0503,
        antiCollisionContainer = 0xFF45190F,
        onAntiCollisionContainer = 0xFFFFDAD3,
        contrail = 0xFFF1F5F3,
        go = 0xFFD3F03C,
        onGo = 0xFF14181A,
        onGoMuted = 0xFF3A4510,
        hold = 0xFFFF6A1A,
        onHold = 0xFF1C0B00
    )

    val Light = Scheme(
        canvas = 0xFFEDF1F0,
        surface1 = 0xFFFFFFFF,
        surface2 = 0xFFE0E7E5,
        surface3 = 0xFFD3DCDA,
        hairline = 0xFFD5DCDA,
        outline = 0xFF7A8886,
        text = 0xFF14181A,
        text2 = 0xFF4E5A59,
        primary = 0xFF14181A,
        onPrimary = 0xFFFFFFFF,
        primaryContainer = 0xFFD9F63F,
        onPrimaryContainer = 0xFF14181A,
        runway = 0xFF46630A,
        onRunway = 0xFFFFFFFF,
        runwayContainer = 0xFFDDF08B,
        beacon = 0xFF9A3B00,
        beaconContainer = 0xFFFFDCC7,
        antiCollision = 0xFFB3261E,
        onAntiCollision = 0xFFFFFFFF,
        antiCollisionContainer = 0xFFFADAD5,
        onAntiCollisionContainer = 0xFF4A0E07,
        contrail = 0xFF14181A,
        go = 0xFFD9F63F,
        onGo = 0xFF14181A,
        onGoMuted = 0xFF3A4510,
        hold = 0xFFFF6A1A,
        onHold = 0xFF1C0B00
    )

    fun forDark(isDark: Boolean): Scheme = if (isDark) Dark else Light

    /** ARGB `Long` → `Int` for `android.graphics` / View APIs. */
    fun Long.argb(): Int = this.toInt()

    /** Same colour with a new alpha (0..255), for View drawables. */
    fun Long.withAlpha(alpha: Int): Int = (this.toInt() and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)
}
