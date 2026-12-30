#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
# Installs the Android SDK tools and accepts the SDK licences. Gradle then downloads the platform and
# build tools that the project asks for, so their versions are set in one place only.
set -euo pipefail

archive=commandlinetools-linux-17093898_latest.zip
checksum=004febf4fc1c08a429c3a8bb9811ce5b48c69652

if [ ! -x "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" ]; then
  work=$(mktemp -d)
  trap 'rm -rf "$work"' EXIT
  curl -fsSL --retry 3 "https://dl.google.com/android/repository/$archive" -o "$work/tools.zip"
  echo "$checksum  $work/tools.zip" | sha1sum --check --quiet
  unzip -q "$work/tools.zip" -d "$work"
  mkdir -p "$ANDROID_HOME/cmdline-tools"
  mv "$work/cmdline-tools" "$ANDROID_HOME/cmdline-tools/latest"
fi

# "yes" is stopped by a closed pipe once every licence is answered, which is not an error.
(yes || true) | sdkmanager --licenses > /dev/null
sdkmanager platform-tools > /dev/null
