#!/bin/sh
#
# Copyright (c) Tailscale Inc & AUTHORS
# SPDX-License-Identifier: BSD-3-Clause
#
# tailstick-changes.sh works out which checks a change needs, so that a change to one part of the
# project does not re-run the checks of the parts it cannot affect. The CI workflows use it to
# decide which jobs and steps to run, and it is equally useful before a commit.
#
# Usage:
#   scripts/tailstick-changes.sh              what the working tree changes relative to origin/main
#   scripts/tailstick-changes.sh BASE         what the working tree changes relative to BASE
#   scripts/tailstick-changes.sh BASE HEAD    what the commits from BASE to HEAD change
#
# It prints one line per group of checks, "<group>=true" or "<group>=false":
#
#   headers  licence header check
#   go       go mod tidy, the left-out feature guard, Go tests
#   build    the engine and the APKs
#   kotlin   Kotlin unit tests and the format check
#   smoke    the emulator test
#
# The changed files and what each one triggers go to standard error. A file that matches no rule
# triggers everything, and so does a BASE that cannot be found, because running too much is the
# safe mistake.

set -eu

groups="headers go build kotlin smoke"
all() { for g in $groups; do eval "$g=true"; done; }
for g in $groups; do eval "$g=false"; done

report() {
	for g in $groups; do eval "echo $g=\$$g"; done
}

base=${1-origin/main}
head=${2-}

if [ -z "$base" ] || ! git rev-parse --verify --quiet "$base^{commit}" >/dev/null; then
	echo "No usable base commit ('$base'): running everything." >&2
	all
	report
	exit 0
fi

if [ -n "$head" ]; then
	if ! files=$(git diff --name-only --no-renames "$base...$head"); then
		echo "Cannot compare '$base' with '$head': running everything." >&2
		all
		report
		exit 0
	fi
else
	files=$(git diff --name-only --no-renames "$base"; git ls-files --others --exclude-standard)
fi

mark() {
	file=$1
	shift
	echo "  $file -> ${*:-nothing}" >&2
	for g in "$@"; do eval "$g=true"; done
}

echo "Changed files and the checks they need:" >&2
for f in $files; do
	case $f in
	# This script and the action that runs it decide everything else.
	scripts/tailstick-changes.sh | .github/actions/changes/*)
		mark "$f" $groups ;;

	# Text, release files and settings that no check reads.
	*.md | dist/* | docs/* | metadata/* | LICENSE* | PATENTS | .gitignore | .github/dependabot.yml)
		mark "$f" ;;

	# Workflows: a change to one re-runs what that one runs.
	.github/workflows/tailstick.yml)
		mark "$f" headers go build kotlin ;;
	.github/workflows/tailstick-smoke.yml)
		mark "$f" smoke ;;
	.github/workflows/tailstick-release.yml)
		mark "$f" ;; # Only runs for a release tag.
	.github/actions/android-sdk/*)
		mark "$f" build kotlin smoke ;;

	# The emulator test and its container.
	integration/androidvmtest/*.go)
		mark "$f" headers go smoke ;;
	integration/androidvmtest/* | docker/* | scripts/run-android-integration-test-docker.sh | scripts/docker-build-apt-get.sh)
		mark "$f" smoke ;;

	# The app. Its unit tests are not in the APK, so they do not need the emulator.
	android/src/test/*)
		mark "$f" headers build kotlin ;;
	android/*.kt | android/*.java)
		mark "$f" headers build kotlin smoke ;;
	android/*)
		mark "$f" build kotlin smoke ;;

	# The engine and what it is built from.
	libtailscale/*.go)
		mark "$f" headers go build smoke ;;
	libtailscale/*.pgo)
		mark "$f" build smoke ;; # The optimisation profile only changes how the engine is compiled.
	libtailscale/* | go.mod | go.sum | go.toolchain.* | tool/* | build-tags.sh | version-ldflags.sh)
		mark "$f" go build smoke ;;
	TAILSTICK_VERSION)
		mark "$f" build ;;
	Makefile)
		mark "$f" go build kotlin smoke ;;

	# The other checks' own files.
	scripts/check_license_headers.sh)
		mark "$f" headers ;;
	scripts/check-tailstick-features.sh | scripts/tailstick-trimmed-packages.txt)
		mark "$f" go ;;
	*.go)
		mark "$f" headers go ;;

	*)
		mark "$f" $groups ;;
	esac
done

report
