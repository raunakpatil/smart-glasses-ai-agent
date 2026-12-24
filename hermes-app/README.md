# Kish

An Android app that puts your own [Hermes Agent](https://github.com/NousResearch/hermes-agent) on Ray-Ban Meta glasses.
Say "Hey Kish", ask, and hear the answer. No server of ours in between: the phone talks straight to your Hermes.

- **Hands-free.** The wake phrase is heard on the phone itself and works with the screen off.
- **Live voice.** GPT-Live through Hermes, using the ChatGPT sign-in (or key) already set up there.
- **It sees what you see.** "What am I looking at?", "read this", "idu enu?" take a photo with the glasses and ask Hermes.
- **Modes.** Translator, game, cooking, interview practice, coding, workout, tour guide, focus.
- **Memory.** See, correct and delete what Hermes remembers about you.
- **On the phone.** Timers, music, directions, and an Android TV or Google TV remote.
- **Languages.** Bengaluru mix (Kannada + English), Kannada, English, Hindi + English, or whatever you speak.

## Install

1. Download `Kish.apk` from this repository's `builds` branch and open it on the phone (Android 14 or newer).
2. Enter your Hermes address and sign in. The password is only typed in your browser.
3. In **Devices**, connect the glasses and allow the camera (needs Developer Mode in the Meta AI app).
4. Turn on **Hands-free** in Devices.

Hermes needs v1.1.0 or newer with voice chat set to GPT-Live. After restarting the phone, open the app once: Android
doesn't let an app start the microphone by itself.

## What it can and can't do by voice

Voice questions get web search and Hermes's memory only. They can't run commands, open files or send messages, so a
misheard word can't do damage. The sign-in is encrypted on the phone; conversations aren't saved by the app.

## How it's tested

Every push runs `.github/workflows/hermes-app.yml`: the app's client against a real Hermes, then the whole app on an
Android emulator, which hears the wake phrase from a recording and holds a real WebRTC call with a scripted voice
(`tools/e2e`). Not covered: real glasses, Bluetooth sound, the glasses' camera, and a real TV.

The screens, glasses camera and TV remote come from Ronie in this repository (MIT). The voice messages follow Hermes Agent (MIT).
