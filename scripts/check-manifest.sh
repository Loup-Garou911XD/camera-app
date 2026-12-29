#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
# Fails if a merged manifest is missing or requests network access.
set -euo pipefail

manifest="${1:?usage: check-manifest.sh <merged-manifest>}"
if [[ ! -s "$manifest" ]]; then
    echo "No manifest at: $manifest" >&2
    exit 2
fi
if grep -qF 'android.permission.INTERNET' "$manifest"; then
    echo "The merged manifest requests android.permission.INTERNET" >&2
    exit 1
fi
echo "No network permission found."
