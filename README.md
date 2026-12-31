<img src="docs/icon.png" alt="" width="96" align="right">

# WikiNarrator

WikiNarrator is an Android app for reading Wikipedia articles, and for listening to them. It is built
on the open-source Wikipedia Android app, with two changes: it keeps no reading history, and it can
read any English article aloud in a natural voice that runs entirely on your phone.

## Features

- **Listen to any article.** Tap the play button on an English article and WikiNarrator reads it
  aloud, highlighting each word on the page and scrolling to keep it in view. Pause, skip between
  sections, change the speed, or stop from the player, the lock screen or your headphones. It keeps
  reading with the screen off and alongside other audio. In the car, it plays through Android Auto.
- **Read like a person would.** Citations, pronunciation keys, infoboxes, tables, captions and
  reference sections are skipped. Dates, numbers, units, abbreviations and Roman numerals are read
  the way people say them, and so are chemical formulas and the scientific names of species.
- **On-device voices.** Two neural voices are built in: Otis (the default) and Eleanor. Switch
  between them from the player. Narration needs no internet connection and no account, and the text
  being read never leaves your phone.
- **Listen offline.** Articles you save to a reading list are downloaded to your phone. Open
  **Downloads** from the menu to see what's saved, how much space it takes, and to remove articles.
  "Listen to all" reads every downloaded article one after another, with no connection needed.
- **No reading history.** The articles you read and the searches you make aren't recorded. The "For you" feed,
  the Activity tab, Year in Review and recommended reading lists are gone.
- **No usage reporting.** The Wikipedia app's usage statistics, error reports and install ID are turned
  off. The app still contacts Wikipedia to load articles and GitHub to check for updates; narration
  runs entirely on your phone.
- **No closed-source Google libraries.** Like the F-Droid edition of the Wikipedia app, WikiNarrator
  is built without Firebase, Google Play services or ML Kit.

Narration is available for English articles.

## Install

Download the latest `WikiNarrator-vX.Y.Z.apk` from
[Releases](https://github.com/Unpiloted0852/WikiNarrator/releases/latest) and open it on your phone.
WikiNarrator needs Android 7 or later on a 64-bit ARM phone. The voices ask a lot
of the processor, so narration works best on a recent phone.

WikiNarrator keeps itself up to date from this repository's releases. About twice a day, on Wi-Fi
and while nothing is playing, it downloads and installs a new version by itself. Android may ask you
to tap once to confirm an update, and it shows a notification when it does. You can turn automatic
updates off, or check right away, from **Settings → Updates**.

## Build from source

You need JDK 17 or later, the Android SDK and Python 3.

```sh
scripts/fetch_narration_model.sh      # the voices and their pronouncing dictionaries
./gradlew assembleNarratorRelease
```

Without a release key configured, the build is signed with the repository's debug key. For an
emulator on an x86 computer, add `-PnarratorAbi=x86_64`.

## Credits and licenses

WikiNarrator is based on the [Wikipedia Android app](https://github.com/wikimedia/apps-android-wikipedia)
by the Wikimedia Foundation and its contributors, and like it is released under the
[Apache License 2.0](COPYING). Article content comes from Wikipedia and is available under the
licenses shown on each article.

It also includes:

- **Kitten TTS 2 Mini** text-to-speech by [KittenML](https://huggingface.co/KittenML/kitten-tts-2-mini):
  [Apache License 2.0](licenses/Apache-2.0.txt).
- Pronouncing dictionaries and rules from [Misaki](https://github.com/hexgrad/misaki), and the
  [graphemes_to_phonemes_en_us](https://huggingface.co/PeterReid/graphemes_to_phonemes_en_us) model:
  [Apache License 2.0](licenses/Apache-2.0.txt).
- The [CMU Pronouncing Dictionary](https://github.com/cmusphinx/cmudict): [license](licenses/cmudict.txt).
- [ONNX Runtime](https://github.com/microsoft/onnxruntime) (MIT License).

## Trademarks

Wikipedia® is a registered trademark of the Wikimedia Foundation, Inc. WikiNarrator is an independent
app. It is not endorsed by or affiliated with the Wikimedia Foundation.
