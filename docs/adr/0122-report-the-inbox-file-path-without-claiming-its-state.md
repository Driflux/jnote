# 0122. Report the inbox file path without claiming its state

- Status: Accepted
- Date: 2026-11-29
- Issue: #122
- PR: #148

## Context
The `jnote` Claude Code skill (ADR 0021, intent.md section 10.5) writes JSON documents into `~/.jnote/inbox/`. Capture step 5 told the user only the file name and said JNote shows the file for review when its Tool Window gains focus.

The first version of this change assumed the plugin built from `main` never read the inbox, and gated the skill's wording on a build with the inbox import. The inbox check (#18) and the preview-and-archive flow (#99, #103) have since merged into `main`, so the skill no longer needs to distinguish builds. The plugin has no release (`0.1.0-SNAPSHOT`), and no version number could name the build anyway.

Two problems remain in the original step 5. First, it gives no full path, so a user who does not see the notification cannot find the file. Second, a missing notification does not prove anything about the file. With the inbox contract in `docs/ai-format.md`, a file under review sits in `inbox/processing/`, which can happen in another JNote window, and an applied file moves to `inbox/done/`. So the file may no longer be at its published path.

## Decision
Capture step 5 tells the user the full path of the file and describes the flow of intent.md section 10.3: opening or re-activating the Tool Window checks the inbox and shows a notification about waiting inbox files, the user opens the preview from it, and nothing is saved until they click Apply. It tells the agent not to say where the file is now, or whether it was saved, from the absence of a notification, because the path is only where the file was published. The organize flow (#104) publishes into the inbox as well, so its last step tells the user the full path and what happens next exactly as Capture step 5 does.

The introduction of the skill and `claude-plugin/README.md` stay as they are on `main`. The rule that the skill never writes the database does not change.

## Alternatives considered
- **Gate the wording on a build with the inbox import.** This was the first version of this ADR. Once #18, #99, and #103 merged, every build from `main` supports the inbox and the gate only adds a case the user must decide between. Rejected and removed.
- **Tell the user the file is still waiting when no notification appears.** This is wrong when another window claimed the file or it was already applied. Rejected.
- **Point the user to the file import (#17).** The import reads the chosen file and leaves it in the inbox, so a later inbox review imports the same document again, and because capture leaves `uid` out, every note is created a second time. Rejected.

## Consequences
- Pros
  - The user always gets a path to look at, and the agent never states a file status it has not checked.
  - Capture and organize use one wording.
- Cons and what we accept
  - The agent does not tell the user what to do when no notification appears. The user can look at the path and the `processing/` and `done/` folders next to it.
- Follow-up work
  - None.
