---
name: file-manager
description: Read, write, list, and delete text files in the app's Agent Files sandbox, import files from the device, and save into user-granted folders.
---

# File manager

Manage files inside a sandboxed folder on the device. Every sandbox path is
relative to the sandbox root, which lives in the app's
`Android/data/.../files/agent_files` directory (visible from a computer over
USB or from a file manager). You cannot access sandbox paths outside this root.

The user can also grant **save directories** (e.g. Download or Documents) via
the system folder picker. Files written there are ordinary device files the
user can move and share. Use `list_save_directories` to see granted folders.

Always use forward slashes in paths (e.g. `notes/todo.txt`).

## Sandbox actions

### 1. List files
Call `run_intent` with:
- **intent**: `list_files`
- **parameters**: JSON with:
  - `path`: String. Directory to list, relative to the sandbox root. Empty string = root.
  - `directory`: String (optional). When set, list inside this granted save directory instead of the sandbox.

### 2. Read a file
Call `run_intent` with:
- **intent**: `read_file`
- **parameters**: JSON with:
  - `path`: String. Sandbox-relative path of the file to read (UTF-8 text, max 1 MB).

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

## Whole-device access (optional)

When the user enables **All files access** (Files panel → "All files access"),
the special directory name `device` addresses the shared device storage
(Download, Documents, DCIM, …):

- `list_files` with `{"directory":"device","path":"Download"}` lists device folders.
- `read_file` with `{"directory":"device","path":"Download/notes.txt"}` reads a device file.
- `write_file` with `{"directory":"device","path":"Download/out.txt","content":"..."}` saves to device storage.
- `import_device_file` with `{"path":"Download/notes.txt"}` copies a device file into the sandbox `imports/`.
- `file_search` covers device storage automatically (hits prefixed `device:`); use `path: "device"` to search only there, or a granted folder name to search only that folder (hits prefixed `tree:<name>/`).

Without the grant, `device` calls fail with a clear message — fall back to
`pick_file` or granted save directories. Never delete files in device storage.

## Rules

- Never invent a path outside the sandbox. For locations the user names that
  are not granted, use `choose_save_directory` or explain the limitation.
- Only UTF-8 text files are supported for reading and writing in the sandbox;
  imported binary files can be exported but not read as text.
- After a write, export, or delete, briefly confirm what changed, including the path.