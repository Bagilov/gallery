---
name: self-improve
description: Recursively improve a sandbox JavaScript or Python artifact through an isolated virtual copy, using a test suite as the fitness function and promoting only versions that pass all tests.
---

# Self-improvement

Improve a JavaScript or Python artifact (a module of functions) by iterating on a
**virtual copy** and keeping only versions that pass more tests. The live file is
never changed while you experiment; a tested, improved version is adopted explicitly.

JavaScript runs in the on-device WebView sandbox. Python runs in a selectable
runtime — built-in Skulpt (default), external Termux, or embedded native Chaquopy
(see below). Pick the language at `clone` time with `language`, and the Python
runtime with `runtime`.

Everything lives in the agent file sandbox. The artifact and the tests are
sandbox-relative paths (forward slashes). Use the `self_improve` tool with a JSON
`action` argument.

## The fitness function (tests)

Write a test spec with `set_tests`. Inside it you can use:
- `test(name, fn)` — register a named case; it passes if `fn` throws nothing.
- `assert(cond, msg)` — throw if `cond` is falsy.
- `eq(actual, expected, msg)` — deep-equal check via JSON.

The artifact module is loaded before the tests, so its functions are in scope.
Example module `math.js`:

```js
function add(a, b) { return a + b; }
```

Example tests:

```js
test('add positives', () => eq(add(2, 3), 5));
test('add negatives', () => eq(add(-2, -3), -5));
test('add zero', () => eq(add(0, 7), 7));
```

Fitness = passed / total. A version is promotable only when **all** tests pass.

## Recursive workflow

1. **Clone** the artifact into a virtual workspace:
   `{"action":"clone","id":"math","target":"math.js","language":"javascript"}`
   This snapshots `math.js` into `self_improve/math/` (candidate, best, original).
   For Python use `"language":"python"` and a `.py` target.
2. **Set the tests** (the fitness function):
   `{"action":"set_tests","id":"math","code":"<test spec>"}`
3. **Measure the baseline**:
   `{"action":"evaluate","id":"math"}` → `{total, passed, score, allPass, errors}`.
4. **Improve recursively.** Either drive it yourself:
   - read the failing `errors`,
   - write a better candidate: `{"action":"propose","id":"math","code":"<new module>"}`,
   - `{"action":"evaluate","id":"math"}` again,
   - repeat until `allPass` is true or you stop improving;

   or run a batch loop in one call:
   `{"action":"improve","id":"math","candidates":["<v1>","<v2>","<v3>"],"maxIterations":5}`
   The engine tries each candidate, keeps only strictly better versions, and stops
   early once every test passes.
5. **Promote** the best passing version into the live file:
   `{"action":"promote","id":"math"}`
   Promotion is refused unless the best version passes all tests and beats the baseline.
6. **Verify / undo.** Read the live file to confirm; if a promotion was wrong,
   `{"action":"rollback","id":"math"}` restores the original snapshot.

Use `{"action":"status","id":"math"}` at any time to see iteration count, baseline
score, best score, and whether the workspace was promoted.

## Python runtimes (choose per task)

Python artifacts are improved exactly like JavaScript ones, but you can pick where
Python runs. List what is ready with `{"action":"runtimes"}` →
`{runtimes:[{name,available,description}], default}`. Set the choice at clone time
with the `runtime` field. An explicitly chosen runtime that is unavailable returns
an error; only `auto` falls back to the first available one.

| runtime | what it is | when to use |
| --- | --- | --- |
| `webview` (default) | Built-in Skulpt: Python 3 inside a WebView. No setup, always bundled. | Algorithmic/function modules and tests. Pure Python only — limited stdlib, **no C extensions, no pip**. |
| `termux` | The user's external Termux CPython. Full stdlib + pip. | Needs third-party packages, C extensions, or heavy stdlib. Requires setup (below). |
| `chaquopy` | Embedded native CPython (in-process). Full stdlib. | Full Python without leaving the app, **only if the build enables the Chaquopy plugin**; otherwise unavailable. |

Rule of thumb: start with `webview` (zero friction). Switch to `termux` only when the
task genuinely needs packages/C extensions Skulpt lacks. Use `chaquopy` when it is
available and you want native full Python in-process.

**Security:** `termux` and `chaquopy` execute model-generated Python *outside* the app
sandbox with your full user privileges (files, network, subprocess). The tool asks for
your explicit confirmation before running them. Only select these runtimes when the
user explicitly asks for full CPython; never escalate from `webview` on your own.

### Python tests

The same helpers exist in every runtime:
- `test(name, fn)` — `fn` is a zero-argument callable (e.g. a `lambda`).
- `eq(actual, expected, msg)` — deep-equal check via JSON.
- `check(cond, msg)` — raise if `cond` is falsy (plain `assert` also works).

Example module `stats.py`:
```python
def mean(xs):
    return sum(xs) / len(xs)
```
Example tests:
```python
test('mean simple', lambda: eq(mean([2, 4, 6]), 4))
test('mean single', lambda: eq(mean([7]), 7))
```

Clone with language and runtime:
`{"action":"clone","id":"stats","target":"stats.py","language":"python","runtime":"webview"}`
Then `set_tests`, `evaluate`, `improve`, `promote`, `rollback`, `status` work
identically across runtimes.

### Termux setup (only for `runtime":"termux"`)

Check readiness with `{"action":"termux_status"}` → `{ready, hint}`. If not ready,
ask the user to: install Termux; grant this app the "Run commands in Termux
environment" permission (App Info → Additional permissions); set
`allow-external-apps=true` in `~/.termux/termux.properties`; and `pkg install python`.
The harness is sent to `python3` over stdin; no shared-storage files are needed.

## Rules

- Only sandbox JavaScript or Python files can be improved this way. Never target
  paths outside the sandbox.
- Always define tests **before** evaluating; a meaningful fitness function is what
  makes an improvement real. Do not weaken tests just to make a version pass.
- Never promote a version that fails any test. The tool enforces this, but treat it
  as a hard rule.
- Prefer small, focused candidates over large rewrites; recurse in small steps.
- After promoting, briefly confirm the new score and what changed.


## Improving your own skills (recursive self-improvement)

Besides improving sandbox code, you can improve your own instructions with the `run_intent`
actions below (they work in both local and API modes):

- `list_skills {}` — all skills with built-in/custom and selected/disabled state.
- `save_skill {"name":"my-skill","description":"...","instructions":"<Markdown>","overwrite":true}` —
  creates a new custom skill or updates an existing one. Built-in skills are read-only. When
  updating, the previous instructions are backed up first; the skill is selected immediately, so
  `load_skill {"skillName":"my-skill"}` returns its content in the same session.
- `rollback_skill {"name":"my-skill"}` — restores the newest backup of a custom skill.

Recommended loop after a failure or a better approach is discovered:

1. `load_skill` the skill you want to improve, read its instructions and the failing behaviour.
2. Write concise, testable instructions (what to do, inputs, constraints, failure handling).
3. `save_skill` with `overwrite: true`; then `load_skill` the updated skill and try the task.
4. If the task got worse, `rollback_skill` restores the previous version. Every save is recorded
   in the action journal (`recent_actions`) for audit.

Prefer updating an existing skill over creating a near-duplicate; never try to modify built-in
skills; keep instructions concrete and short.
