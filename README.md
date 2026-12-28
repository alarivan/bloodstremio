# Bloodstremio

**Your Stremio library on your TV and your phone, fast.** Written in [Blood](https://blood-lang.org).

> **Unofficial.** Not affiliated with Stremio, Blood or Anomaly. It ships no content and no addons.

[![The Bloodstremio demo](screenshots/demo-poster.jpg)](https://cdn.jsdelivr.net/gh/alarivan/bloodstremio@v10/screenshots/demo.mp4)

**[▶ Watch the demo](https://cdn.jsdelivr.net/gh/alarivan/bloodstremio@v10/screenshots/demo.mp4)**

## What you get

- **On the TV:** Continue Watching, upcoming episodes, your addons' catalogs, search and your library,
  all with the TV remote.
- **On the phone:** the same, with a touch player.
- **Phone to TV:** pick on the phone and watch on the TV, or hand over mid-episode.
- **Say what to watch:** type on the phone, or tap the microphone and speak: "play The Pitt", or
  "back 30" while the TV plays. Speech becomes text on the phone, through [Hex](https://github.com/anomalyco/hex)
  if you have it (with **Labs → Keyboard → Answer apps' speech requests** on), else through Android itself
  (Android 12 and newer).
  Turn on [smarter mode](#smarter-mode) and a model does whole requests: "start the show I was
  watching last", "that one in 4K, on the TV".
- **Hide the bar:** on the phone, the button beside Settings in the bottom bar hides or shows the
  speak-and-type bar.
- **Watch on** (a setting, off by default): links your addons give to Netflix, Prime Video and other
  services open there.
- **Player:** subtitles and audio, skip intro and recap, and the next episode from the same release, looked up
  while you watch.
- **Torrents** (a setting: Off by default, VPN only, or On): plays your addons' torrent streams. **VPN only**
  refuses them without a VPN and stops the one playing if it disconnects. While one plays, other
  peers see your IP address and you upload pieces to them.

You need a Stremio account with your addons already installed.

## Screenshots

**TV**

<p>
  <img src="screenshots/tv-home.jpg" width="49%" alt="TV home: Continue Watching with new-episode badges and upcoming episodes">
  <img src="screenshots/tv-library.jpg" width="49%" alt="TV library with filters and sorting">
  <img src="screenshots/tv-sources.jpg" width="49%" alt="TV sources: watch on Netflix, Apple TV, Prime Video and others">
  <img src="screenshots/tv-player.jpg" width="49%" alt="TV player with subtitles and a Skip intro button">
</p>

**Phone**

<p>
  <img src="screenshots/phone-home.jpg" width="24%" alt="Phone home, with the field to type or speak a request">
  <img src="screenshots/phone-sources.jpg" width="24%" alt="Phone sources: watch on Netflix, Apple TV and others">
  <img src="screenshots/phone-agent.jpg" width="24%" alt="Smarter mode started a show on the TV; the phone is its remote">
  <img src="screenshots/phone-confirm.jpg" width="24%" alt="Smarter mode asks before removing a title from the library">
</p>

## Install

### Phone (Android 10 or newer, 64-bit)

1. Install [Obtainium](https://github.com/ImranR98/Obtainium/releases/latest): download
   `app-release.apk`, open it, and allow your browser to install apps when Android asks. Obtainium
   installs Bloodstremio and keeps it updated.
2. On the phone, open **[Add Bloodstremio to Obtainium](https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22app.bloodstremio.phone%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2Falarivan%2Fbloodstremio%22%2C%22author%22%3A%22alarivan%22%2C%22name%22%3A%22Bloodstremio%22%2C%22additionalSettings%22%3A%22%7B%5C%22apkFilterRegEx%5C%22%3A%5C%22phone%5C%22%7D%22%7D)**
   and confirm.
3. In Obtainium, open **Bloodstremio** and tap **Install**.
4. Open Bloodstremio and tap **Sign in with Stremio**.

Without Obtainium: download
[bloodstremio-phone.apk](https://github.com/alarivan/bloodstremio/releases/latest/download/bloodstremio-phone.apk)
and open it.

### TV (Android TV or Google TV 9 or newer)

1. Install **Downloader** (by AFTVnews) from the TV's app store.
2. In Downloader, enter:
   ```
   github.com/alarivan/bloodstremio/releases/latest/download/bloodstremio.apk
   ```
3. Allow Downloader to install apps when Android asks, then choose **Install**.
4. Open Bloodstremio and scan the code with your phone's camera.

Addons are managed in Stremio itself (phone or web).

## Watch on the TV from your phone

1. On the TV: **Settings → Phone remote**.
2. On the phone: tap **This phone** at the top and scan the code.

The phone pairs with one TV at a time: for another TV, first tap **Forget** in the phone's Settings.

Both must be on the same home network. Keep the TV on with Bloodstremio open: most TVs do not let a
phone open it. While the switch says TV, what you pick on the phone plays on the TV, with play, pause,
seek, next and volume on the phone; while the TV plays, the phone's volume buttons change the TV's volume. Lock the phone with the app open and the lock screen gets Play and Pause for the TV, and the volume buttons stay the TV's while it plays. The phone's player also has **Watch on (your TV)**: the film stays paused on the phone until the TV shows it. If the TV refuses it or cannot be reached before anything is sent, it plays on the phone, which says why. If after 20 seconds the TV answers without the film, the phone says it hasn't started it yet and keeps waiting; pressing Play on the phone ends the wait and plays there. After 3 minutes, or if you leave the player with Home or the phone sleeps, the film stays paused on the phone, which says it may be playing on the TV. Closing the player leaves the request standing: the phone becomes the TV's remote if the film appears. The other way round: switch the phone to
This phone and play what the TV is playing, and it carries on there from the same source and place
and the TV stops. The phone and the TV must be signed in to the same Stremio account.

## The TV from a Garmin watch (a test)

With Garmin Connect on the phone and a TV paired, turn on **Settings → Garmin watch** on the phone (the row appears
once both are there). A notification stays while it is on. It works with the phone locked, and starts again by itself
after the phone restarts or the app is updated. The watch app is not in Garmin's store: [build it](#for-developers) and
copy it to `GARMIN/Apps` on the watch over USB. Open it on the watch: the time is large in the middle, plus above it is
louder, minus below quieter, and the button under the time shows whether the film plays or is paused (both signs when
the watch cannot know). One short buzz means the TV did it; two long ones mean it did not, or that the watch could
not tell, with a few words on what to do.

- **Tap the middle**, or press the watch's action button, to play or pause. Only a film that is on the TV's screen
  pauses or resumes; to resume, the TV's app has to be newer than version 17.
- **Tap plus or minus**, swipe up or down, or press UP and DOWN for louder and quieter, one step each. The volume works whenever the
  TV is on, also in other apps.
- **Tap the arrowhead or OK** beside the button for the TV remote's Back and OK, anywhere in Bloodstremio and nowhere
  else; the TV's app has to be newer than version 18. The watch's own BACK button leaves the watch app.
- **Hold UP** for the two switches, **Fist bump** and **Vibration**: tap one, or choose with UP and DOWN and press
  START. BACK leaves.
- **Fist bump** (off until you turn it on): rest your arm and bump your fist forward three times quickly to play or
  pause. It listens only while the app's screen is in front, and off means the motion sensor is not used.
- **Vibration** (on until you turn it off): off, the watch app never buzzes.

After you turn the phone's setting on, the phone keeps to the first sender it hears from, so open the app on your watch right away.
If the watch then says to turn the setting off and on, another watch or an app on the phone was first.

## Smarter mode

Optional, and off until you turn it on. A language model reads what you type or say and works the
app for you: your history and library, search, sources, playing on the phone or TV, playback controls,
settings. Changes to your library wait for your **Confirm**.

1. Get a key from [Google AI Studio](https://aistudio.google.com/apikey). Gemini has a free tier.
2. On the phone: **Settings → Smarter mode**, and paste the key.

Any service that speaks OpenAI's chat API with tools works instead: set **Model service** and **Model**,
for example OpenRouter, or a model server on a computer at home (`http://192.168.…:11434/v1`).

While it is on, what you type, the titles involved and your watch history are sent to that service. On
Gemini's free tier Google may use them to improve its products. Your Stremio key and your addons' and
streams' addresses are never sent. Plain commands ("pause", "back 30") still run on the phone.

## Updates

- **TV:** Settings → Update. A dot on the gear means there is a newer version.
- **Phone:** Obtainium, or Settings → Update.

To try test versions on the phone, open Bloodstremio in Obtainium → **Additional options** and turn on **Include prereleases**.

The first time, Android asks you to let Bloodstremio install apps.

## Privacy and security

- It talks to Stremio, the addons in your account and the video and image hosts they point to, GitHub
  (updates) and, to find intros and credits, TheIntroDB, IntroDB, AniSkip and Kitsu (they get the
  title's id and episode number). The phone uses Google Play services to scan codes.
- Unless you turn on [smarter mode](#smarter-mode), sentences you type are understood on the phone itself,
  by simple rules. Titles it has to search for go to your addons. The microphone button keeps the audio
  on the phone: Hex or Android's on-device recognizer turns it into text.
- The TV listens on your network only while a phone is paired or being paired. The connection is encrypted and tied to
  the code you scanned. A paired phone can play, control playback, show titles and screens, change playback and
  look settings, and press OK and Back in Bloodstremio. OK does to whatever is selected what it does on the TV's remote,
  so a paired phone can change what you can there. **Settings → Phone remote → Remove paired phones** forgets them.

---

## For AI agents

<details>
<summary><b>Install on a TV or phone over ADB</b></summary>

| | TV | Phone |
|---|---|---|
| File | `bloodstremio.apk` | `bloodstremio-phone.apk` |
| Package | `app.bloodstremio.tv` | `app.bloodstremio.phone` |
| Screen to launch | `app.bloodstremio.HomeActivity` | `app.bloodstremio.MainActivity` |
| Needs | Android 9+, ARM 32 or 64 bit | Android 10+, ARM 64 bit |

Releases: `https://github.com/alarivan/bloodstremio/releases/latest/download/<file>`

1. Ask the person to turn on developer options (Settings → About, on a TV often under System; press the
   build number 7 times), then:
   - **TV:** if Developer options has **Wireless debugging**, follow the phone's wireless steps. Otherwise
     turn on USB or network debugging, run `adb connect <tv-ip>:5555`, and they accept the prompt on
     screen.
   - **Phone:** USB debugging with a cable, or Wireless debugging (Android 11+):
     `adb pair <ip:pairing-port>` with the code shown, then `adb connect <ip:port>` with the other port,
     on the main Wireless debugging screen.

   `adb devices` lists the `<device>` name used below.
2. Download and check the signature. The certificate's SHA-256 must be
   `69470c98d8ebf1b31e67cb66f23585d6d49ce16f0e6565e82d443e572558505c`:
   ```sh
   curl -fLO https://github.com/alarivan/bloodstremio/releases/latest/download/<file>
   ~/Android/Sdk/build-tools/<version>/apksigner verify --print-certs <file>   # needs Java
   ```
3. Install, start and confirm:
   ```sh
   adb -s <device> install -r <file>
   adb -s <device> shell am start -n <package>/<screen>
   adb -s <device> shell dumpsys package <package> | grep versionName
   ```
4. Signing in to Stremio and pairing a phone need the person: they scan or approve on their own screen.

Do not uninstall an existing install without asking: it signs the person out.

</details>

<details>
<summary><b>Drive the TV from a computer (<code>bloodstremio</code> command)</b></summary>

Needs a clone of this repository, [Blood 0.0.22](https://github.com/anomalyco/blood/releases/tag/v0.0.22),
`curl`, and `~/.local/bin` on your `PATH`.

```sh
(cd bloodstremio && blood build bloodstremio_ctl.main -o ~/.local/bin/bloodstremio)   # Blood 0.0.22
bloodstremio link                                   # prints a link; the person approves it
echo <tv-ip>:5555 > ~/.config/bloodstremio/tv       # or set BLOODSTREMIO_TV
bloodstremio tv-link                                # signs the TV app in with that account
bloodstremio                                        # lists every command
```

It reaches the TV over ADB and expects `adb` at `~/Android/Sdk/platform-tools/adb`.

- `search`, `episodes`, `sources` find things; `play`, `pause`, `seek`, `status` control playback.
- `next` follows the last `play` made with this command, not what was started with the remote.
- `ok` and `back` are the TV remote's keys, pressed only while Bloodstremio is on the TV's screen. `ok` acts on
  whatever is selected: only when asked.
- `add`, `remove`, `forget`, `watched`, `unwatched` change the person's real Stremio library: only when asked.
- Never print anything under `~/.config/bloodstremio`: it holds the account key.

</details>

## For developers

<details>
<summary><b>Build and release</b></summary>

In `bloodstremio/`: `core/` is both apps' logic, `android/` the TV app, `phone/` the phone app, `common/` what both compile,
`remote/` the phone-to-TV protocol, `watch/` the Garmin watch app.

The watch app needs Garmin's Connect IQ SDK and your watch model's files, both from Garmin's SDK Manager, and a
developer key (`openssl genrsa 4096 | openssl pkcs8 -topk8 -outform DER -nocrypt -out KEY`):
`GARMIN_KEY=KEY bloodstremio/watch/build.sh fenix7` makes `build/bloodstremio-watch.prg`.

The fist bump's detector is Blood (`watch/gesture/`), checked in as the Monkey C it becomes
(`watch/source/Gesture.mc`), so building needs no compiler. To change it, `watch/gesture/generate.sh` writes it
again; that takes a Blood compiler with `--emit monkeyc`, which is not published yet.

The 32-bit ARM Android target is not in Blood yet, so build a patched compiler first. You need
[Blood 0.0.22](https://github.com/anomalyco/blood/releases/tag/v0.0.22), the Android SDK and NDK, and JDK 21.

```sh
git clone --depth 1 --branch v0.0.22 https://github.com/anomalyco/blood compiler
(cd compiler && git apply ../toolchain/android-armv7.patch && mkdir -p .blood-out &&
  blood build blood.drive.main -o .blood-out/blood1 &&
  .blood-out/blood1 build --std-store .blood-out/std-store1)

(cd bloodstremio && blood test)
ANDROID_SERIAL=<tv-ip>:5555 bloodstremio/build.sh install
bloodstremio/release.sh "what changed"   # publisher only: commits, tags, pushes and publishes
```

`release.sh` has GitHub Actions build the tagged commit, checks that build's attestation, signs it on your
computer with the key in `~/.config/bloodstremio/` and publishes it. The key is never on GitHub. Without
it, `build.sh` signs with the debug key, and Android installs an update only over an app signed with the
same key.

</details>

## Licence

MIT. The native host in `bloodstremio/android/native/` and the compiler patch in `toolchain/` are adapted
from [Blood](https://github.com/anomalyco/blood) (MIT, © 2026 Anomaly). Account and library behaviour
follows [stremio-core](https://github.com/Stremio/stremio-core).
