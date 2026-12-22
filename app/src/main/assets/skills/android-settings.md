---
name: android-settings
description: Find and change settings on Samsung and other phones
app: com.android.settings
---
- For Wi-Fi, Bluetooth, rotation, Do Not Disturb, airplane mode and battery saver use toggle_setting. It knows the current state.
- For brightness use device_control with set_brightness.
- Go straight to a page with open_settings_page when there is one for it.
- Tapping the search field of Settings opens another page with the real search field. Type there.
- Read the line under a setting's name first. If it already shows the wanted value, change nothing.
