---
name: device-apps
description: List the apps installed on this device, check whether a specific app is present, find an app's package name, or count installed apps.
---

# Device apps

Answer questions about which apps are installed on the phone (e.g. "what apps
are on my phone?", "is Telegram installed?", "how many apps do I have?").

## Instructions

Call the `list_apps` tool with these parameters:
- **query**: Optional filter text matched against the app name or package name
  (case-insensitive). Use an empty string `""` to list all apps. When the user
  asks about a specific app, pass its name as the filter (e.g. `"telegram"`).
- **launchableOnly**: `"true"` to list only apps that appear in the launcher
  (the normal case), `"false"` to include every installed package (system
  services and libraries too). Use `"true"` unless the user explicitly asks for
  all packages.

The tool returns a JSON array of `{"name": ..., "package": ...}` objects and a
`count` of matches.

**Constraints:**
- Respond in the SAME language as the user's original prompt.
- For "what apps are installed", give a concise, readable list of app names and
  the total count. Do not dump raw package names unless the user asks for them.
- For "is X installed?", filter by X and state clearly whether it is present;
  give its package name when found.
- If filtering returns zero matches, say the app was not found on the device.
- If the list is very long, summarize the count and show a representative
  subset rather than an exhaustive dump.