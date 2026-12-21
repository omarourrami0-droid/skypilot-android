# SkyPilot 3.0 Design System — Flight Deck

Co-designed with Claude Code (Lead UI/UX Architect) & Antigravity using the full design-skill stack (`gemini-frontend-design`, `impeccable`, `frontend-design`, `taste-skill`, `taste-design`, `emil-design-eng`, `compose-skill`, `jetpack-compose-performance`, `mobile-native`, `gestures`, `edge-to-edge`, `adaptive`, `design-system`, `design-md`, `ui-ux-pro-max`).

## 1. Visual World
- **Metaphor:** Night-cockpit instrument glass. Quiet layered blue-green slate surfaces let the single bold optical centerpiece — the sculpted AGSL **Live Orb** — command focus without decorative gradients, purple AI clichés, or bordered card cages.
- **Border Discipline:** Zero borders on containers. Hierarchy comes from tonal surface elevation (`canvas` → `surface-1` → `surface-2` → `surface-3`). A `1dp` hairline is permitted ONLY as an inset divider between grouped rows and on a focused text input.

## 2. Three-Layer Token Architecture
- **Layer 1 (`SkyPilotPalette.kt`):** Plain ARGB `Long` primitives shared by Compose and the View-based `FloatingHudController` (Dark & Light verified ≥ 4.5:1 WCAG AA by `PaletteContrastTest`):
  - **Dark:** Canvas `#0D1317`, Surface-1 `#141B20`, Surface-2 `#1A2329`, Surface-3 `#222D34`, Hairline `#24303A`, Text `#ECF2F5` (16.6:1), Text-2 `#9DAEB9` (8.2:1).
  - **Light:** Canvas `#F3F6F8`, Surface-1 `#FFFFFF`, Surface-2 `#E8EEF2`, Surface-3 `#DCE4E9`, Hairline `#D3DCE2`, Text `#0D1317` (17.2:1), Text-2 `#4B5B66` (6.5:1).
  - **Signature Accents:** Horizon Sky (`#7CC7EC` dark / `#0B6E99` light), Runway Emerald (`#5FD49A` / `#12784A`), Beacon Amber (`#F2B65A` / `#8A5300`), Anti-collision Red (`#FF6B5E` / `#C2321F`), Contrail (`#B9E6FA` / `#3A97C4`).
- **Layer 2 (`SkyPilotTheme.kt`):** Material 3 `ColorScheme` + `CockpitSemanticColors`. Optional Android 12+ Material You replaces only the primary/secondary accent while preserving Flight Deck surfaces and aviation safety signals.
- **Layer 3 (Components):** `SlidingSegmentedControl`, `CockpitNavBar` / `CockpitNavRail`, `GroupedList` (`SettingsSection`, `ToggleRow`, `ActionRow`, `ReadinessStatusRow`).

## 3. Typography
- **Bundled OFL Fonts:** `IBM Plex Sans` (EN/FR) & `IBM Plex Sans Arabic` (AR) in `res/font/` (`Regular`, `Medium`, `SemiBold`, with `Bold` mapped to `SemiBold`).
- **Strict Floor:** Minimum `13sp` across all UI (except explicit `12sp` compact fallback inside the 4-way language control above `1.15×` font scale). Arabic uses `0em` display tracking (never breaking cursive joins) and `+2sp` line-height leading.
- **Scale:** Display `28/34` SemiBold, Hero Status `22/28` Medium, Body `16/24`, Secondary `14/20`, Meta/Label `13/18` Medium. All timers, counters, and timestamps enforce `fontFeatureSettings = "tnum"`.

## 4. Motion Choreography & Haptics
- **Curves (`CockpitMotion`):** `EaseOut (0.23, 1, 0.32, 1)`, `EaseInOut (0.77, 0, 0.175, 1)`, `Drawer (0.32, 0.72, 0, 1)`.
- **Press Feedback:** `0.97f` in `100ms` ease-out, critically damped `spring(1f, 900f)` on release — zero tap bounce.
- **Sliding Indicators:** `ThumbSpring = spring(0.9f, 650f)`. Single physical-pixel `leftPx` drives both `absoluteOffset` and clip-rect label inversion in both LTR and RTL.
- **AGSL Live Orb:** Fixed `iCenter`/`iRadius` unit-disc 3D lighting model (pseudo-normal + 3-step ramp + 2-octave internal flow + Fresnel rim + specular + `1.5px` edge). Renders once at `t=0` while idle with zero frame-clock reads (`0` idle jank frames). Live 48-segment VU ring reacts to isolated audio flows strictly in the draw phase.
- **Haptics (`CockpitHaptics.kt`):** Native `View.performHapticFeedback` (`CONFIRM`, `TOGGLE_OFF`, `SEGMENT_TICK`, `REJECT`, `CONTEXT_CLICK`).
- **Reduced Motion:** Respects `ANIMATOR_DURATION_SCALE == 0f` everywhere (no rotation, breathing, shader clock, or spring travel; opacity-only transitions ≤ `120ms`).
