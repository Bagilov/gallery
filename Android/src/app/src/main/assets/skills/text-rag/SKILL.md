---
name: text-rag
description: Index texts, notes and scans (PDF/images with offline OCR text recognition) into an on-device RAG index (EmbeddingGemma-2 text embeddings), search them by meaning and read the full text. Use for "find in my notes/documents", "what does this scan/PDF say", "search my files by meaning", "save a note".
---

# Text RAG (texts + notes + scans)

Everything runs on-device through `run_intent`; the index is stored in `text_rag.db` and persists
between chats. Embeddings use the same EmbeddingGemma-2 model as media RAG (CPU). OCR uses bundled
Tesseract with Russian + English.

## Sources

- **Notes** — created/updated by the agent with `text_note` and indexed immediately.
- **Text files** — `txt`, `md`, code/text formats and `docx` in the agent sandbox
  (`agent_files`) and, when all-files access is granted, in shared `Documents` and `Download`.
- **Scans** — `pdf` and images (`jpg/png/webp/bmp/jfif`) in the same roots, recognized with OCR
  (PDF pages are rendered and OCRed; default up to 4 pages per PDF, `max_pages` changes that).

## Workflow

0. **Inspect** — `text_library {}`: counts of indexable text files / PDFs / images / notes,
   indexed docs and chunks, whether all-files access, the embedder and OCR are ready.
1. **Index** — `text_index {"folder": "", "scans": true, "text": true, "max_pages": 4}`: starts a
   **background job** that reads text files, OCRs scans, chunks, embeds and skips unchanged or
   duplicate content (`force: true` re-embeds). Returns immediately with the queued count; poll
   `text_index_status {}` (`running/total/indexed/skipped/duplicates/failed/ocr/remaining/elapsed`)
   and stop with `text_index_stop {}`. Narrow heavy scans with `folder` (path substring) or a
   smaller `max_pages`; run without `scans` to index only texts for speed. Notes queued while the
   embedder was missing are embedded by `text_index` too.
2. **Notes** — `text_note {"title": "Поездка", "text": "...", "tags": ["trip"]}` creates a note
   and embeds it immediately (returns its id, `note_...`). Update with `{"id": "note_...",
   "text": "..."}`; delete with `{"id": "note_...", "delete": true}`.
3. **Search** — `text_search {"query": "сколько стоил отель в отпуске", "top_k": 5}` returns the
   best matching chunk per document with `id | kind | "title" | score | tags | source` and a
   snippet. Optional exact filters: `"kind": "note" | "text" | "scan"` and `"tag": "..."`.
4. **Read** — `text_get {"id": "scan_...", "max_chars": 6000}` returns the stored text (for scans
   this is the OCR text) to quote or answer from it.
5. **Tags / listing** — `text_tag {"id": "...", "tags": ["invoice"], "append": false}`;
   `text_list {"tag": "", "kind": "", "limit": 20}`.

## Notes

- OCR quality depends on scan quality; the search is semantic, so minor recognition errors are
  tolerated. Empty OCR results are counted as `failed` in `text_index_status`.
- Scans of large PDFs are CPU-heavy: index a folder at a time or lower `max_pages`, and stop the
  job with `text_index_stop` if the phone gets warm.
- If `text_index` / `text_search` fails with "EmbeddingGemma-2 model is not downloaded", tell the
  user to download the EmbeddingGemma-2 model in the Models screen.
- Shared `Documents` / `Download` are indexed only when all-files access is granted
  (`request_all_files_access`); the sandbox and notes always work.
- Photos that look like text (screenshots, scans, notes) are detected by comparing media image
  embeddings with text prompts. The Smart file search screen offers OCR for them; AI Gallery can
  send selected photos the other way. Recognized photos are stored as `scan` documents with
  `source=media` and tag `ocr`.
