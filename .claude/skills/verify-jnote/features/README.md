# JNote feature map

Seeded from intent.md sections 4-10, plugin.xml actions, and the test layout. The harness is the IntelliJ platform test suite (a real headless IDE with the real plugin and a real SQLite file), plus guards and perf runs. See ../SKILL.md. Run one feature: `./gradlew test --rerun --tests '<pattern>'`.

| Feature | File | Main test patterns |
|---|---|---|
| Add a note (editor action, gutter "+", free note) | [add-note.md](add-note.md) | AddNoteActionTest, AddNoteDialogTest, NoteSaverTest, NewFreeNoteActionTest |
| Tool window: list, search, tags, delete + undo | [tool-window.md](tool-window.md) | JNoteToolWindowTest, SearchRepositoryTest, TagRepositoryTest, NoteDeletionTest |
| Relocation (exact, similarity, ORPHAN) | [relocation.md](relocation.md) | RelocatorTest, OpenValidationServiceTest, RelocateNotesActionTest, RelocationBenchmarkTest |
| Gutter icons, range bars, hover preview | [gutter.md](gutter.md) | NoteLineMarkerProviderTest, GutterPreviewControllerTest, GutterDragTest, GutterHoverCostTest |
| AI import / export / inbox | [ai-import-export.md](ai-import-export.md) | NoteImporterTest, ImportFlowTest, InboxTest, NoteExporterTest, ExportViewContractTest |
| Database path, migrations, backup | [database.md](database.md) | MigrationsTest, DbPathSwitcherTest, DatabaseServiceTest, WalCheckpointTest |

Not mapped yet: Claude Code skill content (`claude-plugin/`, covered by ClaudePluginTest and AiFormatDocTest), marketplace metadata (MarketplaceMetadataTest), keyboard control details of the tool window (ToolWindowKeyboardTest).
