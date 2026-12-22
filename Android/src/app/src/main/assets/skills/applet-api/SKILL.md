---
name: applet-api
description: Headless Applet runtime API: list installed applets, install (publish) new applet DSL and run applet commands via API without opening any UI. Use when the user wants an applet to do something (NFC, radio, files, HID), to see available applets, or to create and run a new applet capability on the phone.
---

# Applet runtime API (headless)

The Applet runtime is a separate app on the phone (`tech.bagilov.applet`). It can list, install and
run small "applets" written in a mini-DSL. Everything below works **headlessly**: no Activity is
opened and the command output is returned directly to you.

## Tools you call

### `list_applets {}`
Returns installed applets with their descriptions and commands, one per line:
`- <name>: <description> | commands: cmd1, cmd2`. Use it before guessing an applet name or command.
If the Applet runtime is not installed, the result is `failed: Applet runtime is not installed`.

### `run_applet {"name": "<applet>", "command": "<command>"}`
Runs one command of an installed applet headlessly and returns its log output:
- success: `succeeded: applet '<name>' command '<command>' ran headlessly` followed by
  `output:` and the command's log lines (each `log ...` call is one line, capped at 4000 chars);
- failure: `failed: <error>` (unknown applet, unknown command with the list of valid commands, or an
  applet error line).
Some primitives need the foreground UI (only `nfcread`), those fail in headless mode.
If the Applet runtime has no headless API, the tool falls back to opening the Applet UI deeplink.

### `install_applet {"source": "<DSL text>", "run_command": "<optional command>"}`
Validates and publishes new applet DSL (origin `agent`), headlessly. The result is
`succeeded` (or `failed: <reason>`) followed by the installer's lines
(`published applet <name> ...`). If `run_command` is given it is executed right after a successful
install and its output is appended (same format as `run_applet`). The applet is then addressable by
name with `run_applet` / `schedule_applet`.

### `schedule_applet {"name": "<applet>", "command": "<cmd>", "delay_minutes": 10, "title"?: "...", "message"?: "..."}`
Schedules a notification at now + delay (minutes, >= 0, clamped to 30 days; rounded up to the next
whole minute so it never fires early; planned for the next day when the time already passed).
Tapping the notification opens the Applet UI and auto-runs the command. Scheduled runs are
tap-gated, not headless.

## Underlying headless API (what the tools use)

The Applet runtime exposes a ContentProvider at authority `tech.bagilov.applet.catalog`:

- **List** — `content://tech.bagilov.applet.catalog/applets`
  `query()` returns columns: `name`, `description`, `commands` (comma-separated), `origin`,
  `version`. Read-only.
- **Run** — `ContentResolver.call(uri, "run", null, extras)` with extras:
  `name` (String), `command` (String), optional `vars` (Bundle of String values used as `$var`).
  Returns a Bundle: `ok` (Boolean), `lines` (`ArrayList<String>`, the command's log lines),
  `error` (String, empty when ok).
- **Install** — `ContentResolver.call(uri, "install", null, extras)` with extras:
  `source` (String, DSL), optional `origin` (String, default `agent`).
  Returns a Bundle: `ok` (Boolean), `lines` (`ArrayList<String>`), `error` (String).

Calls run off the UI thread; `run` is synchronous and waits for the command (budgets: <= 200
primitive calls and <= 60 s per command).

## Applet DSL

Lines; empty lines and `#` comments are ignored; indentation does not matter. First line is
`applet <name>` (legacy keyword `module` also accepted). Names/commands/fields: `[A-Za-z0-9_.-]+`.
Strings are in double quotes.

```
applet <name>
author "<text>"          # optional
version "<text>"         # optional
description "<text>"     # optional
command <cmd>
  <primitive> [args...]
  repeat <n>             # n=1..20, nesting <= 3
    <primitive> [args...]
  end
end
ui                       # optional; without it the UI shows a Run button per command
  title "<text>"
  label "<text>"
  input <name> <text|number> ["<default>"]
  button "<caption>" -> <command>
  separator
end
```

### Primitives (the only allowed ops; radio sandbox + files, no shell/network)

`log <text>` · `sleep <ms<=5000>` · `status` ·
`ble`/`wifi`/`bt`/`gnss`/`gnssraw`/`sensors`/`sensorstream` `[budget ms<=15000]` · `wifiinfo` ·
`cell` · `uwb` · `gatt [address]` · `beacon <json>` · `hid <json>` · `hotspot <json>` ·
`mock <json>` · `hce <json>` · `nfcread [budget ms<=15000]` (needs the foreground Applet UI
activity, so it fails in headless mode).

File primitives (JSON arguments, paths relative to the app's sandbox; `..` is rejected; need
All files access in the Applet app): `fwrite {"path","text","append"}` · `fread {"path"}` ·
`fmove {"from","to","overwrite"}` · `fcopy {"from","to","overwrite"}` · `flist {"path"}` ·
`fdelete {"path","recursive"}` · `fmkdir {"path"}`.

### Validation rules (install rejects violations)

- At least one command. Command names must not be reserved (`ping status log clones sweep emulate
  disarm live cell uwb sensors gnss wifi bt ble gatt gnssraw wifiinfo sensorstream beacon hid
  hotspot mock hce module.install module.list module.remove module.begin module.chunk module.end`).
- Only known primitives; every `ui` button must point to a command of the same applet.
- Source <= 65536 chars; command execution budgets <= 200 calls and <= 60 s.
- Command names must not clash with already installed applets.

`$name` in primitive arguments is substituted from the matching `input` on run: `number` into
unquoted JSON slots (`{"major":$major}`), `text` into quotes (`log "Hi, $name"`).

## Examples

### A headless "note writer" applet

```
applet note_writer
description "Write a note into the shared sandbox"
command write
  fmkdir {"path":"Notes"}
  fwrite {"path":"Notes/$name.txt","text":"$text"}
  flist {"path":"Notes"}
end
```

1. `install_applet {"source": "...the DSL above...", "run_command": "write"}` — headless install
   and run (note: `write` uses `$name`/`$text`, so provide them via UI or another command without
   variables for headless use).
2. Or `run_applet {"name": "note_writer", "command": "write"}` for later runs.
3. `list_applets {}` to confirm it is published.

### A simple log applet without variables

```
applet ping_applet
description "Logs a greeting"
command hello
  log "hello from applet"
end
```

`install_applet {"source": "...", "run_command": "hello"}` → output line `hello from applet`.

## Constraints and rules

- Respond in the SAME language as the user's original prompt.
- Before running, use `list_applets {}` unless you just installed the applet.
- If the needed capability is missing, write applet DSL (this skill) and call `install_applet`;
  then run it with `run_applet` (or pass `run_command` to install).
- Do not claim success if the tool returned `failed: ...`; report the error text.
- Scheduled applet runs are triggered by tapping the notification; they are not headless.
