# Nova

An Android voice assistant in Kotlin and Compose. "Hey Claude" wakes it, even with the app closed. Phone commands work
offline through hand-written rules. Anything the rules don't understand goes to the Claude API, if the phone is online and
the owner has added a key.

Features and setup: `README.md`. Decisions, limits and what isn't done yet: `docs/notes.md`.

## Build and test

Run from this folder, in PowerShell:

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
.\gradlew.bat testDebugUnitTest           # understanding, conversation, wake phrase. Run after every change
.\gradlew.bat connectedDebugAndroidTest   # speech recognition. Needs an emulator, and runs for minutes
.\gradlew.bat assembleRelease             # app/build/outputs/apk/release/app-release.apk
```

- Changes in `voice` or `assets/speech` need the speech tests too. The unit tests don't cover sound.
- `ownVoice` and `ownWakeRate` use private recordings that aren't in the project. Without them they check nothing.

## Code

`app/src/main/java/com/personal/nova/`

| Folder | Job |
|---|---|
| `voice` | Microphone, wake phrase, speech to text, speaking, the background service |
| `nlu` | Words to commands. `Command.kt` lists every action, `CommandParser.kt` holds the rules |
| `core` | `Brain.kt` runs the conversation: follow-up questions and confirmations |
| `phone` | Carries out commands |
| `net` | Claude, and the encrypted key |
| `ui` | The screens |

A new action needs a `Command`, a parser rule, code in `phone` to do it, and a test in `CommandParserTest.kt`.

## Rules

- Keep the confirmations before calls, texts, deleting, and anything Claude suggests.
- Sound never leaves the phone. Only words go to Claude.
- Never print, copy, commit or upload the `nova-signing` folder next to this project, voice recordings, or any key.
- Ask before publishing, every time. `.\publish.ps1 -Notes "..."` only tests and builds. Adding `-Upload` puts the app online.
- Ask before spending Claude API credit, and before downloading large models.
- Wake phrase changes trade missed calls against false wake-ups. Measure both before and after.
- Commit and push only when asked.
- Start every commit message with its type: `(feat)` something new, `(fix)` a bug, `(refactor)` tidier code that behaves the
  same, `(update)` anything else, such as docs, versions or models. Example: `(fix) Hear "buy milk" correctly` or `(fix) Hear "buy milk" correctly; (refactor) Remove unused imports` .
- The owner is new to Kotlin. Explain in plain language, and say what was tested and what wasn't.
