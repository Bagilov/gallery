---
name: media-rag
description: Index all photos and videos on the phone into an on-device RAG index (EmbeddingGemma image embeddings), search them by meaning, and tag them (manually or automatically with the local vision Gemma model). Use for "find photos of X", "tag my photos", "organize the gallery", "what did I photograph".
---

# Media RAG (photos + videos)

Everything runs on-device through `run_intent`; the index is stored in `media_rag.db` and persists
between chats.

## Workflow

0. **Inspect the library first** — `media_library {"videos": true}`: returns counts of photos and
   videos, **folders (buckets) with counts**, date range and how many items are already indexed.
   Use it to answer "what is on the phone" and to choose a filter when the user's instruction
   mentions a subset (e.g. "photos from Camera only", "last week", "no videos").
1. **Index** — `media_index {"videos": true}`: no start limit — scans the entire library (or the
   filtered subset: `"folder": "Camera"`, `"date_from_ms"`, `"date_to_ms"`, `"force": true` to
   re-embed, `"videos": false` to skip videos) and starts a **background indexing job**
   (foreground service, adaptive pacing, background priority) for every unindexed/changed photo
   and video; it returns immediately with the queued count. Poll `media_index_status {}` for
   `running/total/indexed/failed/remaining/elapsed` and stop with `media_index_stop {}` if needed.
   Progress is persisted in `media_rag.db`; an interrupted job resumes on the next `media_index`.
   **Duplicates are detected automatically** (content hash: size + SHA-256 of the first/last 128 KB)
   and skipped — they are never embedded or indexed; `media_index_status` shows `duplicates=N`.
   First run needs the photo/video permission (asked automatically).
2. **Search** — `media_search {"query": "sunset on the beach", "top_k": 5}`: embeds the text query
   with the same model and returns the closest items by cosine similarity
   (`- img_123 | image | "title" | score=0.83 | tags=[...] | uri=content://...`). Optional `"tag"`
   filters by an exact tag.
3. **Tags**:
   - `media_tag {"id": "img_123", "tags": ["beach", "sunset"], "append": false}` — set (or append)
     tags manually. Optional `"favorite": true` marks the item as a MediaStore favorite (it then
     appears in the stock OEM gallery's «Избранное/Favorites» album), `"album": "beach"` copies the
     photo into the album folder `Pictures/AI Agent - beach/` (visible as an album in the stock
     gallery). Note: the stock gallery's "Details/Сведения" does NOT display EXIF/XMP descriptions;
     favorites and albums are the visible cross-app mechanisms. `media_auto_tag` results can be
     pushed to the gallery the same way via a following `media_tag` call with `favorite`/`album`.
   - `media_auto_tag {"ids": [], "limit": 5}` — for the given ids (or the first untagged items)
     the local vision Gemma model produces 3–5 tags and a one-sentence description, stored in the
     index.
4. **List** — `media_list {"tag": "beach", "limit": 20}` (or empty tag for all) to inspect what is
   indexed and which tags/descriptions exist.

## Notes
- Indexing uses only image frames for videos (thumbnail), so video results are keyed by their
  cover frame.
- If `media_index` fails with "EmbeddingGemma model is not downloaded", tell the user to download
  the EmbeddingGemma-2 model (Models screen).
- If `media_auto_tag` fails, a vision model (Gemma-4-E4B-it) must be downloaded.
- Use `media_search` instead of guessing ids; use `media_list` to verify tags after tagging.
