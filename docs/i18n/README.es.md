<p align="center">
  <a href="../../README.md">English</a> · <a href="README.zh-CN.md">简体中文</a> · <b>Español</b> · <a href="README.fr.md">Français</a> · <a href="README.ar.md">العربية</a>
</p>

<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="../../assets/skypilot-banner-dark.svg" />
    <source media="(prefers-color-scheme: light)" srcset="../../assets/skypilot-banner-light.svg" />
    <img alt="SkyPilot — Piloto IA open-source nativo para Android" src="../../assets/skypilot-banner-dark.svg" width="100%" />
  </picture>
</p>

# SkyPilot v3.5 — Piloto de IA Open-Source 100% Nativo en Android

**SkyPilot** es un agente multimodal de voz y visión de código abierto que corre **100% de forma nativa en tu teléfono Android** — sin PC, sin cables ADB y sin servidores intermediarios. Conecta **Gemini Live**, **OpenAI Realtime**, **Claude Vision**, **OpenRouter** o tu propio servidor local **Ollama / vLLM**, y ejecuta 39 herramientas verificadas con seguridad aplicada directamente en código.

<p align="center">
  <a href="https://github.com/omarourrami0-droid/skypilot-android/releases/download/v3.5.0/SkyPilot-v3.5-Launch-Film.mp4">
    <img src="../../assets/skypilot-demo.gif" alt="Vista previa de SkyPilot v3.5" width="88%" />
  </a>
  <br />
  <sub>
    <a href="https://omarourrami0-droid.github.io/skypilot-android/"><b>Sitio Web</b></a> ·
    <a href="https://github.com/omarourrami0-droid/skypilot-android/releases/download/v3.5.0/SkyPilot-v3.5.0-android.apk"><b>Descargar APK v3.5.0</b></a> ·
    <a href="https://github.com/omarourrami0-droid/skypilot-android/releases/download/v3.5.0/SkyPilot-v3.5-Explainer-Full.mp4"><b>Ver video explicativo completo (1m51s)</b></a>
  </sub>
</p>

## Características Principales

- **Cualquier Proveedor de IA (BYOK o Local):** Cambia en un toque entre `Gemini Live`, `OpenAI Realtime`, `Claude Vision`, `OpenRouter` u `Ollama / vLLM` en red local.
- **Fortaleza de Seguridad en Código (56/56 tests · 0 alertas CodeQL):** StrongBox TEE Keystore, rastreo anti-inyección de prompts (*Taint Tracking*), defensa contra homóglifos, Escudo de Privacidad multiventana para apps bancarias/2FA y confirmación física de 1 segundo.
- **Comandos Locales en 0ms + Parada de Emergencia por Voz:** Linterna, Wi-Fi, volumen, navegación y detención inmediata sin pasar por la nube.
- **Desbloqueo Universal:** Deslizamiento, PIN, contraseña y patrón 3×3 cifrados en hardware con bloqueo automático tras 2 fallos.
- **Compatible con Android 11–15+:** Funciona con Accesibilidad (y Shizuku opcional `<25ms`) con guía integrada para Samsung, Xiaomi, OPPO/OnePlus, Vivo, Huawei y Pixel.

## Inicio Rápido

1. Descarga `SkyPilot-v3.5.0-android.apk` desde [Releases](https://github.com/omarourrami0-droid/skypilot-android/releases) y verifica su firma con `SHA256SUMS.txt`.
2. Abre **SkyPilot → Settings**, elige tu proveedor de IA y guarda tu clave o endpoint local.
3. Activa el **Servicio de Accesibilidad** y el micrófono, toca el orbe principal y comienza a hablar.

---
Licencia [MIT](../../LICENSE) · Documentación completa en [README.md](../../README.md) · Seguridad en [SECURITY.md](../../SECURITY.md).
