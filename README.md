# CodePad

Local-first code/text editor for Android. No account, no server, no internet permission.

Features: tabs, open/save (SAF, multi-file), crash-proof session + draft recovery, syntax highlighting
(27 languages), line numbers, find/replace (regex), go to line, undo/redo with merging, auto-indent,
symbol bar, line ops (duplicate/delete/move/comment/indent), 6 themes, pinch-zoom, encoding + CRLF/LF
handling, hardware-keyboard shortcuts, open-with / share-to support.

Build: push to GitHub -> Actions -> "Build APK" -> Run workflow -> download app-debug.apk from Releases.

Run files: the toolbar Run button (or F5) runs the open file through a plugin runner. Runners, snippets,
commands and scripts all come from plugins - see docs/PLUGINS.md.

Explorer: tap the ‹ handle on the right edge (or Ctrl+B) to open a folder, create / rename / delete files and folders.
Closing the last tab shows the welcome screen instead of creating an Untitled file.
Binary and very large files are detected before opening (hex view / partial copy instead of freezing the editor).

Large-file viewer: binary files and text files over 1 MB open in a read-only viewer that streams from disk
(text with symbols for control bytes, or hex), so the file size can never exhaust memory. Find, Go to offset
and "Edit" (opens up to the first 1 MB, or the whole file when it is under 4 MB) are in the viewer bar.

UI: one shared look (Ui.kt) for every screen - Settings and Plugins follow the editor theme with card sections and a back bar.
Start screen and Open sheet: New / Open file / Open folder, recent folders and files with their locations.
Explorer: file-type icons, current-file highlight, filter box, workspace switcher, Go to file (Ctrl+P).

Performance (v11): highlight spans are tracked and only rebuilt after scrolling about a screen, tokenizing reuses everything
before the edited line and stops early when a newer edit arrives, and the editor uses simple line breaking without hyphenation.

Big documents (v12): highlight spans are diffed instead of rebuilt, the highlighted window shrinks above 150 KB,
re-tokenizing waits longer the bigger the file is, and tab / status / undo refreshes are batched above 100 KB.

Opening big files (v13): Edit on a large file shows a progress panel with percent (reading, decoding, building the editor),
the editor is filled in slices so the UI never freezes, and Cancel works while the file is being read.

Crash fix (v14): the editor no longer puts its text into Android's saved state (it crashed with TransactionTooLargeException
on big documents when the app was stopped). Cancel and the Back key also work while the editor is being built.

Zoom (v21): per-file zoom (remembered), zoom bar before TAB (zoom in, value, zoom out; tap the value for a custom 10-500% dialog with Reset), live percentage badge, Settings: Starting zoom and Zoom step.

Zoom (v20): shows the zoom as a percentage (14sp = 100%), range 10% to 500%.

Fix (v19): three-dot menu hides the keyboard.

Word wrap (v18): the fast editor wraps long lines (cuts at the view width), pinch zoom + Font size +/- work in the read-only viewer and hex view, and Settings has a search box.

Fix (v17): build error in FastEditor (nullable Editable).

Zoom (v16): pinch or Font size +/- keeps the text position in the fast editor, Ctrl +/- works too; draft autosave now writes in the background.

Fast editor (v15): documents of 300 KB or more open in FastEditor, a custom view with its own text engine (gap buffer + line index,
only visible lines are drawn, no word wrap, no syntax colours yet). Typing and scrolling cost the same at any file size.
Smaller documents keep the classic editor. Turn it off with the "fast_editor" boolean preference (default true).

Backup, navigation, toast, scroller (v4 of the new numbering, version 2.4):
- Settings > Backup & restore: export a backup (.json, optional password) or a readable .zip, restore with a preview
  (Merge or Replace, safety copy and Undo), and automatic backups into a folder you pick (runs when the app is opened).
  Old "Export settings" files still import. A backup holds settings, plugins and unsaved files.
- One animation set (Motion), pages rise and sink, double taps on page buttons are ignored (NavGuard).
- One message bar (UndoToast) with Undo and swipe to dismiss; the Android Toast is only a fallback.
- A thin fast scroller (ThumbFrame) on Settings pages, the Explorer list and the Output panel.
- No background service is needed (the app has no long-running work of its own).

