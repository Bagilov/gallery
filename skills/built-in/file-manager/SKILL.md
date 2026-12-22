---
name: file-manager
description: Read, write, list, and delete text files in the app's Agent Files sandbox; create folders and move files in place (one at a time or many at once with move_files) across the whole device storage (Download, Documents, DCIM); browse and read device files, import them, and save into user-granted folders.
---

# File manager

Manage files inside a sandboxed folder on the device. Every sandbox path is
relative to the sandbox root, which lives in the app's
`Android/data/.../files/agent_files` directory (visible from a computer over
USB or from a file manager). You cannot access sandbox paths outside this root.

**You can also reach the real device filesystem.** Absolute device paths such as
`/sdcard/Download/report.log` or `/storage/emulated/0/Download/report.log` are
routed to shared device storage automatically, and `directory: "device"` with a
relative path (`Download/report.log`) does the same. This needs the user-granted
**All files access**; see "Storage access" below. Never tell the user you can
only see your sandbox — request access or use a picker instead.

The user can also grant **save directories** (e.g. Download or Documents) via
the system folder picker. Files written there are ordinary device files the
user can move and share. Use `list_save_directories` to see granted folders.

Always use forward slashes in paths (e.g. `notes/todo.txt`).

## Storage access

### Check what is reachable
Call `run_intent` with:
- **intent**: `storage_status`
- **parameters**: `{}`

Returns `sandboxRoot`, `deviceRoot`, `deviceAccessGranted`, `saveDirectories`
and `nextStep`. Call this first when a task involves device files and you are
unsure about access.

### Ask for All files access
When `deviceAccessGranted` is false (or a device call fails with "all files
access is not granted"), call `run_intent` with:
- **intent**: `request_all_files_access`
- **parameters**: `{}`

The system settings page opens. Tell the user to enable the toggle for this app
and to ask you again afterwards; Android may restart the app. Then retry the
original file call. If the user declines, fall back to `pick_file` (they pick
the exact file) or `choose_save_directory` (they grant a folder).

## Sandbox actions

### 1. List files
Call `run_intent` with:
- **intent**: `list_files`
- **parameters**: JSON with:
  - `path`: String. Directory to list, relative to the sandbox root. Empty string = root. An absolute device path (`/sdcard/Download`) lists that device folder.
  - `directory`: String (optional). `device` for shared storage, or a granted save directory name. When set, list inside that area instead of the sandbox.

### 2. Read a file
Call `run_intent` with:
- **intent**: `read_file`
- **parameters**: JSON with:
  - `path`: String. Sandbox-relative path of the file to read (UTF-8 text, max 1 MB), or an absolute device path (`/sdcard/Download/notes.txt`) when All files access is granted.
  - `directory`: String (optional). `device` for shared storage, or a granted save directory name.

### 3. Write a file
Call `run_intent` with:
- **intent**: `write_file`
- **parameters**: JSON with:
  - `path`: String. File path (sandbox-relative, or relative to `directory` when set).
  - `content`: String. The full text to write.
  - `append`: Boolean (optional, default false). Append instead of overwriting.
  - `directory`: String (optional). Name of a granted save directory. When set, the file is saved directly into that user folder instead of the sandbox.

### 4. Delete a file or folder
Call `run_intent` with:
- **intent**: `delete_file`
- **parameters**: JSON with:
  - `path`: String. Sandbox-relative path to delete. The sandbox root itself cannot be deleted.

## Organize files in place (mkdir / move_file / move_files)

Use these to tidy files into folders **without copying them into the sandbox**.
They work in the sandbox and, with All files access, across shared device
storage. A move never overwrites an existing destination and never deletes data.
Prefer `move_files` to relocate many files in one call instead of one
`move_file` per file.

### Create a folder
Call `run_intent` with:
- **intent**: `mkdir`
- **parameters**: JSON with:
  - `path`: String. Folder to create (parents are created too). Sandbox-relative, or a device path.
  - `directory`: String (optional). `device` to create the folder in shared storage.

Examples:
- Sandbox: `{"path":"notes/2026"}`.
- Device: `{"directory":"device","path":"Archives"}` creates `/storage/emulated/0/Archives`.
- Device absolute: `{"path":"/storage/emulated/0/Installers"}`.

### Move a file or folder
Call `run_intent` with:
- **intent**: `move_file`
- **parameters**: JSON with:
  - `path`: String. Source file or folder.
  - `destination`: String. Target path (file or folder). Must be in the **same area** as `path`.
  - `directory`: String (optional). Set `device` for **both** paths to move within shared storage.

The destination's parent folders are created automatically. Moving a file into
an existing folder keeps its name; give a full target path to also rename it.

Examples (organize shared storage):
- `{"directory":"device","path":"Download/app.apk","destination":"Installers/app.apk"}`.
- `{"directory":"device","path":"Download/photos.zip","destination":"Archives/photos.zip"}`.
- Move a whole folder: `{"directory":"device","path":"Download/scan","destination":"Documents/scan"}`.
- Absolute paths work too: `{"path":"/sdcard/Download/a.pdf","destination":"/sdcard/Documents/a.pdf"}`.

### Move many files at once (preferred for sorting)
Call `run_intent` with:
- **intent**: `move_files`
- **parameters**: JSON with:
  - `paths`: Array of strings. Source files/folders to move; each keeps its name.
  - `destination`: String. The folder that receives them (created if missing).
  - `directory`: String (optional). Set `device` for **all** paths to sort shared storage.

One call moves the whole list; a bad entry (missing, name collision) is reported
as a failure without stopping the rest. This is much faster than one `move_file`
per file.

Examples (sort shared storage):
- `{"directory":"device","paths":["Download/a.pdf","Download/b.pdf","Download/c.zip"],"destination":"Archives"}`.
- `{"directory":"device","paths":["Download/x.apk","Download/y.apk"],"destination":"Installers"}`.
- Absolute sources work too: `{"paths":["/sdcard/Download/scan1.jpg","/sdcard/Download/scan2.jpg"],"destination":"/sdcard/Documents"}`.

To sort many files: `list_files` a folder, `mkdir` the category folders once,
then one `move_files` per category with all its files in `paths`. Confirm the
moves afterwards. Use `move_file` only for a single file or to rename on move.

### Sort a whole folder for free (organize_files)
To organize an entire folder without many model round-trips, call `run_intent`
with:
- **intent**: `organize_files`
- **parameters**: `{"path":"Download"}` (the folder to sort; defaults to Download).

This starts a separate background process that uses the **on-device model**
(free, no API) to categorize the files and move them into Archives, Installers,
Documents, Media, Personal, and Other in one pass. It returns immediately; tell
the user the organize is running in the background. Prefer this over sorting
file-by-file yourself. Nothing is deleted.

## Device file actions

### 5. Pick files from the device
When the user wants you to work with a file from their device, call `run_intent` with:
- **intent**: `pick_file`
- **parameters**: JSON with:
  - `mime_types`: Array of strings (optional), e.g. `["text/plain", "application/pdf"]`. Omit for any file.

The system picker opens; picked files are copied into the sandbox `imports/`
folder and the result lists their sandbox paths. Read them with `read_file`.

### 6. List granted save directories
Call `run_intent` with:
- **intent**: `list_save_directories`
- **parameters**: `{}`

Returns the names of folders the user granted for saving.

### 7. Ask for a save directory
When no directory is granted yet (or the user wants a new one), call `run_intent` with:
- **intent**: `choose_save_directory`
- **parameters**: `{}`

The system folder picker opens; the result contains the granted directory name.

### 8. Export a sandbox file to a user folder
Call `run_intent` with:
- **intent**: `export_file`
- **parameters**: JSON with:
  - `path`: String. Sandbox-relative file to export.
  - `directory`: String (optional). Target granted directory name. When omitted and exactly one directory is granted, it is used; when none is granted, the folder picker opens automatically.
  - `fileName`: String (optional). Target file name; defaults to the source name.

## Whole-device access

With **All files access** granted (Files panel → "All files access", or the
`request_all_files_access` intent), the special directory name `device`
addresses the shared device storage (Download, Documents, DCIM, …):

- `list_files` with `{"directory":"device","path":"Download"}` lists device folders.
- `read_file` with `{"directory":"device","path":"Download/notes.txt"}` reads a device file.
- `read_file` with `{"path":"/sdcard/Download/notes.txt"}` reads the same file; absolute
  device paths are routed to device storage automatically.
- `write_file` with `{"directory":"device","path":"Download/out.txt","content":"..."}` saves to device storage.
- `mkdir` with `{"directory":"device","path":"Archives"}` creates a folder in device storage.
- `move_file` with `{"directory":"device","path":"Download/a.zip","destination":"Archives/a.zip"}` moves a device file in place (no copy into the sandbox).
- `import_device_file` with `{"path":"Download/notes.txt"}` copies a device file into the sandbox `imports/`.
- `file_search` covers device storage automatically (hits prefixed `device:`); use `path: "device"` to search only there, `path: "/sdcard/Download"` to search one device folder, or a granted folder name to search only that folder (hits prefixed `tree:<name>/`).

Without the grant, device calls fail with a message naming the next step.
Follow this ladder, in order, and never stop at "I only have a sandbox":
1. `request_all_files_access` → ask the user to enable the toggle → retry.
2. `pick_file` → the user picks the file; it lands in `imports/`.
3. `choose_save_directory` → the user grants a folder; use it via `directory`.

Never delete files in device storage; `delete_file` is sandbox-only. To tidy
device files, **move** them with `move_file` (relocates in place, keeps the data)
rather than importing copies into the sandbox. `import_device_file` makes a copy
in `imports/`; use it only when you need to read or edit a device file's content.

## Rules

- Sandbox paths are relative; device paths may be absolute (`/sdcard/…`) or
  relative with `directory: "device"`. Do not invent sandbox paths for files the
  user located on the device.
- Only UTF-8 text files are supported for reading and writing in the sandbox;
  imported binary files can be exported but not read as text.
- `move_file` needs `path` and `destination` in the same area; set
  `directory: "device"` for both when organizing shared storage. It refuses to
  overwrite an existing destination.
- `move_files` needs every entry of `paths` and `destination` in the same area.
  Use it to sort many files in one call; it reports per-file failures and keeps
  going. Never overwrite an existing destination.
- After a write, export, move, or delete, briefly confirm what changed, including the path.