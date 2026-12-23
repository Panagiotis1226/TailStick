# Tailnet TV: an always-on fork for Fire TV

This is a fork of the open-source [Tailscale Android client](https://github.com/tailscale/tailscale-android)
(BSD-3-Clause). The Go networking engine is unchanged from upstream. The fork changes the Android
shell around it so the app works as an unattended node on a Fire TV stick.

It is not an official Tailscale product. It installs under its own application id
(`dev.tailnettv.client`), so it can sit next to the official app, but only one of the two can hold
the VPN at a time.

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
| Keep device awake while connected | On for TV devices | Holds a CPU and Wi-Fi lock while the tunnel is up, so the stick keeps forwarding traffic while its screen is off. |
| Battery optimisation | n/a | Shows whether the app is exempt and asks the system for the exemption. |
| System always-on VPN | n/a | Opens the system VPN settings. |

Fire OS usually hides the last two system screens. When that happens the app shows the equivalent
adb command instead:

```
adb shell dumpsys deviceidle whitelist +dev.tailnettv.client
adb shell settings put secure always_on_vpn_app dev.tailnettv.client
adb reboot
```

Other changes:

- ARM-only build (`armeabi-v7a` and `arm64-v8a`), which covers every Fire TV device and roughly
  halves the APK compared with upstream's all-ABI build.
- Optional prefilled Headscale URL, so it does not have to be typed with a remote (see below).

## Limits you should know about

- Throughput is bounded by userspace WireGuard, the same as the official app. Android gives a
  non-root app no faster path, so this fork does not make the tunnel itself quicker.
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
make firetv            # builds tailnet-tv.apk
```

The first `make firetv` compiles the Go engine and takes several minutes; later builds are fast.

`make firetv` signs with the keystore named in `android/local.properties`:

```
sdk.dir=/path/to/android-sdk
sideload.storeFile=../signing/tailnet-tv.jks
sideload.storePassword=...
sideload.keyAlias=tailnet-tv
sideload.keyPassword=...
# Optional: prefill your Headscale URL on the "Use an alternate server" screen.
tailnettv.defaultControlUrl=https://headscale.example.com
```

Create a keystore once and keep it. Android only installs an update over an existing install when
both are signed with the same key; if you lose it you have to uninstall, reinstall and log in
again.

```
keytool -genkeypair -keystore signing/tailnet-tv.jks -storetype PKCS12 \
  -alias tailnet-tv -keyalg RSA -keysize 4096 -validity 10950
```

Neither `android/local.properties` nor `signing/` is committed.

## Install on a Fire TV

1. On the Fire TV: Settings → My Fire TV → Developer options → turn on ADB debugging.
   (If Developer options is missing, open About and press Select on the device name seven times.)
2. From a computer on the same network:

   ```
   adb connect <fire-tv-ip>:5555
   adb install -r tailnet-tv.apk
   ```

3. Open Tailnet TV, accept the VPN prompt, and log in to your Headscale server.
4. In Headscale, approve the routes the node advertises. Exit node and subnet routes do nothing
   until they are approved on the server.

## Keeping up with upstream

The fork's changes are a handful of new files plus small edits, so upstream merges should stay
easy:

```
git remote add upstream https://github.com/tailscale/tailscale-android.git
git fetch upstream && git merge upstream/main
```

New files: `AlwaysOn.kt`, `AlwaysOnWatchdogWorker.kt`, `BootReceiver.kt`, `ui/view/AlwaysOnView.kt`.
Edited: `IPNService.kt`, `App.kt`, `MainActivity.kt`, `AppRoutes.kt`, `SettingsView.kt`,
`SettingsViewModel.kt`, `CustomLogin.kt`, the manifest, `strings.xml`, `shortcuts.xml`,
`build.gradle.kts` and the `Makefile`.

This tree is based on upstream's `release-branch/1.106` (Tailscale 1.106.8).
