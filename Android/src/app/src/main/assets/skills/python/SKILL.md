---
name: python
description: Run self-contained Python (CPython via Pyodide/WebAssembly, built into the app) with packages installed from PyPI (numpy, pandas, scikit-learn, ...). Use for data analysis, math, ML, RAG vector stores, or anything needing libraries beyond the JS sandbox. No external app required.
---

# Built-in Python (self-contained, Pyodide)

The app embeds CPython as WebAssembly (Pyodide) and runs it headlessly in an isolated WebView.
No Termux or preinstalled Python is needed. Packages are installed at runtime with `micropip`
from PyPI (internet required for the first load and for new packages).

All calls work through `run_intent` and return captured stdout/stderr (capped at 8000 chars).

## Intents

### `python_info {}`
Prints the Python version and the installed package list. Use it to check what is available.

### `python_pip {"packages": "numpy faiss-cpu"}`
Installs one or more packages into the in-app Python environment using micropip
(space-separated requirement specifiers, e.g. `"numpy==2.1 pandas"`; only package-name
characters/versions/extras are allowed).

### `python_run {"code": "<python code>"}`
Executes `code` in CPython and returns everything written to stdout/stderr (`print(...)`,
tracebacks). `succeeded` on exit 0, `failed: <error>` on an exception. First call loads
Pyodide from CDN (10-30 s); subsequent calls are fast.

## Notes
- The filesystem is Pyodide's virtual FS: files saved in one `python_run` (e.g.
  `import numpy as np; np.save('/home/pyodide/vec.npy', a)`) are visible to later `python_run`
  calls in the same app session. Data does not survive an app restart.
- No Android bridge or device files: pass data inline or print results to stdout.
- Long downloads (large packages) may take a while; keep code focused.

## Example: RAG vector store with numpy

```
python_pip {"packages": "numpy"}
python_run {"code": "import numpy as np\nchunks=['кот пришёл','пёс лает','кот ловит мышь']\n# toy embeddings: hashed bag-of-words into 64 dims\ndef emb(t):\n    v=np.zeros(64)\n    for w in t.lower().split():\n        v[hash(w)%64]+=1\n    return v/(np.linalg.norm(v)+1e-9)\nM=np.stack([emb(c) for c in chunks]); np.save('/home/pyodide/vec.npy', M)\nprint(M.shape)"}
```

Later turns: load `np.load('/home/pyodide/vec.npy')` and rank chunks by cosine similarity.
