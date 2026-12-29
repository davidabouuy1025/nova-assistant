# Nova

An Android voice assistant. Say "Hey Claude", then what you want. It listens in the background, so the app never has to
be open. Phone commands work offline. Questions it can't answer itself go to Claude when the phone is online.

Say it all in one go ("Hey Claude, what time is it?"), or say just "Hey Claude", wait for "Yes?", and then speak.
You can pick a different wake phrase in **Options**.

## What leaves the phone

Speech recognition runs inside the app (about 55 MB of models, bundled), so sound never leaves the phone. The model that
writes down what you say was trained on Malaysian speech.

Nova uses the internet for one thing: when it doesn't understand a sentence and you've added a Claude key, it sends Claude
the words of that sentence, the date and time, your time zone, and the last few questions and answers. It never sends your
contacts, notifications, notes or screen, unless you say those words yourself. **Options > Ask Claude** turns this off.

## Set up

1. Install the APK (see Build below) and open Nova.
2. Go to **Access** and turn on the first four items: Microphone, Show notifications, Default assistant, Unrestricted battery.
3. Turn on the rest if you want what they unlock.
4. Go to **Talk**, switch listening on, and close the app.

To get answers from Claude, open **Options**, tap **Get a key**, make a key in the Claude Console, and paste it in. Nova
checks the key without spending anything, and keeps it encrypted on the phone. You pay Anthropic for each answer, and the
Console account needs credit.

If Screen control or Read notifications is greyed out: phone Settings > Apps > Nova > three dots > Allow restricted settings.

## What you can say

| | Examples |
|---|---|
| Calls | "Call Mom", "Call Sam on speaker", "Answer the phone", "What's Sam's number" |
| Messages | "Text Sam I'm on my way", "Send a WhatsApp to Sam saying I'm late", "Email Sam saying the report is ready" (you press send) |
| Apps | "Open YouTube", "Uninstall Facebook", "Open Wi-Fi settings", "Take a photo", "Record a video" |
| Search | "Search YouTube for guitar lessons", "Search Amazon for headphones", "Search the web for pasta recipes", "Go to wikipedia dot org" |
| Music | "Play Adele on Spotify", "Pause the music", "Next song" |
| Time | "Set an alarm for 7 AM every weekday", "Set a timer for ten minutes", "Remind me at six to buy milk" |
| Calendar | "What's on my calendar tomorrow", "Add dentist to my calendar on Friday at 3 PM" (you press save) |
| Notes | "Take a note", "Read my notes" |
| Phone | "Turn on the flashlight", "Volume to fifty percent", "Dim the screen", "Put my phone on silent" |
| Switches | "Turn off Wi-Fi", "Turn on airplane mode", "Turn on dark mode" (opens the panel and taps the switch) |
| Screen | "Go back", "Scroll down", "Tap Send", "Type hello", "Read the screen", "Take a screenshot", "Lock my phone" |
| Notifications | "Read my notifications", "Clear my notifications" |
| Permissions | "Which apps can use my microphone?", "What permissions does Chrome have?", "Stop Chrome from using my location" |
| Quick answers | "What time is it?", "What is twelve times seven?", "How much storage is left?", "Am I online?", "Flip a coin" |
| Claude | "How tall is Mount Everest?", "What's the weather in London?", "Write a birthday poem for Sam", "It's too dark in here" |

## Which apps it works with

- **Any installed app:** open it, uninstall it, check its permissions, and tap, scroll, type or read the screen inside it.
- **Search by name:** YouTube, Spotify, Play Store, Google Maps, Amazon, eBay, Netflix, TikTok, Instagram, Facebook, X, Reddit,
  Pinterest and Wikipedia. They open in the app if it's installed, otherwise in the browser.
- **Built in:** phone, text messages, contacts, clock, calendar, camera, maps, browser, email and WhatsApp.
- **Music:** pause, play and skip work with any player. Choosing a song needs an app that accepts requests, such as Spotify.

To add a searchable app, add a line to `SearchPlace` in `nlu/Command.kt`.

Join commands with "and": "Turn on the flashlight and open the camera".

## Limits set by Android

- After a restart, Nova starts once you unlock the phone for the first time.
- Nova can't hear you during a phone call.
- Only the phone app may call emergency numbers. Nova puts the number in the dialler for you to press call.
- Opening apps needs the phone unlocked. Private commands on the lock screen are off until you allow them in Options.
- Recent Android versions hide app permission pages from apps like Nova. There, "Stop Chrome from using my location" opens
  the right page and tells you what to tap. It can't tap it for you.
- Nova recognises words, not voices. Anyone nearby can use it.

## Claude

`net/Claude.kt` uses Anthropic's Java SDK. It asks Claude Opus 5.5 at low effort, or Claude Haiku 5.5 if you pick it in Options.
It can search the web. If a safety check wrongly stops an Opus question, Anthropic's `fallbacks` option passes it to another model.

Claude can also reword what you said into one of Nova's own commands ("It's too dark in here" becomes "Turn on the
flashlight"). Nova reads the plan out and waits for a yes before doing any of it, and the usual switches and lock screen
rules still apply. Web pages could hide text meant to steer Claude, so once a conversation includes a web search, Claude
can only talk until that conversation is forgotten, after five quiet minutes.

## Build

Open this folder in Android Studio and press Run, or:

```powershell
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
.\gradlew.bat assembleRelease
```

The APK is `app/build/outputs/apk/release/app-release.apk`, signed with the key in the `nova-signing` folder next to this project. `Nova-2.3.apk` is a ready-built copy.

Tests: `.\gradlew.bat testDebugUnitTest` for understanding and conversation, `.\gradlew.bat connectedDebugAndroidTest`
for speech recognition on a connected phone or emulator.

## Where things are

| Folder | What it does |
|---|---|
| `nlu` | Turns sentences into commands. Add new phrases in `CommandParser.kt` |
| `core` | The conversation: follow-up questions, confirmations, saved data |
| `voice` | Microphone, wake phrase, speech recognition, speaking, the background service |
| `phone` | Carries out commands |
| `net` | Claude, and the encrypted key |
| `ui` | The three app screens |

## Credits

Speech recognition: [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) 2.0.4, with
[Tiny-Malaysian-STT-Transducer](https://huggingface.co/Scicom-intl/Tiny-Malaysian-STT-Transducer) for words, the
sherpa-onnx GigaSpeech keyword model for the wake phrase, and Silero VAD for telling speech from silence.
Answers: the Claude API.
This app is not made by Anthropic.
