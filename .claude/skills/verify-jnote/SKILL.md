---
name: verify-jnote
description: Refactoring safety net for the JNote IntelliJ plugin (Kotlin, SQLite). Runs layered gates (lightweight-principle guards, full IntelliJ platform test suite in a real headless IDE, 5,000-line performance runs, plugin packaging) and compares the result with a saved baseline so a refactor can prove it kept behavior. Use before and after any refactor, and whenever you must show that a change did not break behavior or the "never slow the IDE" rules.
---

# verify-jnote

JNote is an IDE plugin, so "the real app" is an IntelliJ instance. An agent cannot click through a GUI IDE reliably, so the primary harness is the project's **platform test suite** (`BasePlatformTestCase`): it boots a real headless IDE with the real plugin, real actions, editors, and a real SQLite file in a temp dir. Gates around it protect intent.md's top principle (lightweight). A human-assisted `runIde` pass is the last, optional layer.

All commands run from the repo root. Helper: `.claude/skills/verify-jnote/scripts/verify.sh <step>`.

## Launch
There is no server. "Launch" is a Gradle build: the first run downloads IntelliJ 2024.2 (`platformVersion`), later runs are fast (full test run about 70 s). Gradle uses the JDK 21 toolchain even when `java -version` shows 17. Teardown: none needed; stop leftovers with `./gradlew --stop` only if you started the daemon.

## Doctor (read-only)
```
.claude/skills/verify-jnote/scripts/verify.sh doctor
```
Prints branch, head, dirty file count, versions, running Gradle daemons, and the SHA of the real `~/.jnote/jnote.db`. Run it first when anything looks off.

## Drive: the refactor loop
1. **Before touching code** on a clean, green `main` (or the branch's starting point):
   `verify.sh baseline` writes `.claude/verify-evidence/baseline/` (guards, `tests.tsv` with every test and its status, git head). Baseline reflects 1093 tests, 5 skipped (the `JNOTE_PERF`-only ones), 0 failed, on head 40fc585f.
2. **Refactor.** Keep each step small and rerun `verify.sh guards` (seconds) between steps.
3. **After:** `verify.sh compare` runs guards, a forced `test --rerun`, then diffs against the baseline. It FAILS on: any failing test, a baseline test that disappeared or was renamed, a pass that became skip/fail, more skips than before, a changed real-DB signature, or a failed guard. A renamed test is a legitimate reason to re-baseline, but say so explicitly.
4. If the refactor can affect speed (relocation, gutter, cache, DB access, list/search): run perf before and after: `VERIFY_EV=.claude/verify-evidence/baseline .claude/skills/verify-jnote/scripts/verify.sh perf` saves the baseline numbers (in `baseline/perf.txt`), then `verify.sh perf` after the refactor. It sets `JNOTE_PERF=1` and prints `JNOTE-PERF` lines into `perf.txt` (about 1 min). The tests only print timings, so you compare the numbers by hand against the baseline run's `perf.txt`; a regression beyond noise means reduce or make manual (intent.md section 6). Quote both numbers in the PR.
5. Before release-like changes: `verify.sh package` (buildPlugin + verifyPluginProjectConfiguration, zip contents listed). `./gradlew verifyPlugin` (Plugin Verifier on 2024.2/2025.2/2026.1, about 800 MB first download) is a separate manual step from docs/release.md.

Steps: `doctor | guards | test | perf | package | baseline | compare | all`.

### Guards (static, seconds)
Encodes intent.md section 2 and CLAUDE.md: no `postStartupActivity`/listeners/`ProjectActivity` in `src/main`, `implementation` dependencies are only `sqlite-jdbc`, no network APIs, English and Korean `JNoteBundle` keys are identical. They are greps, so a new startup mechanism with a different name would slip through; extend `guards` when you add one.

### Run one feature
`./gradlew test --rerun --tests '*<Pattern>*'`. Patterns per feature are in [features/README.md](features/README.md). Always pass `--rerun`: the project enables the Gradle build cache, so otherwise Gradle reports UP-TO-DATE or FROM-CACHE and no test runs (`cleanTest` alone does not help, it still restores from cache).

### Optional: human-assisted runIde
`./gradlew runIde` opens a sandbox IDE (needs a display). First thing in it: Settings | Tools | JNote, set the DB path to a temp file, so `~/.jnote` stays untouched. The inbox directory is still `~/.jnote/inbox` (it follows `user.home`, not the setting), so do not drop test JSON there unless you mean to. Only one sandbox IDE should run at a time (shared `build/idea-sandbox`); if one is running, do not start another. This layer is not scripted and was not run when this skill was generated.

## Evidence
Every step writes to `.claude/verify-evidence/<timestamp>/` (baseline in `.../baseline/`); the folder has its own `.gitignore` of `*`, so nothing is committed. Files: `summary.txt`, `gradle-test.log`, `tests.tsv`, `tests.summary`, `compare.txt`, `perf.txt`, `zip-contents.txt` and the built zip. Proof standards:
- The proof is the test inventory and exit codes, not "it compiled". Report counts (`tests=1093 failed=0 skipped=5`) from `tests.summary`.
- A passing suite proves only what the tests assert. When a refactor touches code no test names, say so, and add the test first (CLAUDE.md requires tests with every feature).
- Verify side effects in the test assertions (DB rows, backup files), and treat the real-DB SHA check as the isolation proof.
- Label claims: measured (you ran it), or reported (someone else's output).

## Cleanup
`verify.sh` creates no processes beyond Gradle. Never kill by name (`pkill java` would hit the user's IDE). If you started a Gradle daemon and want it gone, `./gradlew --stop`. Do not delete `.claude/verify-evidence/`; old timestamped folders can be removed by hand when large, but keep `baseline/` until the refactor is merged.

## Features
See [features/README.md](features/README.md) for six mapped features and their tests. Keep it current with `/pstack:maintain-verification-skill`.
