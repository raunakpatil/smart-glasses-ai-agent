# Hermes Glasses

A hands-free voice app for Ray-Ban Meta glasses that talks only to your own [Hermes Agent](https://github.com/NousResearch/hermes-agent). Based on Ronie Go (`../android-app`), under the same MIT licence. Not affiliated with Nous Research, OpenAI or Meta.

**Now (0.1):** sign in to your Hermes, start a GPT-Live call by tapping, and get answers from Hermes with web search only.
**Next:** a wake phrase, then the glasses camera, then the extras.

## Before you start
- Hermes set to GPT-Live voice and signed in to ChatGPT (`hermes auth add openai-codex --type oauth`).
- An Android 14+ phone.

## Build
GitHub builds the app on every push: **Actions → Hermes Glasses app → the latest run → Artifacts → hermes-glasses-apk**.

## How it stays safe
- You sign in on your Hermes page in the browser. The app never sees your password.
- The sign-in is stored encrypted on the phone and left out of backups.
- The app always connects over https, and its Hermes chats get web search only: no files, commands or messages.
- What you say is shown on screen but not saved by the app.
