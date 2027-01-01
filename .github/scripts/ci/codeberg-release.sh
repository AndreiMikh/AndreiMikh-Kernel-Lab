#!/usr/bin/env bash
# Publish build files as the assets of one Forgejo release.
#
# A release is the whole channel: its tag is what the manager polls
# (`manager-ci`, `manager-dev`, `latest`), its assets are the files, and its
# body is the changelog. Publishing is a snapshot, so a rebuild replaces the
# assets instead of adding a second copy of every APK.
#
# Defaults to the project's own repository (shirkneko/SukiSU on
# git.nya.shirkneko.top:20003); the CODEBERG_* names are kept for compatibility.
#
# Required:
#   CODEBERG_TOKEN        token with write:repository on CODEBERG_REPO
#   CODEBERG_TAG          release tag (manager-ci, manager-dev, v3.0.1, ...)
#   CODEBERG_ASSETS_DIR   directory whose files become the assets
#
# Optional:
#   CODEBERG_REPO         default shirkneko/SukiSU
#   CODEBERG_NAME         release title (default: the tag)
#   CODEBERG_BODY_FILE    markdown release notes
#   CODEBERG_PRERELEASE   true = keep it out of `releases/latest`
#   CODEBERG_TARGET       branch the tag is created at (default main)
#   CODEBERG_REPLACE      true = delete the previous assets first (default true)
#
# Assets are flat: Forgejo rejects a name that contains a slash, so a tree is
# published by basename. Two files with the same basename are an error rather
# than a silent overwrite. release.yml already names every file uniquely, and
# `notes.md` is the release body, not an asset.
set -euo pipefail

# The path is computed because the script is called from the workspace root and
# from a step that copies it elsewhere; the library is checked on its own, the
# same way common.sh treats its two includes.
# shellcheck disable=SC1091
. "$(dirname "$0")/codeberg.sh"

if [ -z "$(cb_token)" ]; then
  # A publish step that silently does nothing leaves a release that does not
  # exist while the run looks fine; the artifact transport warns instead,
  # because /ci still holds its files.
  echo "CODEBERG_TOKEN is not configured; cannot publish ${CODEBERG_TAG:-?}" >&2
  exit 1
fi

TAG="${CODEBERG_TAG:?CODEBERG_TAG is required}"
ASSETS="${CODEBERG_ASSETS_DIR:?CODEBERG_ASSETS_DIR is required}"
REPO="${CODEBERG_REPO:-$(cb_repo)}"
NAME="${CODEBERG_NAME:-$TAG}"
BODY_FILE="${CODEBERG_BODY_FILE:-}"
PRERELEASE="${CODEBERG_PRERELEASE:-false}"
TARGET="${CODEBERG_TARGET:-main}"
REPLACE="${CODEBERG_REPLACE:-true}"

case "$PRERELEASE" in
true | false) ;;
*)
  echo "CODEBERG_PRERELEASE must be true or false" >&2
  exit 1
  ;;
esac
case "$REPLACE" in true | false) ;; *) echo "CODEBERG_REPLACE must be true or false" >&2; exit 1 ;; esac

test -d "$ASSETS" || {
  echo "asset directory missing: ${ASSETS}" >&2
  exit 1
}

# The releases unit is off on a freshly created repository, and every release
# endpoint answers 404 until it is on.
cb_ensure_releases "$REPO" || true

id="$(cb_release_ensure "$TAG" "$NAME" "$BODY_FILE" "$PRERELEASE" "$TARGET" "$REPO")"

if [ "$REPLACE" = "true" ]; then
  cb_release_clear_assets "$id" "$REPO"
fi

# A file that carries the notes is the body, not an asset.
body_abs=""
if [ -n "$BODY_FILE" ] && [ -f "$BODY_FILE" ]; then
  body_abs="$(cd "$(dirname "$BODY_FILE")" && pwd)/$(basename "$BODY_FILE")"
fi

list="$(mktemp)"
trap 'rm -f "$list"' EXIT

cb_asset_files "$ASSETS" | while IFS="$(printf '\t')" read -r name path; do
  [ -n "$name" ] || continue
  if [ -n "$body_abs" ]; then
    case "$(cd "$(dirname "$path")" && pwd)/$(basename "$path")" in
    "$body_abs") continue ;;
    esac
  fi
  printf '%s\t%s\n' "$name" "$path"
done >"$list"

test -s "$list" || {
  echo "no files to publish in ${ASSETS}" >&2
  exit 1
}

duplicates="$(cut -f1 "$list" | sort | uniq -d)"
if [ -n "$duplicates" ]; then
  echo "release assets must have unique names; duplicated: ${duplicates}" >&2
  exit 1
fi

while IFS="$(printf '\t')" read -r name path; do
  [ -n "$name" ] || continue
  echo "uploading ${name} ($(du -h "$path" | cut -f1))"
  cb_release_upload "$id" "$path" "$REPO"
done <"$list"

# A publish that lost files would leave a release that looks complete.
published="$(cb_release_asset_names "$TAG" "$REPO" | sed '/^$/d' | sort)"
expected="$(cut -f1 "$list" | sort)"
if [ "$published" != "$expected" ]; then
  echo "release ${TAG} holds a different asset set than this build:" >&2
  diff <(printf '%s\n' "$expected") <(printf '%s\n' "$published") >&2 || true
  exit 1
fi

echo "release published: ${TAG} (${REPO}, $(printf '%s\n' "$published" | wc -l | tr -d ' ') assets)"
echo "release: $(cb_web)/${REPO}/releases/tag/${TAG}"
