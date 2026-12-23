# Bloodstremio

A minimal, fast Android TV app for your Stremio account, written in [Blood](https://blood-lang.org).

> **Unofficial.** This project is not affiliated with, endorsed by or supported by Stremio or
> Smart Code Ltd. "Stremio" is their trademark. It is also not an official Blood or Anomaly project.
> It ships no content and no addons: it shows what the addons in your own account return, and what
> you watch through them is your responsibility.

## What it does

- Home with Continue Watching, upcoming episodes and your addons' catalogs.
- Your library, with Stremio's sorts and filters. Progress and watched state stay in your account.
- Episodes and sources, a player with subtitle and audio choice, skip intro and recap, next episode.
- Works with the remote, and from a computer with the `bloodstremio` command.

## What it talks to

- Stremio's API (`api.strem.io`) and the addons installed in your account.
- To find intros and credits: TheIntroDB, IntroDB and AniSkip (with Kitsu for anime ids). They
  receive the show's id and episode number.
- GitHub, to look for a newer release.

## Requirements

An Android TV on Android 9 or newer that runs 32-bit ARM apps (`armeabi-v7a`). It has been used on
one Sony Bravia; other TVs are untested.

## Install

1. Turn on ADB debugging on the TV (Developer options).
2. Download `bloodstremio.apk` from [Releases](../../releases/latest), then:

   ```sh
   adb connect <tv address>:5555
   adb install bloodstremio.apk
   ```

3. Sign in. The app has no sign-in screen yet: it takes your session from the `bloodstremio` command.

   ```sh
   (cd bloodstremio && blood build bloodstremio_ctl.main -o ~/.local/bin/bloodstremio)   # needs Blood 0.0.19
   bloodstremio link       # prints a link; approve it on stremio.com
   echo <tv address>:5555 > ~/.config/bloodstremio/tv                            # or set BLOODSTREMIO_TV
   bloodstremio tv-link    # hands the session to the TV
   ```

`bloodstremio` expects `adb` at `~/Android/Sdk/platform-tools/adb`.

## Update

- On the TV: **Settings, Update**. A dot on the gear means a newer release is out. The first time,
  Android asks you to let Bloodstremio install apps.
- From the computer: `bloodstremio update`.

## Build

The 32-bit ARM Android target is not in Blood yet: apply `toolchain/android-armv7.patch` to a
[Blood](https://github.com/anomalyco/blood) 0.0.19 checkout in `compiler/`. `build.sh` then uses
`compiler/.blood-out/blood1` and `std-store1`, the Android SDK and NDK, and JDK 21.

```sh
ANDROID_SERIAL=<tv address>:5555 bloodstremio/build.sh install
```

`bloodstremio/release.sh "what changed"` publishes a release. The APK is signed with
`~/.android/debug.keystore`: an update installs only over an app signed with the same key.

## Licence

MIT. The native host in `bloodstremio/android/native/` and the compiler patch in `toolchain/` are
adapted from [Blood](https://github.com/anomalyco/blood) (MIT, © 2026 Anomaly). Account and library
behaviour follows [stremio-core](https://github.com/Stremio/stremio-core).
