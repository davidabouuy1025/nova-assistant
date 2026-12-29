# Nova: quick notes

Nova 2.3, 25 December 2026. Setup and the full feature list are in [README.md](../README.md). The guided code tour is
[how-nova-works.html](how-nova-works.html).

## Who does the thinking

1. **A Malaysian speech model** (run by sherpa-onnx) turns speech into words, on the phone. It replaced Vosk on 23 December 2026.
2. **Nova's own rules** (`CommandParser.kt`) turn the words into a command. No AI, works offline.
3. **Claude** gets anything the rules don't understand. Needs internet and your key. Opus 5.5 by default, Haiku 5.5 is cheaper.
4. **The phone's own voice** reads the reply aloud.

Only words go to Claude, never sound.

## Code folders

| Folder | Job |
|---|---|
| `voice` | Hears "hey Claude", turns speech into words, speaks |
| `nlu` | Turns words into commands |
| `core` | The brain: follow-up questions, confirmations, settings |
| `phone` | Does things using Android |
| `net` | Talks to Claude |
| `ui` | The app's screens |

## Long commands

- About **0.9 seconds of silence ends a command**. The longest is about 20 seconds.
- When Nova asks you something, you get 1.5 seconds of silence and about 28 seconds.
- Join commands with **"and"** or **"then"**. There is no set limit on how many.
- Put texts, notes and reminders **last**. Everything after them becomes part of the message.
- Skip explanations ("because I can't see"), and ask Claude questions separately.
- If one step is blocked, or you say no, the steps after it are dropped.

## Hearing "Hey Claude"

- Tuned on 23 December 2026 to a recording of your voice, where "Claude" often comes out like "clot", "got" or "caught".
- Your recording has 30 "Hey Claude"s. Played from eight slightly different moments each, they woke Nova 227 times out of 240 (95%). Most of the misses are one said from across the room, which comes out as "Oh my god".
- "He got" and "he caught" are also everyday words, so those only count with a command straight after, or with nothing after.
- If it misses you: say "Hey Claude" a little slower, with a clear "l".

## Whose voice

- Nova answers **anyone** who says the wake phrase. There is no setting for this yet.
- Phone locked: calls, texts and other private commands are refused, unless you allow them in Options. The flashlight and other harmless commands still work.
- Nova asks before calls and texts, but accepts a yes from any voice.
- You can switch off whole groups, such as Calls, in the Access tab, and change the wake phrase in Options.

## Safety with Claude

- Nova asks for a yes before doing anything Claude suggests.
- After a web search, Claude can't work the phone until five quiet minutes have passed. Nova's own commands still work.
- Paste your Claude key only into Options. It is stored encrypted.

## Not done yet

- **Voice matching**, so Nova mostly answers only you. Needs an extra model of about 28 MB. A convenience, not a lock: a recording could fool it.
- **A longer pause** before a command ends, about 1.2 seconds. Every reply would start about half a second later.
- **Testing** on a real phone and with a real Claude key. So far: automatic tests, the emulator and a pretend Claude.

## Updates

- New versions go on a public page, https://github.com/davidabouuy1025/nova-releases, and the **Obtainium** app on the phone installs them. 2.3 went up on 25 December 2026.
- From 2.3, Nova is signed with its own key, in the `nova-signing` folder next to this project. **Back that folder up and never share it.** Without it, updates stop working.
- 2.2 and older used a test key, so they must be uninstalled once before installing 2.3.
- To publish: raise `versionCode` and `versionName` in `app/build.gradle.kts`, then run `.\publish.ps1 -Notes "What changed" -Upload`. Without `-Upload` it only tests and builds.
- Tested on the emulator with the screen off: an update keeps the settings and permissions, and Nova listens again by itself in under half a minute.

## Files and commands

- Install this on the phone: `Nova-2.3.apk`
- Run the tests from the `nova-assistant` folder: `.\gradlew.bat testDebugUnitTest`
- The latest code is on the git branch `nova-2.0`.
