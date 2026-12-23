---
name: media-rag
description: Index all photos and videos on the phone into an on-device RAG index (EmbeddingGemma image embeddings), search them by meaning, and tag them (manually or automatically with the local vision Gemma model). Use for "find photos of X", "tag my photos", "organize the gallery", "what did I photograph".
---

# Media RAG (photos + videos)

Everything runs on-device through `run_intent`; the index is stored in `media_rag.db` and persists
between chats.

## Workflow

1. **Index** — `media_index {"limit": 100, "videos": true}`: takes the newest photos and videos from
   MediaStore, embeds a 512px thumbnail of each with EmbeddingGemma-2 (CPU, dim 768) and stores it
   with metadata (title, date, uri). Already indexed items are skipped unless `force: true`.
   `limit` ≤ 200; first run needs the photo/video permission (asked automatically). Each call has
   a soft ~40 s budget and runs at background priority with adaptive pauses (350 ms while the app is
   visible, 20 ms in background, 1.2 s when the phone is warm or battery < 15%), so the phone stays
   responsive; the result reports `remaining≈N` — call `media_index` again to continue.
2. **Search** — `media_search {"query": "sunset on the beach", "top_k": 5}`: embeds the text query
   with the same model and returns the closest items by cosine similarity
   (`- img_123 | image | "title" | score=0.83 | tags=[...] | uri=content://...`). Optional `"tag"`
   filters by an exact tag.
3. **Tags**:
   - `media_tag {"id": "img_123", "tags": ["beach", "sunset"], "append": false}` — set (or append)
     tags manually.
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
