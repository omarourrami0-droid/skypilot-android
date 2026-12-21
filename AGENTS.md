# SkyPilot — Android Mobile UI/UX Contract (AGENTS.md & CLAUDE.md)

Rules enforced for every UI/UX edit in this Jetpack Compose (Material 3) project:
1. **Material 3 Native First:** Use `Scaffold`, `NavigationBar` (compact) / `NavigationRail` (width >= 600dp), `ModalBottomSheet`, `SnackbarHost`, and Material color roles (`MaterialTheme.colorScheme.*`). Never hardcode raw hex colors inside screen composables.
2. **Edge-to-Edge & IME:** `MainActivity` calls `enableEdgeToEdge()` and sets `window.isNavigationBarContrastEnforced = false`. Always pass `Scaffold`'s `innerPadding` to list `contentPadding` with `consumeWindowInsets(innerPadding)` — never double-pad IME or system bars.
3. **Touch Targets & Thumb Zone:** Primary navigation and live session controls live in the bottom thumb zone. Every interactive control must have a touch target >= `48×48 dp` with >= `8 dp` separation and clear press/haptic feedback.
4. **Vector-Only Iconography:** Zero emoji as structural icons (including in `FloatingHudController`). Use Material Rounded icons or authored XML VectorDrawables consistently.
5. **60/120fps Compose Performance:** Defer high-frequency animated values (audio energy, orb pulse) to Layout/Draw phases via lambda providers + `Modifier.drawWithCache` / `Modifier.graphicsLayer`. Provide both primitive `key` and `contentType` on every `LazyColumn` `items` block.
6. **Accessibility & Motion:** All sizes in `sp`, contrast >= 4.5:1 across dark and light schemes, explicit `contentDescription` / semantics for standalone controls, and full respect for Android's `ANIMATOR_DURATION_SCALE == 0f` (Reduced Motion).
