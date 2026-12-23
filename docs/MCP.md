# Use a real Android phone from an AI program

SkyPilot can act as an [MCP](https://modelcontextprotocol.io) server. Claude Code, Cursor or any other program that speaks MCP over HTTP can then see the phone's screen and use its apps.

## Connect

1. In SkyPilot: **Settings → Use from a computer**, and switch it on. A notification stays visible while it is on.
2. On the computer, with the phone connected by cable or wireless debugging:

   ```bash
   adb forward tcp:8765 tcp:8765
   ```

3. Add the server. The app shows this command with your token.

   ```bash
   claude mcp add --transport http phone http://127.0.0.1:8765/mcp --header "Authorization: Bearer YOUR_TOKEN"
   ```

   For Cursor, in `~/.cursor/mcp.json`:

   ```json
   { "mcpServers": { "phone": { "url": "http://127.0.0.1:8765/mcp", "headers": { "Authorization": "Bearer YOUR_TOKEN" } } } }
   ```

4. Try: *"Take a look at my phone and tell me which app is open."*

## Tools

`see_screen`, `read_screen_text`, `tap_element`, `tap_text`, `tap`, `tap_sequence`, `double_tap`, `long_press`, `swipe`, `scroll`, `type_text`, `press_key`, `open_app`, `open_url`, `open_settings_page`, `list_apps`, `toggle_setting`, `device_status`, `wait_seconds`, `show_me`.

Coordinates run from 0 to 1000 in both directions, whatever the size of the screen. Most answers contain a fresh picture and the numbered controls.

## What keeps it safe

- The server listens on `127.0.0.1` of the phone only. It cannot be reached over Wi-Fi.
- Every request needs the token. **New token** locks out every computer that knew the old one.
- Requests from web pages are refused (`Origin` and `Host` are checked).
- There are no tools for shell commands, unlocking, notifications, contacts, notes, documents, the clipboard, messages or calls.
- If a touch would send, call, pay or delete something, the phone asks you first, whatever the "Ask me before" setting says.
- Banking, authenticator and password apps are hidden, and so is SkyPilot itself.
- The round button on the screen stops it at once. What it did is filmed, on the phone only.

**The picture of your screen goes to the AI program you connected** and to the provider behind it. Switch it off when you do not need it. It does not start again by itself.

## Problems

| What you see | What to do |
|---|---|
| connection refused | Is the switch on? Run `adb forward` again: it ends when the phone disconnects. |
| 401 | The token is wrong or was renewed. Copy the command from the app again. |
| "The owner is using SkyPilot right now" | End the session on the phone first. |
| more than one device | Name the phone: `adb -s SERIAL forward tcp:8765 tcp:8765` |
