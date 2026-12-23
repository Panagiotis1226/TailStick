# TailStick: an always-on Tailscale client for Fire TV

This is a fork of the open-source [Tailscale Android client](https://github.com/tailscale/tailscale-android)
(BSD-3-Clause). The Go networking engine's source is unchanged from upstream; the fork builds it
with unused features left out and changes the Android shell around it, so the app works as an
unattended node on a Fire TV stick.

It is not an official Tailscale product. It installs under its own application id
(`io.github.panagiotis1226.tailstick`), so it can sit next to the official app, but only one of the
two can hold the VPN at a time.

## What it does

Everything the upstream app does, including:

- Connect to Headscale: Settings → account → ⋮ menu → "Use an alternate server". The same menu
  has "Add an account using an auth key", which takes a Headscale pre-auth key and avoids the
  browser login step.
- Run as an exit node: Exit Node → "Run as exit node".
- Act as a subnet router: Settings → Subnet routing → Add route.
- Reach services on other tailnet devices once connected.

Added by this fork, under Settings → Always-on:

| Setting | Default | What it does |
|---|---|---|
| Start on boot | On | Connects after the device boots, without opening the app. |
| Keep connected | On | Reconnects after an app update, and a 15-minute watchdog brings the tunnel back if the system killed it. A manual disconnect is respected until you connect again or the device restarts. |
| Keep device awake while routing | On for TV devices | While the device is an exit node or subnet router, holds a CPU and Wi-Fi lock so it keeps forwarding traffic with the screen off. Does nothing when the device is only a client. |
| Battery optimisation | n/a | Shows whether the app is exempt and asks the system for the exemption. |
| System always-on VPN | n/a | Opens the system VPN settings. |

Fire OS usually hides the last two system screens. When that happens the app shows the equivalent
adb command instead:

```
adb shell dumpsys deviceidle whitelist +io.github.panagiotis1226.tailstick
adb shell settings put secure always_on_vpn_app io.github.panagiotis1226.tailstick
adb reboot
```

Other changes:

- Optional prefilled Headscale URL, so it does not have to be typed with a remote (see below).
- Its own name, icon and TV banner.

## Efficiency compared with the official APK

Measured on the build of Tailscale 1.106.8 against the official universal APK for 1.106.7:

| | Official | TailStick |
|---|---|---|
| APK for a 32-bit Fire TV (`armeabi-v7a`) | 107.9 MB | 26.7 MB |
| APK for a 64-bit device (`arm64-v8a`) | 107.9 MB | 27.7 MB |
| Engine library, `armeabi-v7a` | 24.7 MB | 21.9 MB |
| Engine library, `arm64-v8a` | 25.8 MB | 22.9 MB |

The official figures for the engine library are from this repository's own build of the unmodified
upstream source, stripped the same way.

Where the difference comes from:

- **One CPU type per APK.** The official APK carries the engine for four CPU types and a device
  uses one. Native libraries are stored uncompressed and are not extracted on install, so the APK
  size is also the space the app takes on the device.
- **Unused engine features left out.** The official Android build links in features an Android app
  cannot use: TPM, BIRD, layer-2 tap, the relay server, app connectors, serve, ACME, the
  self-updater, doctor, packet capture, the web client and some debug helpers. `FIRETV_OMIT` in the
  `Makefile` lists them. Everything the app's screens use is kept.
- **No log uploads by default.** The official app uploads diagnostic logs to Tailscale's log
  server unless you turn that off. TailStick starts with it off, which removes the periodic upload
  work. You can turn it on under Settings.
- **Wake lock only when it is needed.** See "Keep device awake while routing" above.

What has not been measured: memory use, CPU use and power draw on a real device. A smaller
library and less background work should reduce all three, but nothing here proves by how much.

## Limits you should know about

- Throughput is bounded by userspace WireGuard, the same as the official app. Android gives a
  non-root app no faster path, so this fork does not make the tunnel itself quicker. Many Fire TV
  sticks also run a 32-bit system even on a 64-bit chip, and Go has no hand-optimised WireGuard
  cipher for 32-bit ARM, so expect modest speeds from a stick used as an exit node.
- The watchdog period is 15 minutes because that is the shortest Android allows for periodic work.
  A killed service is normally restarted by Android much sooner than that; the watchdog is the
  backstop.
- A force-stop from the system settings stops everything until the app is opened again. Android
  does not let any app override that.
- "Start on boot" needs the app to have been opened once after install, and the VPN permission to
  have been granted.
- Fire OS 5 and 6 are too old (the app needs Android 8). Vega OS devices are not Android and cannot
  run any APK.

## Build

Requirements: JDK 17 or newer, `make`, and about 6 GB of disk for the Android SDK and NDK.

```
make androidsdk        # one-time: installs the SDK and NDK
make firetv
```

This writes three APKs:

| File | For |
|---|---|
| `tailstick-armeabi-v7a.apk` | 32-bit devices, which is most Fire TV sticks |
| `tailstick-arm64-v8a.apk` | 64-bit devices |
| `tailstick.apk` | Either; carries both libraries and is about twice the size |

To see which your device needs, run `adb shell getprop ro.product.cpu.abilist`. If the list
starts with `arm64-v8a`, use the 64-bit APK; otherwise use the 32-bit one.

The first `make firetv` compiles the Go engine and takes several minutes. Later runs reuse Go's
build cache and take about as long as the Android build alone.

`make firetv` signs with the keystore named in `android/local.properties`:

```
sdk.dir=/path/to/android-sdk
sideload.storeFile=../signing/tailstick.jks
sideload.storePassword=...
sideload.keyAlias=tailstick
sideload.keyPassword=...
# Optional: prefill your Headscale URL on the "Use an alternate server" screen.
tailstick.defaultControlUrl=https://headscale.example.com
```

Create a keystore once and keep it. Android only installs an update over an existing install when
both are signed with the same key; if you lose it you have to uninstall, reinstall and log in
again.

```
keytool -genkeypair -keystore signing/tailstick.jks -storetype PKCS12 \
  -alias tailstick -keyalg RSA -keysize 4096 -validity 10950
```

Neither `android/local.properties` nor `signing/` is committed.

## Install on a Fire TV

1. On the Fire TV: Settings → My Fire TV → Developer options → turn on ADB debugging.
   (If Developer options is missing, open About and press Select on the device name seven times.)
2. From a computer on the same network:

   ```
   adb connect <fire-tv-ip>:5555
   adb install -r tailstick-armeabi-v7a.apk
   ```

3. Open TailStick, accept the VPN prompt, and log in to your Headscale server.
4. In Headscale, approve the routes the node advertises. Exit node and subnet routes do nothing
   until they are approved on the server.

## Keeping up with upstream

The fork's changes are a handful of new files plus small edits, so upstream merges should stay
easy:

```
git remote add upstream https://github.com/tailscale/tailscale-android.git
git fetch upstream && git merge upstream/main
```

New files: `AlwaysOn.kt`, `AlwaysOnWatchdogWorker.kt`, `BootReceiver.kt`, `ui/view/AlwaysOnView.kt`
and their tests.
Edited: `IPNService.kt`, `App.kt`, `MainActivity.kt`, `AppRoutes.kt`, `SettingsView.kt`,
`SettingsViewModel.kt`, `CustomLogin.kt`, the manifest, `strings.xml`, `shortcuts.xml`, the
launcher icon and TV banner, `build.gradle.kts` and the `Makefile`.

This tree is based on upstream's `release-branch/1.106` (Tailscale 1.106.8).
