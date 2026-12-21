package com.skypilot.agent.ui

/**
 * Flight Deck primitive palette (layer 1 of the token system).
 *
 * Plain ARGB `Long` values so both Compose (`Color(value)`) and the View-based floating HUD
 * (`value.toInt()`) read from one source. Semantic roles live in [SkyPilotTheme]; never use these
 * directly inside screen composables.
 *
 * WCAG AA contrast (computed, verified by PaletteContrastTest):
 * dark text 16.6:1, text-2 8.2:1, primary 10.0:1, runway 10.1:1, beacon 10.3:1, anti-collision 6.7:1;
 * light text 17.2:1, text-2 6.5:1, primary 5.2:1, runway 5.1:1, beacon 5.8:1, anti-collision 5.1:1.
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
        val orbDeep: Long,
        val orbLight: Long
    )

    val Dark = Scheme(
        canvas = 0xFF0D1317,
        surface1 = 0xFF141B20,
        surface2 = 0xFF1A2329,
        surface3 = 0xFF222D34,
        hairline = 0xFF24303A,
        outline = 0xFF3A4954,
        text = 0xFFECF2F5,
        text2 = 0xFF9DAEB9,
        primary = 0xFF7CC7EC,
        onPrimary = 0xFF06212E,
        primaryContainer = 0xFF123447,
        onPrimaryContainer = 0xFFD6EEFA,
        runway = 0xFF5FD49A,
        onRunway = 0xFF04241A,
        runwayContainer = 0xFF10301F,
        beacon = 0xFFF2B65A,
        beaconContainer = 0xFF33260F,
        antiCollision = 0xFFFF6B5E,
        onAntiCollision = 0xFF2B0503,
        antiCollisionContainer = 0xFF3A1512,
        onAntiCollisionContainer = 0xFFFFD9D4,
        contrail = 0xFFB9E6FA,
        orbDeep = 0xFF0A3550,
        orbLight = 0xFFE8F7FF
    )

    val Light = Scheme(
        canvas = 0xFFF3F6F8,
        surface1 = 0xFFFFFFFF,
        surface2 = 0xFFE8EEF2,
        surface3 = 0xFFDCE4E9,
        hairline = 0xFFD3DCE2,
        outline = 0xFF8C9BA6,
        text = 0xFF0D1317,
        text2 = 0xFF4B5B66,
        primary = 0xFF0B6E99,
        onPrimary = 0xFFFFFFFF,
        primaryContainer = 0xFFD3ECF8,
        onPrimaryContainer = 0xFF04273A,
        runway = 0xFF12784A,
        onRunway = 0xFFFFFFFF,
        runwayContainer = 0xFFD5F2E2,
        beacon = 0xFF8A5300,
        beaconContainer = 0xFFFBEBCF,
        antiCollision = 0xFFC2321F,
        onAntiCollision = 0xFFFFFFFF,
        antiCollisionContainer = 0xFFFBDDD8,
        onAntiCollisionContainer = 0xFF4A0E07,
        contrail = 0xFF3A97C4,
        orbDeep = 0xFF063B57,
        orbLight = 0xFFCDEBFA
    )

    fun forDark(isDark: Boolean): Scheme = if (isDark) Dark else Light

    /** ARGB `Long` → `Int` for `android.graphics` / View APIs. */
    fun Long.argb(): Int = this.toInt()

    /** Same colour with a new alpha (0..255), for View drawables. */
    fun Long.withAlpha(alpha: Int): Int = (this.toInt() and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)
}
