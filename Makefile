# Copyright (c) 2020 Tailscale Inc & AUTHORS All rights reserved.
# Use of this source code is governed by a BSD-style
# license that can be found in the LICENSE file.

## For signed release build JKS_PASSWORD must be set to the password for the jks keystore
## and JKS_PATH must be set to the path to the jks keystore.

# The docker image to use for the build environment.  Changing this
# will force a rebuild of the docker image.  If there is an existing image
# with this name, it will be used.
#
# The convention here is tailscale-android-build-amd64-<date>
DOCKER_IMAGE := tailscale-android-build-amd64-20261106-1

# The integration test image contains the Android emulator, system image, SDK,
# build-tools, NDK, adb, and helper tools needed to run the emulator-backed Go
# integration tests. Bump this tag when docker/Dockerfile.android-integration
# or the required tool versions change, using:
# tailscale-android-integration-amd64-YYYYMMDD-N
ANDROID_INTEGRATION_DOCKER_IMAGE := tailscale-android-integration-amd64-20261118-1
export TS_USE_TOOLCHAIN=1

# If set, additional comma-separated build tags passed to the libtailscale Go
# build to control feature selection.
#
# As of 2026-04-15, we disable netmap caching on Android until we have UI
# affordances for debugging it.
GOMOBILE_BUILD_TAGS := ts_omit_cachenetmap

# Pull androidApiLevel from gradle.properties.
ANDROID_API_LEVEL := $(shell grep '^androidApiLevel=' android/gradle.properties | cut -d'=' -f2)
# Pull androidCompileSdkPackage from gradle.properties.
ANDROID_COMPILE_SDK_PACKAGE := $(shell grep '^androidCompileSdkPackage=' android/gradle.properties | cut -d'=' -f2)

ifeq ($(ANDROID_API_LEVEL),)
$(error androidApiLevel missing from android/gradle.properties)
endif

ifeq ($(ANDROID_COMPILE_SDK_PACKAGE),)
$(error androidCompileSdkPackage missing from android/gradle.properties)
endif

ANDROID_BUILD_TOOLS_VERSION := $(shell grep '^androidBuildToolsVersion=' android/gradle.properties | cut -d'=' -f2)

# GOMOBILE_TARGET is the gomobile bind -target value. The default builds
# libtailscale for all Android ABIs; `make firetv` narrows it to ARM.
GOMOBILE_TARGET ?= android

DEBUG_APK := tailscale-debug.apk
RELEASE_AAB := tailscale-release.aab
RELEASE_TV_AAB := tailscale-tv-release.aab

# Base Android versionCode for this make invocation. The value is minutes since
# the Unix epoch, times 10; the final digit is reserved for the platform
# (0 = phone/tablet, 1 = Android TV). An explicitly supplied value wins so the
# outer builder can keep phone and TV on the same base.
ifndef VERSION_CODE_BASE
VERSION_CODE_BASE := $(shell echo $$(( $$(date +%s) / 60 * 10 )))
endif
export VERSION_CODE_BASE

# Define output filenames.
LIBTAILSCALE_AAR := android/libs/libtailscale.aar
UNSTRIPPED_AAR := android/libs/libtailscale_unstripped.aar
ARM64_SO_PATH := jni/arm64-v8a/libgojni.so

# Compute an absolute path for the unstripped AAR.
ABS_UNSTRIPPED_AAR := $(shell pwd)/$(UNSTRIPPED_AAR)

# Android SDK & Tools settings.
ifeq ($(shell uname),Linux)
    ANDROID_TOOLS_URL := "https://dl.google.com/android/repository/commandlinetools-linux-9477386_latest.zip"
    ANDROID_TOOLS_SUM := "bd1aa17c7ef10066949c88dc6c9c8d536be27f992a1f3b5a584f9bd2ba5646a0  commandlinetools-linux-9477386_latest.zip"
else
    ANDROID_TOOLS_URL := "https://dl.google.com/android/repository/commandlinetools-mac-9477386_latest.zip"
    ANDROID_TOOLS_SUM := "2072ffce4f54cdc0e6d2074d2f381e7e579b7d63e915c220b96a7db95b2900ee  commandlinetools-mac-9477386_latest.zip"
endif
ANDROID_SDK_PACKAGES := 'platforms;android-$(ANDROID_API_LEVEL)' '$(ANDROID_COMPILE_SDK_PACKAGE)' 'extras;android;m2repository' 'ndk;23.1.7779620' 'platform-tools' 'build-tools;$(ANDROID_BUILD_TOOLS_VERSION)'

# Attempt to find an ANDROID_SDK_ROOT / ANDROID_HOME based either from
# preexisting environment or common locations.
export ANDROID_SDK_ROOT ?= $(shell find $$ANDROID_SDK_ROOT $$ANDROID_HOME $$HOME/Library/Android/sdk $$HOME/Android/Sdk $$HOME/AppData/Local/Android/Sdk /usr/lib/android-sdk -maxdepth 1 -type d 2>/dev/null | head -n 1)
ifeq ($(ANDROID_SDK_ROOT),)
    ifeq ($(shell uname),Linux)
        export ANDROID_SDK_ROOT := $(HOME)/Android/Sdk
    else ifeq ($(shell uname),Darwin)
        export ANDROID_SDK_ROOT := $(HOME)/Library/Android/sdk
    else ifneq ($(WINDIR),)
        export ANDROID_SDK_ROOT := $(HOME)/AppData/Local/Android/sdk
    else
        export ANDROID_SDK_ROOT := $(PWD)/android-sdk
    endif
endif
export ANDROID_HOME ?= $(ANDROID_SDK_ROOT)

# Auto-select an NDK from ANDROID_HOME (choose highest version available)
NDK_ROOT ?= $(shell ls -1d $(ANDROID_HOME)/ndk/* 2>/dev/null | sort -V | tail -n 1)

HOST_OS := $(shell uname | tr A-Z a-z)
ifeq ($(HOST_OS),linux)
    STRIP_TOOL := $(NDK_ROOT)/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-objcopy
else ifeq ($(HOST_OS),darwin)
    STRIP_TOOL := $(NDK_ROOT)/toolchains/llvm/prebuilt/darwin-x86_64/bin/llvm-objcopy
endif

$(info Using ANDROID_HOME: $(ANDROID_HOME))
$(info Using NDK_ROOT: $(NDK_ROOT))
$(info Using STRIP_TOOL: $(STRIP_TOOL))

# Attempt to find Android Studio for Linux configuration, which does not have a
# predetermined location.
ANDROID_STUDIO_ROOT ?= $(shell find ~/android-studio /usr/local/android-studio /opt/android-studio /Applications/Android\ Studio.app $(PROGRAMFILES)/Android/Android\ Studio -type d -maxdepth 1 2>/dev/null | head -n 1)

# Set JAVA_HOME to the Android Studio bundled JDK.
export JAVA_HOME ?= $(shell find "$(ANDROID_STUDIO_ROOT)/jbr" "$(ANDROID_STUDIO_ROOT)/jre" "$(ANDROID_STUDIO_ROOT)/Contents/jbr/Contents/Home" "$(ANDROID_STUDIO_ROOT)/Contents/jre/Contents/Home" -maxdepth 1 -type d 2>/dev/null | head -n 1)
ifeq ($(JAVA_HOME),)
    unexport JAVA_HOME
else
    export PATH := $(JAVA_HOME)/bin:$(PATH)
endif

AVD_BASE_IMAGE := 'system-images;android-$(ANDROID_API_LEVEL);google_apis;'
export HOST_ARCH := $(shell uname -m)
ifeq ($(HOST_ARCH),aarch64)
    AVD_IMAGE := "$(AVD_BASE_IMAGE)arm64-v8a"
else ifeq ($(HOST_ARCH),arm64)
    AVD_IMAGE := "$(AVD_BASE_IMAGE)arm64-v8a"
else
    AVD_IMAGE := "$(AVD_BASE_IMAGE)x86_64"
endif
AVD ?= tailscale-$(HOST_ARCH)
export AVD_IMAGE
export AVD

# Use our toolchain or the one that is specified, do not perform dynamic toolchain switching.
GOTOOLCHAIN := local
export GOTOOLCHAIN

TOOLCHAINDIR ?=
export TOOLCHAINDIR

GOBIN := $(PWD)/android/build/go/bin
export GOBIN

export PATH := $(PWD)/tool:$(GOBIN):$(ANDROID_HOME)/cmdline-tools/latest/bin:$(ANDROID_HOME)/platform-tools:$(PATH)
export GOROOT := # Unset

# ------------------------------------------------------------------------------
# Android Build Targets
# ------------------------------------------------------------------------------


.PHONY: debug-unstripped
debug-unstripped: build-unstripped-aar
	@echo "Listing contents of $(ABS_UNSTRIPPED_AAR):"
	unzip -l $(ABS_UNSTRIPPED_AAR)

.PHONY: apk
apk: $(DEBUG_APK)

# ------------------------------------------------------------------------------
# TailStick (see README-firetv.md). Everything the fork adds to this Makefile is in this block,
# except the GOMOBILE_TARGET variable above.
# ------------------------------------------------------------------------------

# CPU types TailStick is built for. Every Fire TV device is ARM. The emulator smoke test overrides
# both to build for x86_64.
TAILSTICK_ABIS ?= armeabi-v7a arm64-v8a
TAILSTICK_GOMOBILE_TARGET ?= android/arm,android/arm64

# Engine features left out of the build. Each is either a server-side role an Android app cannot
# take on (BIRD, tap, TPM, relay server, app connectors, serve, ACME) or tooling that has no
# Android front end (self-update, doctor, packet capture, web client, debug helpers). Leaving them
# out makes the native library smaller, so it loads faster and maps less memory. The engine's own
# feature system guarantees the rest keeps working without them; do not add anything the app calls
# (Taildrop, Taildrive, tailnet lock, exit nodes, subnet routes, port mapping).
# `make firetv-check` guards this list.
FIRETV_OMIT := ace acme appconnectors bird cachenetmap capture clientupdate conn25 debugeventbus \
	debugportmapper doctor linkspeed listenrawdisco outboundproxy portlist relayserver sdnotify \
	serve syslog tap tpm tundevstats wakeonlan webclient
FIRETV_BUILD_TAGS := $(addprefix ts_omit_,$(FIRETV_OMIT))

# CPU profile used for profile-guided optimisation of the engine. It is recorded from the tunnel
# workload in integration/tailstickpgo (`make firetv-pgo`) and lets the compiler optimise the code
# that carries traffic. Set TAILSTICK_PGO= to build without it.
TAILSTICK_PGO ?= $(CURDIR)/libtailscale/tailstick.pgo
TAILSTICK_GOFLAGS := $(if $(wildcard $(TAILSTICK_PGO)),-pgo=$(TAILSTICK_PGO))

# Gradle tasks to run before the APKs are assembled. CI empties this when a change touches no
# Kotlin, so the unit tests are not repeated for nothing.
TAILSTICK_GRADLE_CHECKS ?= test

TAILSTICK_APK_DIR := android/build/outputs/apk/tailstick/release
tailstick_empty :=
tailstick_space := $(tailstick_empty) $(tailstick_empty)
tailstick_comma := ,
TAILSTICK_ABI_LIST := $(subst $(tailstick_space),$(tailstick_comma),$(strip $(TAILSTICK_ABIS)))

# tailscale.version names this repository's HEAD commit, and the app's version label is built from
# it. Upstream's rule only rebuilds the file on a branch switch, so after a commit it kept naming
# the previous one. Rebuild it whenever HEAD is not the commit it names.
ifneq ($(shell grep -qs "\"$$(git rev-parse HEAD 2>/dev/null)\"" tailscale.version && echo current),current)
.PHONY: tailscale.version
endif

# Sideloadable, release-optimised APKs for Fire TV / Android TV: one per CPU type plus one that
# carries them all, and the engine's debug symbols. Signs with the keystore named in
# android/local.properties, or with the debug key if there is none (see README-firetv.md).
.PHONY: firetv
firetv: firetv-check ## Build the TailStick APKs
	@# The engine goes to Gradle as built, and Gradle strips its debug symbols when it packages the
	@# APK. Upstream's `libtailscale` target is not used here: it strips one CPU type by hand, fails
	@# without an arm64 library, and on a repeat build hands Gradle the engine of the build before.
	GOFLAGS="$(strip $(GOFLAGS) $(TAILSTICK_GOFLAGS))" $(MAKE) build-unstripped-aar GOMOBILE_TARGET=$(TAILSTICK_GOMOBILE_TARGET) GOMOBILE_BUILD_TAGS="$(FIRETV_BUILD_TAGS)"
	cp $(UNSTRIPPED_AAR) $(LIBTAILSCALE_AAR)
	(cd android && ./gradlew $(TAILSTICK_GRADLE_CHECKS) assembleRelease -PabiSplits -Ptailstick.abis=$(TAILSTICK_ABI_LIST))
	install -C $(TAILSTICK_APK_DIR)/android-tailstick-universal-release.apk tailstick.apk
	for abi in $(TAILSTICK_ABIS); do \
		install -C $(TAILSTICK_APK_DIR)/android-tailstick-$$abi-release.apk tailstick-$$abi.apk || exit 1; \
	done
	$(MAKE) firetv-symbols

# Debug symbols for the engine, per CPU type. A native crash report (tombstone) from a device can
# only be decoded with the symbols of the exact build that crashed, so keep this file next to each
# APK you install. Upstream's `debug-symbols` target keeps them for one CPU type only.
.PHONY: firetv-symbols
firetv-symbols: ## Write tailstick-symbols.zip from the engine that was last built
	rm -rf android/build/tailstick-symbols tailstick-symbols.zip
	for abi in $(TAILSTICK_ABIS); do \
		mkdir -p android/build/tailstick-symbols/$$abi && \
		unzip -p $(ABS_UNSTRIPPED_AAR) jni/$$abi/libgojni.so > android/build/tailstick-symbols/$$abi/libgojni.so && \
		$(STRIP_TOOL) --only-keep-debug android/build/tailstick-symbols/$$abi/libgojni.so android/build/tailstick-symbols/$$abi/libgojni.so.debug && \
		rm android/build/tailstick-symbols/$$abi/libgojni.so || exit 1; \
	done
	(cd android/build/tailstick-symbols && zip -qr $(CURDIR)/tailstick-symbols.zip .)

# Re-records the profile. Do this after merging a new upstream release: a profile recorded from
# older source still works, but matches less of the code each time. The workload runs on this
# machine, not on a device. The ciphers run in assembly here as they do on a device (WireGuard has
# its own for 32-bit ARM), so the profile is about the Go code around them, which is the part the
# compiler can improve.
.PHONY: firetv-pgo
firetv-pgo: ## Re-record the profile used for profile-guided optimisation
	mkdir -p android/build
	./tool/go test -tags "$$(./build-tags.sh)" -run=NONE -bench=Tunnel -benchtime=30s \
		-cpuprofile=$(CURDIR)/libtailscale/tailstick.pgo -o android/build/tailstickpgo.test ./integration/tailstickpgo

.PHONY: firetv-check
firetv-check: ## Check the list of left-out engine features against the engine source
	./scripts/check-tailstick-features.sh $(FIRETV_OMIT)

.PHONY: firetv-features-update
firetv-features-update: ## Regenerate the list of packages the build must keep out
	./scripts/check-tailstick-features.sh --update $(FIRETV_OMIT)

.PHONY: tailscale-debug
tailscale-debug: $(DEBUG_APK)

$(DEBUG_APK): libtailscale debug-symbols version gradle-dependencies build-unstripped-aar
	(cd android && ./gradlew test assembleDebug)
	install -C android/build/outputs/apk/debug/android-debug.apk $@

# Builds the release AAB and signs it (phone/tablet/chromeOS variant)
.PHONY: release
release: jarsign-env $(RELEASE_AAB)
	@jarsigner -sigalg SHA256withRSA -digestalg SHA-256 -keystore $(JKS_PATH) -storepass $(JKS_PASSWORD) $(RELEASE_AAB) tailscale

# Builds the release AAB and signs it (androidTV variant)
.PHONY: release-tv
release-tv: jarsign-env $(RELEASE_TV_AAB)
	@jarsigner -sigalg SHA256withRSA -digestalg SHA-256 -keystore $(JKS_PATH) -storepass $(JKS_PASSWORD) $(RELEASE_TV_AAB) tailscale

# gradle-dependencies groups together the android sources and libtailscale needed to assemble tests/debug/release builds.
.PHONY: gradle-dependencies
gradle-dependencies: $(shell find android -type f -not -path "android/build/*" -not -path "android/libs/*" -not -path '*/.*') $(LIBTAILSCALE_AAR) tailscale.version

$(RELEASE_AAB): version gradle-dependencies
	@echo "Building release AAB"
	(cd android && ./gradlew test bundleRelease -PVERSION_CODE_BASE=$(VERSION_CODE_BASE))
	install -C ./android/build/outputs/bundle/release/android-release.aab $@

# PLATFORM=tv signals to Gradle that we should build for AndroidTV. Gradle
# reserves the last digit of VERSION_CODE_BASE for the platform, so phone/tablet
# builds use ...0 and TV builds use ...1.
$(RELEASE_TV_AAB): version gradle-dependencies
	@echo "Building TV release AAB"
	(cd android && ./gradlew test bundleRelease -PVERSION_CODE_BASE=$(VERSION_CODE_BASE) -PPLATFORM=tv)
	install -C ./android/build/outputs/bundle/release/android-release.aab $@

tailscale-test.apk: version gradle-dependencies
	(cd android && ./gradlew assembleDebugAndroidTest)
	install -C ./android/build/outputs/apk/androidTest/debug/android-debug-androidTest.apk $@

# Command that (re)generates tailscale.version from the current git HEAD and
# go.mod state. VERSION_LONG's trailing -g<hash> is this repo's HEAD, so this
# must be re-run after any commit that should be reflected in the version (see
# tag_release / bumposs).
MKVERSION := ./tool/go run tailscale.com/cmd/mkversion

tailscale.version: go.mod go.sum go.toolchain.rev $(wildcard .git/HEAD)
	@bash -c "$(MKVERSION) > tailscale.version"

.PHONY: version
version: tailscale.version
	@cat tailscale.version

# ------------------------------------------------------------------------------
# Go Build Targets (Unstripped AAR, Debug Symbols, Stripped SO, Packaging)
# ------------------------------------------------------------------------------

android/libs:
	mkdir -p android/libs

$(GOBIN):
	mkdir -p $(GOBIN)

$(GOBIN)/gomobile: $(GOBIN)/gobind go.mod go.sum go.toolchain.rev | $(GOBIN)
	./tool/go install golang.org/x/mobile/cmd/gomobile

$(GOBIN)/gobind: go.mod go.sum go.toolchain.rev
	./tool/go install golang.org/x/mobile/cmd/gobind

.PHONY: build-unstripped-aar
build-unstripped-aar: tailscale.version $(GOBIN)/gomobile
	@echo "Running gomobile bind to generate unstripped AAR..."
	@echo "Output file: $(ABS_UNSTRIPPED_AAR)"
	mkdir -p $(dir $(ABS_UNSTRIPPED_AAR))
	rm -f $(ABS_UNSTRIPPED_AAR)
	# The -linkmode=external -extldflags=-Wl,-z,max-page-size=16384 is specific to NDK 23
	# to support 16kb page sizes.  Your mileage may vary with other NDK versions.
	$(GOBIN)/gomobile bind -target $(GOMOBILE_TARGET) -androidapi 26 \
		-tags "$$(./build-tags.sh) $(GOMOBILE_BUILD_TAGS)" \
		-ldflags "-linkmode=external -extldflags=-Wl,-z,max-page-size=16384 $$(./version-ldflags.sh)" \
		-o $(ABS_UNSTRIPPED_AAR) ./libtailscale || { echo "gomobile bind failed"; exit 1; }
	@if [ ! -f $(ABS_UNSTRIPPED_AAR) ]; then \
	    echo "Error: $(ABS_UNSTRIPPED_AAR) was not created"; exit 1; \
	fi
	@echo "Generated unstripped AAR: $(ABS_UNSTRIPPED_AAR)"

$(UNSTRIPPED_AAR): build-unstripped-aar

libgojni.so.unstripped: $(UNSTRIPPED_AAR)
	@echo "Extracting libgojni.so from unstripped AAR..."
	@if unzip -p $(ABS_UNSTRIPPED_AAR) jni/arm64-v8a/libgojni.so > libgojni.so.unstripped; then \
	    echo "Found arm64-v8a libgojni.so"; \
	elif unzip -p $(ABS_UNSTRIPPED_AAR) jni/armeabi-v7a/libgojni.so > libgojni.so.unstripped; then \
	    echo "Found armeabi-v7a libgojni.so"; \
	else \
	    echo "Neither jni/arm64-v8a/libgojni.so nor jni/armeabi-v7a/libgojni.so was found."; \
	    echo "Listing contents of $(ABS_UNSTRIPPED_AAR):"; \
	    unzip -l $(ABS_UNSTRIPPED_AAR); exit 1; \
	fi

libgojni.so.debug: libgojni.so.unstripped
	@echo "Extracting debug symbols from libgojni.so..."
	$(STRIP_TOOL) --only-keep-debug libgojni.so.unstripped libgojni.so.debug

libgojni.so.stripped: libgojni.so.unstripped
	@echo "Stripping debug symbols from libgojni.so..."
	$(STRIP_TOOL) --strip-debug libgojni.so.unstripped libgojni.so.stripped

$(LIBTAILSCALE_AAR): libgojni.so.stripped $(UNSTRIPPED_AAR)
	@echo "Repackaging AAR with stripped libgojni.so..."
	rm -rf temp_aar
	mkdir temp_aar
	unzip $(ABS_UNSTRIPPED_AAR) -d temp_aar
	cp libgojni.so.stripped temp_aar/$(ARM64_SO_PATH)
	(cd temp_aar && zip -r ../$(LIBTAILSCALE_AAR) .)
	rm -rf temp_aar

.PHONY: libtailscale
libtailscale: $(LIBTAILSCALE_AAR) ## Build the stripped libtailscale AAR

.PHONY: debug-symbols
debug-symbols: libgojni.so.debug

# ------------------------------------------------------------------------------
# Utility Targets
# ------------------------------------------------------------------------------

.PHONY: env
env:
	@echo "PATH=$(PATH)"
	@echo "ANDROID_SDK_ROOT=$(ANDROID_SDK_ROOT)"
	@echo "ANDROID_HOME=$(ANDROID_HOME)"
	@echo "ANDROID_STUDIO_ROOT=$(ANDROID_STUDIO_ROOT)"
	@echo "JAVA_HOME=$(JAVA_HOME)"
	@echo "TOOLCHAINDIR=$(TOOLCHAINDIR)"
	@echo "AVD_IMAGE=$(AVD_IMAGE)"

# Ensure that JKS_PATH and JKS_PASSWORD are set before we attempt a build
# that requires signing.
.PHONY: jarsign-env
jarsign-env:
ifeq ($(JKS_PATH),)
	$(error JKS_PATH is not set.  export JKS_PATH=/path/to/tailscale.jks)
endif
ifeq ($(JKS_PASSWORD),)
	$(error JKS_PASSWORD is not set.  export JKS_PASSWORD=passwordForTailscale.jks)
endif
ifeq ($(wildcard $(JKS_PATH)),)
	$(error JKS_PATH does not point to a file)
endif
	@echo "keystore path set to $(JKS_PATH)"

.PHONY: androidpath
androidpath:
	@echo "export ANDROID_HOME=$(ANDROID_HOME)"
	@echo "export ANDROID_SDK_ROOT=$(ANDROID_SDK_ROOT)"
	@echo 'export PATH=$(ANDROID_HOME)/cmdline-tools/latest/bin:$(ANDROID_HOME)/platform-tools:$$PATH'

.PHONY: tag_release
tag_release: tailscale.version ## Tag the current commit with the current version
	source tailscale.version && git tag -a "$${VERSION_LONG}" -m "OSS and Version updated to $${VERSION_LONG}"

.PHONY: bumposs ## Bump to the latest oss and update the versions.
bumposs: update-oss tailscale.version
	source tailscale.version && git commit -sm "android: bump OSS" -m "OSS and Version updated to $${VERSION_LONG}" -m "skip-issuebot" go.toolchain.rev go.mod go.sum
	@# Regenerate tailscale.version so VERSION_LONG's -g<hash> points at the
	@# bump commit we just created, not its parent.
	$(MKVERSION) > tailscale.version
	source tailscale.version && git tag -a "$${VERSION_LONG}" -m "OSS and Version updated to $${VERSION_LONG}"

.PHONY: update-oss ## Update the tailscale.com go module
update-oss:
	curl -f https://raw.githubusercontent.com/tailscale/tailscale/refs/heads/main/go.toolchain.rev > go.toolchain.rev.new
	mv go.toolchain.rev.new go.toolchain.rev
# Resolve main to a commit ourselves rather than asking the Go module
# proxy for tailscale.com@main, because the proxy caches branch
# resolution and often returns a stale commit. With an explicit commit
# the proxy fetches it on demand, so both tailscale.com and all of its
# dependencies come from the proxy rather than slow direct git clones.
# If the proxy fails for some reason, fall back to fetching just
# tailscale.com directly while still using the proxy for everything else.
	REV=$$(git ls-remote https://github.com/tailscale/tailscale.git refs/heads/main | cut -f1) && \
		test -n "$$REV" && \
		echo "Updating tailscale.com to $$REV" && \
		(./tool/go get tailscale.com@$$REV || \
			GONOPROXY=tailscale.com ./tool/go get tailscale.com@$$REV)
	./tool/go mod tidy -compat=1.24

# Get the commandline tools package, this provides (among other things) the sdkmanager binary.
$(ANDROID_HOME)/cmdline-tools/latest/bin/sdkmanager:
	mkdir -p $(ANDROID_HOME)/tmp
	mkdir -p $(ANDROID_HOME)/cmdline-tools
	(cd $(ANDROID_HOME)/tmp && \
		curl --silent -O -L $(ANDROID_TOOLS_URL) && \
		echo $(ANDROID_TOOLS_SUM) | shasum -c - && \
		unzip $(shell basename $(ANDROID_TOOLS_URL)))
	mv $(ANDROID_HOME)/tmp/cmdline-tools $(ANDROID_HOME)/cmdline-tools/latest
	rm -rf $(ANDROID_HOME)/tmp

.PHONY: androidsdk
androidsdk: $(ANDROID_HOME)/cmdline-tools/latest/bin/sdkmanager ## Install the set of Android SDK packages we need.
	yes | $(ANDROID_HOME)/cmdline-tools/latest/bin/sdkmanager --licenses > /dev/null
	$(ANDROID_HOME)/cmdline-tools/latest/bin/sdkmanager --update
	$(ANDROID_HOME)/cmdline-tools/latest/bin/sdkmanager $(ANDROID_SDK_PACKAGES)

# Normally in make you would simply take a dependency on the task that provides
# the binaries, however users may have a decision to make as to whether they
# want to install an SDK or use the one from an Android Studio installation.
.PHONY: checkandroidsdk
checkandroidsdk: ## Check that Android SDK is installed
	@$(ANDROID_HOME)/cmdline-tools/latest/bin/sdkmanager --list_installed | grep -q 'ndk' || (\
		echo -e "\n\tERROR: Android SDK not installed.\n\
		\tANDROID_HOME=$(ANDROID_HOME)\n\
		\tANDROID_SDK_ROOT=$(ANDROID_SDK_ROOT)\n\n\
		See README.md for instructions on how to install the prerequisites.\n"; exit 1)

.PHONY: go-test                                                                                                                                                                                                 
  go-test: ## Run the Go tests (excludes packages requiring Android NDK)                                                                                                                                                                                     
	./tool/go test $$(./tool/go list ./... | grep -v '^github.com/tailscale/tailscale-android/libtailscale$$')    

.PHONY: test
test: gradle-dependencies ## Run the Android tests
	(cd android && ./gradlew test)

.PHONY: release-lint
release-lint: gradle-dependencies ## Run release lint checks
	(cd android && ./gradlew --no-daemon lintVitalRelease)

.PHONY: fmt
fmt: gradle-dependencies ## Format the Android code
	(cd android && ./gradlew ktfmtFormat)

.PHONY: fmt-check
fmt-check: gradle-dependencies ## Check the Android code is formatted
	(cd android && ./gradlew ktfmtCheck)

.PHONY: emulator
emulator: ## Start an android emulator instance
	@echo "Checking installed SDK packages..."
	@if ! $(ANDROID_HOME)/cmdline-tools/latest/bin/sdkmanager --list_installed | grep -q "$(AVD_IMAGE)"; then \
		echo "$(AVD_IMAGE) not found, installing..."; \
		$(ANDROID_HOME)/cmdline-tools/latest/bin/sdkmanager "$(AVD_IMAGE)"; \
	fi
	@echo "Checking if AVD exists..."
	@if ! $(ANDROID_HOME)/cmdline-tools/latest/bin/avdmanager list avd | grep -q "$(AVD)"; then \
		echo "AVD $(AVD) not found, creating..."; \
		$(ANDROID_HOME)/cmdline-tools/latest/bin/avdmanager create avd -n "$(AVD)" -k "$(AVD_IMAGE)"; \
	fi
	@echo "Starting emulator..."
	@$(ANDROID_HOME)/emulator/emulator -avd "$(AVD)" -logcat-output /dev/stdout -netdelay none -netspeed full

.PHONY: install
install: $(DEBUG_APK) ## Install the debug APK on a connected device
	adb install -r $<

.PHONY: run
run: install ## Run the debug APK on a connected device
	adb shell am start -n com.tailscale.ipn/com.tailscale.ipn.MainActivity

.PHONY: docker-build-image
docker-build-image: ## Builds the docker image for the android build environment if it does not exist
	@echo "Checking if docker image $(DOCKER_IMAGE) already exists..."
	@if ! docker images $(DOCKER_IMAGE) -q | grep -q . ; then \
		echo "Image does not exist. Building..."; \
		docker build -f docker/DockerFile.amd64-build -t $(DOCKER_IMAGE) .; \
	fi

.PHONY: docker-build-android-integration-image
docker-build-android-integration-image: ## Build the Docker image used to run Android integration tests
	@echo "Checking if docker image $(ANDROID_INTEGRATION_DOCKER_IMAGE) already exists..."
	@if ! docker images $(ANDROID_INTEGRATION_DOCKER_IMAGE) -q | grep -q . ; then \
		echo "Image does not exist. Building..."; \
		docker build -f docker/Dockerfile.android-integration -t $(ANDROID_INTEGRATION_DOCKER_IMAGE) .; \
	fi

# DOCKER_ANDROID_DIR is bind-mounted as /root/.android inside the container
# so the Gradle-generated debug keystore (and anything else under ~/.android)
# persists across docker runs. Without this, every docker-based debug build
# gets a fresh debug.keystore and a different signing cert, so `adb install -r`
# can't update a prior install. Mount target is /root/.android because the
# JVM's user.home resolves to /root for the container's root user, regardless
# of the Dockerfile's HOME=/build env.
DOCKER_ANDROID_DIR := $(CURDIR)/.android-docker
DOCKER_ANDROID_INTEGRATION_DIR := $(CURDIR)/.android-integration-docker
DOCKER_GRADLE_DIR := $(CURDIR)/.gradle-docker
DOCKER_GO_CACHE_DIR := $(CURDIR)/.cache-docker
ANDROID_INTEGRATION_ARTIFACTS_DIR := integration-artifacts
ANDROID_TEST_SUMMARY := android-test-summary.md

.PHONY: docker-android-dir
docker-android-dir:
	@mkdir -p $(DOCKER_ANDROID_DIR) $(DOCKER_GRADLE_DIR) $(DOCKER_GO_CACHE_DIR)

.PHONY: docker-android-integration-dir
docker-android-integration-dir:
	@mkdir -p $(DOCKER_ANDROID_INTEGRATION_DIR) $(DOCKER_GO_CACHE_DIR) $(ANDROID_INTEGRATION_ARTIFACTS_DIR)

DOCKER_RUN_VOLS := -v $(CURDIR):/build/tailscale-android -v $(DOCKER_ANDROID_DIR):/root/.android -v $(DOCKER_GRADLE_DIR):/build/.gradle -v $(DOCKER_GO_CACHE_DIR):/build/.cache --env GOPATH=/build/.cache/go --env GOMODCACHE=/build/.cache/go/pkg/mod

.PHONY: docker-run-build
docker-run-build: clean jarsign-env docker-build-image docker-android-dir ## Runs the docker image for the android build environment and builds release
	@docker run --rm $(DOCKER_RUN_VOLS) --env JKS_PASSWORD=$(JKS_PASSWORD) --env JKS_PATH=$(JKS_PATH) --env VERSION_CODE_BASE=$(VERSION_CODE_BASE) $(DOCKER_IMAGE)

.PHONY: docker-tailscale-debug
docker-tailscale-debug: docker-build-image docker-android-dir ## Build tailscale-debug.apk inside the docker env (stable signer across runs)
	@docker run --rm $(DOCKER_RUN_VOLS) $(DOCKER_IMAGE) make tailscale-debug

define run-androidvmtest
	@rm -f $(ANDROID_TEST_SUMMARY)
	@docker run --rm --device /dev/kvm \
		-v $(CURDIR):/workspace \
		-v $(DOCKER_ANDROID_INTEGRATION_DIR):/root/.android \
		-v $(DOCKER_GO_CACHE_DIR):/root/.cache \
		--env GOPATH=/root/.cache/go \
		--env GOMODCACHE=/root/.cache/go/pkg/mod \
		--env GITHUB_ACTIONS \
		--env GITHUB_REPOSITORY \
		--env GITHUB_STEP_SUMMARY=/workspace/$(ANDROID_TEST_SUMMARY) \
		--env TS_TESTWRAPPER_RESULTS_SUMMARY \
		-w /workspace \
		$(ANDROID_INTEGRATION_DOCKER_IMAGE) \
		/usr/local/bin/run-android-integration-test /workspace/$(DEBUG_APK) -artifacts -outputdir=/workspace/$(ANDROID_INTEGRATION_ARTIFACTS_DIR) $(1)
endef

.PHONY: android-integration-test
android-integration-test: docker-tailscale-debug android-integration-test-run ## Build APK and run adb-backed Android integration tests in Docker

.PHONY: android-integration-test-run
android-integration-test-run: docker-build-android-integration-image docker-android-integration-dir ## Run adb-backed Android integration tests in Docker using existing APK
	$(call run-androidvmtest,-run '^TestAndroid' -skip '^TestAndroidSmoke$$')

.PHONY: android-smoke-test
android-smoke-test: docker-tailscale-debug android-smoke-test-run ## Build APK and run the Android UI smoke test in Docker

.PHONY: android-smoke-test-run
android-smoke-test-run: docker-build-android-integration-image docker-android-integration-dir ## Run the Android UI smoke test in Docker using existing APK
	$(call run-androidvmtest,-run '^TestAndroidSmoke$$')

.PHONY: docker-remove-build-image
docker-remove-build-image: ## Removes the current docker build image
	docker rmi --force $(DOCKER_IMAGE)

.PHONY: docker-all ## Makes a fresh docker environment, builds docker and cleans up. For CI.
docker-all: docker-build-image docker-run-build $(DOCKER_IMAGE)

.PHONY: docker-shell
docker-shell: docker-build-image docker-android-dir ## Builds a docker image with the android build env and opens a shell
	docker run --rm $(DOCKER_RUN_VOLS) -it $(DOCKER_IMAGE) /bin/bash

.PHONY: docker-remove-shell-image
docker-remove-shell-image: ## Removes all docker shell image
	@echo "docker-remove-shell-image retained for backward compatibility, but is a no-op; docker-shell now uses build image"

.PHONY: clean
clean: ## Remove build artifacts. Does not purge docker build envs. Use dockerRemoveEnv for that.
	@echo "Cleaning up old build artifacts"
	-rm -rf android/build $(DEBUG_APK) $(RELEASE_AAB) $(RELEASE_TV_AAB) $(LIBTAILSCALE_AAR) android/libs *.apk *.aab
	@echo "Cleaning cached toolchain"
	-rm -rf $(HOME)/.cache/tailscale-go{,.extracted}
	-pkill -f gradle
	-rm tailscale.version

.PHONY: help
help: ## Show this help
	@echo "\nSpecify a command. The choices are:\n"
	@grep -hE '^[0-9a-zA-Z_-]+:.*?## .*$$' ${MAKEFILE_LIST} | awk 'BEGIN {FS = ":.*?## "}; {printf "  \033[0;36m%-20s\033[m %s\n", $$1, $$2}'
	@echo ""

.DEFAULT_GOAL := help
