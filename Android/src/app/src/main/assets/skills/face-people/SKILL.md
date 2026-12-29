---
name: face-people
description: Index faces in the on-device photo library into people collections, list people, rename/merge/hide collections, move faces between people and inspect a person's photos. Use for "find photos with me", "group people on photos", "who is on my photos", "name this person", "show photos of <name>", "hide this person", "move this face to another person".
---

# People (on-device faces)

Everything runs on-device through `run_intent`; embeddings and centroids live in `face_rag.db`
(SCRFD detector + ArcFace embeddings via ONNX Runtime). No data leaves the phone. Person names
are assigned ONLY when the user (or the agent, on an explicit request) sets them via `face_rename`.

## Workflow

1. **Index faces** — `face_index {"force": false, "folder": "", "date_from_ms": 0, "date_to_ms": 0}`:
   starts a background job over unprocessed/changed photos (optionally filtered by folder or date
   range). Poll `face_index_status {}` for `running/total/processed/faces/failed/remaining/elapsed`
   and stop with `face_index_stop {}`. Re-running skips already processed photos; `"force": true`
   reprocesses them. The first run asks for photo permission.
2. **List people** — `face_collections {"include_hidden": false}` returns collections:
   `id`, name, face count, hidden/locked flags. Unnamed collections are shown as `Человек <id>`.
3. **Inspect one person** — `face_collection {"id": 1, "limit": 200}` returns the person's faces
   with face id, media id/title/date/uri. Use media/photo intents to act on a photo.
4. **Name / fix clusters**:
   - `face_rename {"id": 1, "name": "Mom"}` — set a name (explicit user request only).
   - `face_merge {"source": 2, "target": 1}` — merge duplicate clusters into one person.
   - `face_hide {"id": 3, "hidden": true}` — hide a person from the visible list (`false` to unhide).
   - `face_move {"faces": ["img_1#0", "img_2#1"], "target": 2}` — move individual faces
     (from `face_collection`) into the existing person `target`; `target: 0` (or omitted) creates a
     new person. Centroids of source and target are recomputed; an emptied source is removed.

## Backup and restore

The AI Gallery metadata backup (`ai_gallery_backup_export` / `ai_gallery_backup_import`, schema 2)
stores media tags/descriptions together with people metadata: collection names, hidden/locked
flags and centroid embeddings. On restore, centroids are matched one-to-one to current clusters
(cosine >= 0.35). Names for people not yet indexed are kept as pending in `face_rag.db` and applied
automatically when `face_index` later builds a matching cluster.

## Notes
- Clustering threshold is 0.40 (top-1 centroid online clustering); faces from one photo never
  create duplicate assignments for the same cluster.
- Hidden collections still receive matching faces during indexing (hidden people stay hidden).
- If decoding fails on a specific photo, the job records the error and continues; `failed=N` in
  status shows how many photos were skipped.
