<p align="center">
  <a href="../../README.md">English</a> · <a href="README.zh-CN.md">简体中文</a> · <a href="README.es.md">Español</a> · <b>Français</b> · <a href="README.ar.md">العربية</a>
</p>

<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="../../assets/skypilot-banner-dark.svg" />
    <source media="(prefers-color-scheme: light)" srcset="../../assets/skypilot-banner-light.svg" />
    <img alt="SkyPilot — Pilote IA open-source natif pour Android" src="../../assets/skypilot-banner-dark.svg" width="100%" />
  </picture>
</p>

# SkyPilot v3.5 — Pilote IA Open-Source 100% Natif sur Android

**SkyPilot** est un agent IA multimodal voix + vision open-source qui tourne **100% nativement sur Android** — sans PC, sans câble ADB et sans serveur relais. Choisissez librement **Gemini Live**, **OpenAI Realtime**, **Claude Vision**, **OpenRouter** ou votre serveur local **Ollama / vLLM**, avec 39 outils vérifiés et une sécurité appliquée directement dans le code.

<p align="center">
  <a href="https://github.com/omarourrami0-droid/skypilot-android/releases/download/v3.5.0/SkyPilot-v3.5-Launch-Film.mp4">
    <img src="../../assets/skypilot-demo.gif" alt="Aperçu de SkyPilot v3.5" width="88%" />
  </a>
  <br />
  <sub>
    <a href="https://omarourrami0-droid.github.io/skypilot-android/"><b>Site Officiel</b></a> ·
    <a href="https://github.com/omarourrami0-droid/skypilot-android/releases/download/v3.5.0/SkyPilot-v3.5.0-android.apk"><b>Télécharger APK v3.5.0</b></a> ·
    <a href="https://github.com/omarourrami0-droid/skypilot-android/releases/download/v3.5.0/SkyPilot-v3.5-Explainer-Full.mp4"><b>Voir la démo expliquée complète (1m51s)</b></a>
  </sub>
</p>

## Points Clés

- **Multi-Fournisseurs (BYOK ou 100% Local) :** Basculez instantanément entre `Gemini Live`, `OpenAI Realtime`, `Claude Vision`, `OpenRouter` ou `Ollama / vLLM` en réseau local.
- **Forteresse de Sécurité en Code (56/56 tests · 0 alerte CodeQL) :** StrongBox TEE Keystore, suivi de contamination anti-injection de prompt (*Taint Tracking*), protection contre les homoglyphes, Bouclier de Confidentialité multi-fenêtres (banque/2FA) et maintien physique 1,0s pour les actions sensibles.
- **Commandes Locales 0ms + Arrêt Vocal Immédiat :** Lampe torche, Wi-Fi, volume, navigation et mot d'arrêt d'urgence exécutés hors ligne.
- **Déverrouillage Universel :** Glissement, PIN, mot de passe et schéma 3×3 protégés par biométrie avec fusible à 2 échecs.
- **Compatibilité Android 11–15+ :** Fonctionne via Accessibilité seule (ou Shizuku optionnel `<25ms`) avec assistant OEM intégré (Samsung, Xiaomi, OPPO/OnePlus, Vivo, Huawei, Pixel).

## Démarrage Rapide

1. Téléchargez `SkyPilot-v3.5.0-android.apk` depuis [Releases](https://github.com/omarourrami0-droid/skypilot-android/releases) et vérifiez le condensat dans `SHA256SUMS.txt`.
2. Ouvrez **SkyPilot → Settings**, sélectionnez votre moteur IA et enregistrez votre clé ou endpoint local.
3. Activez le **Service d'Accessibilité** et le micro, touchez l'orbe principal et parlez naturellement.

---
Licence [MIT](../../LICENSE) · Documentation complète : [README.md](../../README.md) · Sécurité : [SECURITY.md](../../SECURITY.md).
