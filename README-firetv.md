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
| Keep connected | On | Checks every 30 seconds that the tunnel really works and repairs it if not, and brings the app back if the system killed it. See "How Keep connected works" below. A manual disconnect is respected until you connect again or the device restarts. |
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
- No "share to Tailscale" target, which a TV has no use for. Receiving Taildrop files still works.
- The node reports itself to the control server as the app `tailstick` (the `App` field of its
  host information). The Tailscale version it reports is unchanged.

## How Keep connected works

A running VPN service is not proof of a working tunnel, so the app asks the engine for its real
state every 30 seconds and acts on what it finds:

| What it finds | What it does |
|---|---|
| The service is gone | Starts it again at once. |
| The engine is stopped, though nobody disconnected | Asks it to connect, after two checks in a row. |
| The engine says it is running, but the VPN interface is not up | Restarts the tunnel, after four checks. |
| The engine is stuck starting, and the device has a network | Restarts the tunnel, after six checks. |
| The engine does not answer at all | Restarts the app's process, after three checks, and at most once in 30 minutes. |
| The device is logged out, the key expired, or the VPN permission was taken away | Nothing. Only you can fix these, in the app. |
| No network | Nothing. There is nothing to repair. |

A repair that does not help doubles the wait before the next attempt, up to sixteen times the
original wait, so a problem
that cannot be fixed from the device (the control server being down, say) does not cause endless
restarts.

When the app itself is not running there is nobody to do the checking, so three things bring it
back:

- If the service is destroyed, or the app is swiped away, an alarm restarts it 3 seconds later.
- Every check pushes a second alarm 60 seconds into the future. If the process dies without
  warning, that alarm goes off and restarts it.
- Android's periodic job scheduler runs a last check every 15 minutes, the shortest period it
  allows.

Android may restart a killed VPN service by itself, but do not count on it: in the emulator test,
on Android 13, it did not, and the alarm was what brought the app back.

## Efficiency compared with the official APK

Measured on the build of Tailscale 1.106.8 against the official universal APK for 1.106.7:

| | Official | TailStick |
|---|---|---|
| APK for a 32-bit Fire TV (`armeabi-v7a`) | 107.9 MB | 26.7 MB |
| APK for a 64-bit device (`arm64-v8a`) | 107.9 MB | 27.6 MB |
| Engine library, `armeabi-v7a` | 24.7 MB | 22.0 MB |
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
- **Profile-guided optimisation.** The engine is compiled with a CPU profile of traffic going
  through the tunnel (`libtailscale/tailstick.pgo`), so the compiler optimises the Go code that
  carries packets. The gain is small: 1.4% more throughput on average over 22 paired runs, with an
  uncertainty of about 0.8%, for 0.6% more library. That was measured on the x86 machine the
  profile was recorded on, not on a stick. The ciphers are assembly on both and gain nothing from
  this.
- **Memory limit sized to the device.** Go does not know how much RAM a device has. The engine
  now reads it and sets a soft limit of one eighth of it (at least 64 MB, at most 256 MB; about
  117 MB on a 1 GB stick). In ordinary use the engine stays far below that and nothing changes; it
  only makes the garbage collector work harder during a burst that would otherwise grow the heap
  until Android kills the app. When Android reports that the device is short of memory, the engine
  also hands its unused memory back at once instead of holding it.
- **Unused app code removed.** Upstream keeps every class of the app whether or not anything
  uses it. TailStick lets the shrinker drop the unused ones (about a tenth of the app's own
  classes, 0.1 MB of APK). Classes that remain are not renamed or rewritten.

What has not been measured: memory use, CPU use and power draw on a real device. The changes above
should reduce all three, but nothing here proves by how much.

## Limits you should know about

- Throughput is bounded by userspace WireGuard, the same as the official app. Android gives a
  non-root app no faster path, so this fork does not make the tunnel itself quicker. The ciphers
  are not the bottleneck: Tailscale's WireGuard already uses hand-optimised NEON assembly for them
  on 32-bit ARM, which is what most Fire TV sticks run, and this build includes it. What limits a
  stick used as an exit node is the rest of the path through the app, and its Wi-Fi.
- The alarms that restart a dead app are not exact. Up to Android 11, which covers Fire OS, the
  app asks for a 10-second window. From Android 12 the system decides, and in the emulator test on
  Android 13 the alarm came more than a minute late. Neither has been timed on a Fire TV.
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

`make firetv` checks the list of left-out engine features, builds the engine, runs the unit tests
and writes:

| File | For |
|---|---|
| `tailstick-armeabi-v7a.apk` | 32-bit devices, which is most Fire TV sticks |
| `tailstick-arm64-v8a.apk` | 64-bit devices |
| `tailstick.apk` | Either; carries both libraries and is about twice the size |
| `tailstick-symbols.zip` | The engine's debug symbols for both CPU types |

Keep the symbols file with the APKs you install. A native crash report from a device can only be
decoded with the symbols of the exact build that crashed.

To see which your device needs, run `adb shell getprop ro.product.cpu.abilist`. If the list
starts with `arm64-v8a`, use the 64-bit APK; otherwise use the 32-bit one.

The first `make firetv` compiles the Go engine and takes several minutes. Later runs reuse Go's
build cache and take about as long as the Android build alone.

The app's version is upstream's version followed by TailStick's own, for example
`1.106.8-tdb2f58742-g1a2b3c4d5-tailstick0.2.0`. TailStick's part comes from the `TAILSTICK_VERSION`
file.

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

Without a keystore the build still works and signs with Android's debug key. Such an APK installs
and runs, but a later, properly signed APK cannot update it; you would have to uninstall first.

## Checks and releases on GitHub

Three workflows replace upstream's, which are written for Tailscale's own repository:

| Workflow | Runs on | What it does |
|---|---|---|
| TailStick | Pushes to `main`, pull requests | Licence headers, `go mod tidy`, the feature guard, Go tests, then a full `make firetv` and the Kotlin format check. Uploads debug-signed APKs. |
| TailStick smoke test | Pushes to `main`, pull requests, or by hand | Builds the release APK for the x86_64 emulator and runs it for real: install, log in to a private control server with an auth key, pass traffic to another node, check that the always-on monitor judges that tunnel healthy, then kill the app and wait for the tunnel to carry traffic again. |
| TailStick release | A pushed tag such as `v0.2.0` | Builds, signs and publishes the three APKs, the symbols and their SHA-256 sums as a GitHub release. |

The first two only run the checks that a change can affect. `scripts/tailstick-changes.sh` maps
changed files to groups of checks, and each job or step runs only if its group is named:

| Group | Checks | Triggered by changes to |
|---|---|---|
| `headers` | Licence headers | Go, Kotlin and Java sources |
| `go` | `go mod tidy`, feature guard, Go tests | Go sources, `go.mod`, the engine, the Makefile |
| `build` | Engine and APK build | The app, the engine, the Makefile, `TAILSTICK_VERSION` |
| `kotlin` | Kotlin unit tests, format check | Anything under `android/` |
| `smoke` | Emulator test | The app (not its unit tests), the engine, the emulator test itself |

A change to documentation or to `dist/` runs nothing. A file that matches no rule runs everything.
Run the script without arguments to see what your uncommitted work needs:

```
scripts/tailstick-changes.sh
```

One consequence: a green result on the latest commit says that commit's changes passed, not that
everything did. If an earlier commit failed and a later one only touched documentation, the
failure is still there.

To cut a release: set `TAILSTICK_VERSION`, commit, then tag that commit `v<version>` on `main` and
push the tag. The release workflow refuses a tag that does not match the file or is not on `main`,
and refuses to publish an APK signed with the debug key.

The release workflow needs four repository secrets (Settings → Secrets and variables → Actions):

| Secret | Value |
|---|---|
| `TAILSTICK_KEYSTORE_BASE64` | The keystore file, base64-encoded: `base64 -w0 signing/tailstick.jks` |
| `TAILSTICK_KEYSTORE_PASSWORD` | `sideload.storePassword` from your `local.properties` |
| `TAILSTICK_KEY_ALIAS` | `tailstick` |
| `TAILSTICK_KEY_PASSWORD` | `sideload.keyPassword` from your `local.properties` |

## Install on a Fire TV

Ready-built, signed APKs of the current release are in [`dist/`](dist/), with their SHA-256 sums
in `dist/SHA256SUMS`. Pick the file for your device as described under "Build" above.

1. On the Fire TV: Settings → My Fire TV → Developer options → turn on ADB debugging.
   (If Developer options is missing, open About and press Select on the device name seven times.)
2. From a computer on the same network:

   ```
   adb connect <fire-tv-ip>:5555
   adb install -r dist/tailstick-0.1.0-armeabi-v7a.apk
   ```

   Without a computer: install the Downloader app on the Fire TV, allow it to install unknown
   apps (Settings → My Fire TV → Developer options), and give it this address:

   ```
   https://github.com/Panagiotis1226/TailStick/raw/main/dist/tailstick-0.1.0-universal.apk
   ```

   The universal APK works on every Fire TV that can run the app, so there is nothing to choose.

3. Open TailStick, accept the VPN prompt, and log in to your Headscale server.
4. In Headscale, approve the routes the node advertises. Exit node and subnet routes do nothing
   until they are approved on the server.

## Keeping up with upstream

This tree is based on upstream's `release-branch/1.106` (Tailscale 1.106.8). To move to a newer
release, merge its release branch:

```
git remote add upstream https://github.com/tailscale/tailscale-android.git
git fetch upstream
git merge upstream/release-branch/1.108
```

Then:

```
make firetv-check             # is the list of left-out features still valid?
make firetv-features-update   # if it reports a change you accept
make firetv-pgo               # re-record the optimisation profile against the new source
make firetv
```

The fork is laid out so that merges rarely conflict.

Kept apart from upstream's files:

- `android/tailstick.gradle`: application id, version suffix, signing, CPU types, shrinker rule.
- `android/src/tailstick/`: manifest additions, name, icons, TV banner, strings.
- New Kotlin files: `AlwaysOn.kt`, `AlwaysOnWatchdogWorker.kt`, `BootReceiver.kt`,
  `MemoryPressure.kt`, `TunnelHealth.kt`, `TunnelMonitor.kt`, `ui/view/AlwaysOnView.kt`, and
  their tests.
- New engine files: `libtailscale/tailstick.go`, `libtailscale/tailstickmem/`,
  `libtailscale/tailstick.pgo`, `integration/tailstickpgo/`.
- `scripts/check-tailstick-features.sh`, `scripts/tailstick-trimmed-packages.txt`,
  `scripts/tailstick-changes.sh`, `TAILSTICK_VERSION`, the three workflows and the two actions
  under `.github/actions/`.
- `integration/androidvmtest/tailstick_test.go`: the emulator checks of the always-on monitor.

Small edits inside upstream's files, which are where a conflict can still happen:

- `android/build.gradle.kts`: one line that applies `tailstick.gradle`.
- `Makefile`: one block marked "TailStick", and the `GOMOBILE_TARGET` variable.
- `IPNService.kt`, `App.kt`, `MainActivity.kt`, `AppRoutes.kt`, `SettingsView.kt`,
  `SettingsViewModel.kt`, `CustomLogin.kt`: the hooks for the always-on settings.
- `integration/androidvmtest`: the application id the emulator tests look for, and two extra
  steps at the end of the smoke test.
- `.github/dependabot.yml`, and upstream's five workflows, which are deleted. If upstream changes
  one of those, git reports a conflict; resolve it by keeping it deleted (`git rm`).

Upstream's own build targets (`make tailscale-debug`, `make release`) are not maintained here; use
`make firetv`.
