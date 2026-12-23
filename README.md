# Bloodstremio

A minimal, fast app for your Stremio account on Android TV and Android phones, written in [Blood](https://blood-lang.org).

> **Unofficial.** This project is not affiliated with, endorsed by or supported by Stremio or
> Smart Code Ltd. "Stremio" is their trademark. It is also not an official Blood or Anomaly project.
> It ships no content and no addons: it shows what the addons in your own account return, and what
> you watch through them is your responsibility.

## What it does

- Home with Continue Watching, upcoming episodes and your addons' catalogs.
- Search across your addons.
- Your library, with Stremio's sorts and filters. Progress and watched state stay in your account.
- Episodes and sources, a player with subtitle and audio choice, skip intro and recap, next episode.
- Sign in by scanning a code with your phone. Everything works with the TV remote.
- The same on your phone, and it can play on the TV instead: see [Phone](#phone).
- Optional: drive the TV from a computer with the `bloodstremio` command.

It plays links, not torrents. If your addons only offer torrents, you need a debrid service
configured in them.

## What it talks to

- Stremio (`api.strem.io`, `link.stremio.com` for sign-in) and the addons installed in your account.
- To find intros and credits: TheIntroDB, IntroDB and AniSkip (with Kitsu for anime ids). They
  receive the show's id and episode number.
- GitHub, to look for a newer release.

## Requirements

An Android TV or Google TV on Android 9 or newer, with an ARM processor (32- or 64-bit). It has been
used on a Sony Bravia (Android 9) and tested on the Android 16 Google TV emulator; other TVs are
untested.

## Install

On the TV:

1. Install **Downloader** (by AFTVnews) from the TV's app store.
2. In Downloader, enter this address:

   ```
   github.com/alarivan/bloodstremio/releases/latest/download/bloodstremio.apk
   ```

3. When Android asks, allow Downloader to install apps, then choose **Install**.
4. Open Bloodstremio and scan the code with your phone.

Or from a computer, with ADB debugging on: `adb connect <tv address>:5555`, then
`adb install bloodstremio.apk`.

Addons are managed in Stremio itself (phone or web), not in this app.

## Phone

An Android 10 or newer phone with a 64-bit ARM processor. Open this on the phone, allow your browser to
install apps when Android asks, and sign in to Stremio in the app:

```
github.com/alarivan/bloodstremio/releases/latest/download/bloodstremio-phone.apk
```

**Watching on the TV.** On the TV open **Settings, Phone remote**; on the phone tap **This phone** at the
top and scan the code. Both must be on the same Wi-Fi. While the switch says TV, what you pick on the
phone plays on the TV, with play, pause, seek and next on the phone. The phone's player also has a
**Watch on TV** button that carries on where you are.

**Saying what to watch.** The box at the bottom takes typed or dictated sentences ("play The Pitt",
"back 30"). Plain commands need no AI. For vaguer ones the app uses Gemini Nano, on the phone itself,
where the phone has it (**Settings, Gemini Nano**).

**Security.** The TV listens on your network only while a phone is paired. The connection is encrypted
and tied to the code you scanned. A paired phone can start and control playback, nothing else.
**Settings, Phone remote, Remove paired phones** forgets them all.

## Update

**Settings, Update** on the TV or the phone. A dot on the gear means a newer release is out. The first time,
Android asks you to let Bloodstremio install apps.

## The computer command (optional)

```sh
(cd bloodstremio && blood build bloodstremio_ctl.main -o ~/.local/bin/bloodstremio)   # needs Blood 0.0.19
bloodstremio link                                     # prints a link; approve it on stremio.com
echo <tv address>:5555 > ~/.config/bloodstremio/tv    # or set BLOODSTREMIO_TV
bloodstremio                                          # lists the commands
```

It reaches the TV over ADB and expects `adb` at `~/Android/Sdk/platform-tools/adb`.

## Build

The 32-bit ARM Android target is not in Blood yet: apply `toolchain/android-armv7.patch` to a
[Blood](https://github.com/anomalyco/blood) 0.0.19 checkout in `compiler/`. `build.sh` then uses
`compiler/.blood-out/blood1` and `std-store1`, the Android SDK and NDK, and JDK 21.

```sh
ANDROID_SERIAL=<tv address>:5555 bloodstremio/build.sh install
```

`bloodstremio/release.sh "what changed"` publishes a release. GitHub Actions builds the tagged commit
(`.github/workflows/build.yml`), and the script signs that build on your computer with the release key
in `~/.config/bloodstremio/` (`release.jks`, `release.password`), so the key is never on GitHub.
Without the key, `build.sh` signs with the debug key, and Android installs an update only over an app
signed with the same key.

## Licence

MIT. The native host in `bloodstremio/android/native/` and the compiler patch in `toolchain/` are
adapted from [Blood](https://github.com/anomalyco/blood) (MIT, © 2026 Anomaly). Account and library
behaviour follows [stremio-core](https://github.com/Stremio/stremio-core).
