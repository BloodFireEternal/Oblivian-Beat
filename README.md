# Oblivian Beat

An Android rhythm game that builds its own notes from songs on your phone. Pick a file, choose what the
notes should follow, and tap the falling tiles in time.

## Modes

| Mode | What the notes follow |
|---|---|
| Rhythm | Beat and onsets of the whole song, snapped to the detected tempo |
| Drum | Kick (lane 1), snare/toms (lanes 2-3), hats and cymbals (lane 4) |
| Singing | Sung syllables, lanes by pitch (best effort) |
| Guitar | Guitar notes, lanes by pitch (best effort) |

Difficulty (Easy / Normal / Hard / Expert) keeps the strongest notes in every 2 second window.

### How honest the modes are

Everything is signal processing, with no machine-learning model, so it runs fully offline on the phone.
Rhythm and Drum are reliable. Singing and Guitar try to isolate their instrument using where it sits in the
stereo image (vocals are usually centered, guitars often panned) and how long its notes sustain. That works
well when the instrument is mixed that way and degrades when it is not. For clean results, pick a separated
stem (vocals-only or guitar-only file) under "Optional" on the home screen: notes are read from the stem while
the full song plays.

## Timing

Songs are decoded and played through `AudioTrack`, and note positions are measured against the audio clock.
Run **Calibrate timing** once per headphones or speaker to remove the remaining device delay.

## Build

Push to `main` and the **Build APK** workflow produces `oblivian-beat-debug-apk` (Actions tab, Artifacts).
Locally: `gradle assembleDebug` with the Android SDK installed.

## Layout

- `app/src/main/kotlin/com/oblivian/beat/analysis/` – pure Kotlin analyzer (no Android imports)
- `app/src/main/kotlin/com/oblivian/beat/` – decoder, player, game rules, Compose screens
- `tools/AnalyzerCheck.kt` – desktop test that builds a synthetic band (drums, voice, panned guitar) and
  scores each mode against the known note times
- `tools/GameCheck.kt` – tests the judging rules

Run the desktop checks with any Kotlin compiler, for example:
`kotlinc app/src/main/kotlin/com/oblivian/beat/analysis/*.kt tools/AnalyzerCheck.kt -include-runtime -d check.jar && java -jar check.jar`

## Not included

No Spotify or streaming support: Spotify does not give apps raw audio or beat data. Local files only.

## v0.2

- **Held notes**: sustained sung/guitar notes become long notes; hold the lane until the bar ends.
- **Spacing**: no two notes closer than 100 ms, 170 ms in the same lane, at most 2 at once.
- **Look**: gradient or solid notes, five palettes, five dark backgrounds (Home → Look).
- **Melody tracking**: Singing and Guitar follow one continuous pitch line through the song and cut it into notes, instead of reacting to loudness spikes. No AI, no downloads.
- **Filter cascade**: a vocal/guitar stereo filter, then a rhythm filter (harmonic/percussive split) so drums are removed before the melody is tracked. No AI.
- Mix-only analysis (no model) is still approximate, especially Singing and Guitar.

## Checking the note detection

`tools/bench/` mixes free solo-voice and guitar clips into a music track at several loudness levels and scores
how many of the clean-clip notes survive (`make_mixes.py`, then `score.sh`). `tools/RealCheck.kt` runs all four
modes on any raw 44.1 kHz stereo file. Difficulty is relative: Easy keeps ~40% of the song's own notes, Expert all.
