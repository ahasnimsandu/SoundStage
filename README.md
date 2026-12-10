# SoundStage

A spatial audio player for Android, plus a plain screen that tells you what your
phone can actually do with spatial sound.

It is built to be honest about one hard limit: **Android does not let one app
process another app's audio.** Spotify and Apple Music play through their own
path. No app without root can put them through a renderer. SoundStage renders
the files you open in it, and the phone screen shows when the phone's own
spatializer is available, so you can tell the two apart.

## What it does

- **This phone** — reads the current audio output (speaker, wired, USB,
  Bluetooth), the mix sample rate and buffer, and — on Android 12L and newer —
  the system `Spatializer`: immersive level, availability on this output, whether
  it is on, and whether a head tracker exists. Read-only, and the screen says
  what each result means.
- **Player** — opens any audio file the system picker can hand over, decodes it
  with `MediaCodec` and plays it through the app's own renderer. Decoding runs
  off the main thread. Pause stops both the feed and the output track.
- **Renderer** — a structural binaural model, not a measured HRTF:
  - the two channels become virtual sources at ± *stage width* (0° to 90°);
  - equal-power level pan for each ear;
  - a delay of up to 0.65 ms for the far ear;
  - a one-pole head shadow on the far ear;
  - two early reflections (5.5 ms and 13.5 ms) into the opposite ear, scaled by
    the room control.
- **Head tracking** — the phone's rotation vector rotates the stage. Turn the
  phone and the stage stays where it was.
- **Bypass** — copies the decoder output to the output track untouched. That is
  the original samples, so the unprocessed sound is always one switch away.
- **Stage view** — a live drawing of what the renderer is doing: the head, the
  two sources on their arc, and the stage rotation. Bypass pulls the sources
  onto the centre line, because that is what bypass means.
- **Background playback** — the renderer runs in a media foreground service, so
  the sound continues with the screen off or the app closed. The notification
  has play, pause and stop; headset buttons work through the media session.
- **Seek, presets and saved settings** — drag the time bar to move inside the
  file. Narrow, Natural and Wide set stage width and room together. Width, room
  and bypass are remembered.
- **Storage** — the same monochrome rule as SignalWalk: black, white and grey.
- **Live capture (Android 10 and newer)** — press *Capture app audio*, allow
  screen/audio capture, and the phone's own playback goes through the renderer.
  This is the only supported way to reach another app: Spotify, Apple Music or a
  video can be rendered while they play. There is a delay of a few tens of
  milliseconds, so headphones are the honest way to listen. An app that sets
  `allowAudioPlaybackCapture` to false reads as silence; that call belongs to
  the other app and cannot be overridden.
- **Motion** — the cards rise in with a spring, controls dip under the finger,
  the preset values settle, and the stage eases into every change.

No network access. Three permissions, all for playback: `FOREGROUND_SERVICE`
and `FOREGROUND_SERVICE_MEDIA_PLAYBACK` to play with the screen off, and
`POST_NOTIFICATIONS` to show the controls. Files come in through the system
picker; the gyroscope needs no permission.

## Build

No Gradle. `aapt2` → `javac` → `d8` → `zip` → `apksig`:

```bash
bash tools/build.sh
```

Needs JDK 17 and an Android SDK with platform 33 and build-tools 34. Override the
paths with `ANDROID_HOME`, `ANDROID_JAR`, `AAPT2`, `D8` or `APKSIG_JAR`.
`tools/apksig.jar` ships with the project, and a keystore is generated on the
first build if it is missing.

Output: `SoundStage.apk`. `version.txt` drives the version name and code.

## Install

```bash
adb install -r SoundStage.apk
```

Or sideload the APK from the releases page. Android 8.0 or newer.

## What it cannot do

- **Process Spotify, Apple Music or any other app.** Their audio never reaches
  this process. Android deprecates attaching effects to the system mix, and the
  public `Spatializer` API only reports capability — it does not accept audio
  from apps.
- **Decode Apple Music's Dolby Atmos.** Apple Music decodes Atmos inside its own
  app, and only on phones its maker lists as Atmos-capable. On other phones that
  setting does nothing, and there is no stream to hand over.
- **Change the sound without changing the sound.** Spatial rendering moves level,
  time and phase; that is the effect. The bypass switch is the only setting that
  leaves the samples identical.
- **Use the phone's own spatializer.** Only an OEM implementation can feed the
  system `Spatializer`, and only for audio that goes through the system mixer.

## Source map

```
app/src/main/java/com/soundstage/app/
  MainActivity.java  screen, file picker, transport, seek, presets, head tracking
  PlaybackService.java  media foreground service, media session, notification
  PcmPlayer.java     MediaExtractor + MediaCodec decode, AudioTrack output
  Binaural.java      level, delay, head shadow, early reflections, bypass
  Capabilities.java  output route, mix format, Spatializer readout (reflection)
  StageView.java     the drawn stage: sources, arc, head, bypass line
  Motion.java        spring entrance, press feedback, value swaps
  Spring.java        the damped spring both of them step
```

## Limits

- The head model is structural, so it gives a believable stage, not a measured
  one. It is not a Dolby or Apple renderer and does not claim to be.
- Early reflections are two taps, not a room simulation: enough for placement,
  not for a hall.
- Bluetooth adds its own latency; head tracking follows the phone, not your ears,
  so a phone on a table tracks nothing.
- There is no gapless playback.
- A seek restarts the decoder at the nearest key frame, so it can land a short
  way before the time you picked.
- Background playback stops if the system kills the app under memory pressure.
