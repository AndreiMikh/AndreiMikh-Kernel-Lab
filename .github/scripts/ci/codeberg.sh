#!/usr/bin/env bash
# Codeberg (Forgejo) release API helpers.
#
# Everything the CI publishes is a release asset now. A release is one
# snapshot, its tag names the channel, and `/releases/latest` answers the
# stable channel without a manifest of our own: Codeberg's API already returns
# the same JSON the manager parses for GitHub.
#
# Environment:
#   CODEBERG_TOKEN           token with write:repository on the release repo
#   CODEBERG_API             default https://codeberg.org/api/v1
#   CODEBERG_WEB             default https://codeberg.org
#   CODEBERG_REPO            published releases (default zako_nya/SukiSU)
#   CODEBERG_ARTIFACT_REPO   run transport (default zako_nya/SukiSU-CI)
#   CODEBERG_ARTIFACT_TOKEN  token for the transport repo, falls back to
#                            CODEBERG_TOKEN
#
# The token never reaches a command line or a log: curl reads it from a 0600
# config file (`-K`), the helpers switch xtrace off before they touch it, and
# a workflow step that runs with `set -x` therefore cannot print it.
#
# JSON is read and written with python3 (baked into the CI image next to
# curl), so the helpers do not depend on jq being installed.

# cb_token -> the publication token
cb_token() {
	printf '%s\n' "${CODEBERG_TOKEN:-}"
}

# cb_artifact_token -> the token that can write to the transport repository
cb_artifact_token() {
	printf '%s\n' "${CODEBERG_ARTIFACT_TOKEN:-${CODEBERG_TOKEN:-}}"
}

# cb_api -> the API root, without a trailing slash
cb_api() {
	local api="${CODEBERG_API:-https://codeberg.org/api/v1}"
	printf '%s\n' "${api%/}"
}

# cb_web -> the public host, without a trailing slash
cb_web() {
	local web="${CODEBERG_WEB:-https://codeberg.org}"
	printf '%s\n' "${web%/}"
}

# cb_repo -> the repository that holds published builds
cb_repo() {
	printf '%s\n' "${CODEBERG_REPO:-zako_nya/SukiSU}"
}

# cb_artifact_repo -> the repository that carries artifacts between jobs
cb_artifact_repo() {
	printf '%s\n' "${CODEBERG_ARTIFACT_REPO:-zako_nya/SukiSU-CI}"
}

# cb_use_artifact_token
#   Points later requests at the transport repository's token. The assignment
#   happens behind `set +x` so a traced step cannot print the value.
cb_use_artifact_token() {
	case $- in
	*x*) set +x ;;
	esac
	CB_REQUEST_TOKEN="$(cb_artifact_token)"
}

# cb_use_publish_token
#   Points later requests back at the publication token.
cb_use_publish_token() {
	case $- in
	*x*) set +x ;;
	esac
	CB_REQUEST_TOKEN="$(cb_token)"
}

# cb_json MODE ARG...
#   The one JSON entry point: reads a response file, builds a payload or
#   percent-encodes a string. One small script instead of jq keeps the
#   dependency list at what the image already has (python3).
cb_json() {
	python3 - "$@" <<'PY'
import json
import sys
import urllib.parse

mode = sys.argv[1]


def load(path):
    with open(path, "r", encoding="utf-8") as handle:
        return json.load(handle)


if mode == "id":
    print(load(sys.argv[2]).get("id") or "")
elif mode == "size":
    print(load(sys.argv[2]).get("size") or 0)
elif mode == "assets":
    # "<id>\t<name>", the pair cb_release_clear_assets walks.
    for asset in load(sys.argv[2]).get("assets") or []:
        print("%s\t%s" % (asset.get("id"), asset.get("name")))
elif mode == "asset-names":
    for asset in load(sys.argv[2]).get("assets") or []:
        print(asset.get("name") or "")
elif mode == "tags":
    for release in load(sys.argv[2]):
        print(release.get("tag_name") or "")
elif mode == "encode":
    print(urllib.parse.quote(sys.argv[2], safe=""))
elif mode == "create-payload":
    # tag name body target prerelease
    print(json.dumps({
        "tag_name": sys.argv[2],
        "name": sys.argv[3],
        "body": sys.argv[4],
        "target_commitish": sys.argv[5],
        "prerelease": sys.argv[6] == "true",
        "draft": False,
    }))
elif mode == "update-payload":
    # name body prerelease
    print(json.dumps({
        "name": sys.argv[2],
        "body": sys.argv[3],
        "prerelease": sys.argv[4] == "true",
    }))
else:
    sys.exit("cb_json: unknown mode %s" % mode)
PY
}

# cb_urlencode TEXT -> percent-encoded, safe for a path segment or query value
cb_urlencode() {
	cb_json encode "$1"
}

# cb_request METHOD URL OUTFILE [CURL ARGS...] -> HTTP status on stdout
#   Sends one authenticated request and stores the body in OUTFILE. A missing
#   token sends the request anonymously, which is what the read paths want.
cb_request() {
	local method="$1" url="$2" out="$3"
	shift 3
	local token trace=0 conf status
	token="${CB_REQUEST_TOKEN:-$(cb_token)}"

	# The token is written to a config file below; with xtrace on, the shell
	# would echo that line with the value expanded.
	case $- in
	*x*)
		trace=1
		set +x
		;;
	esac

	conf="$(mktemp)"
	(
		umask 077
		{
			printf 'silent\nshow-error\n'
			if [ -n "$token" ]; then
				printf 'header = "Authorization: token %s"\n' "$token"
			fi
		} >"$conf"
	)
	status="$(curl -K "$conf" --connect-timeout 15 \
		--max-time "${CODEBERG_TIMEOUT:-600}" \
		--retry 3 --retry-all-errors --retry-delay 2 \
		-o "$out" -w '%{http_code}' -X "$method" "$@" "$url")" || status="000"
	rm -f "$conf"

	[ "$trace" = 1 ] && set -x
	printf '%s\n' "$status"
}

# cb_ensure_releases [REPO]
#   Enables the repository's Releases unit. Codeberg creates repos with it
#   off, and a disabled unit answers 404 on every /releases endpoint -- which
#   reads like a missing repository instead of a disabled feature.
cb_ensure_releases() {
	local repo="${1:-$(cb_repo)}"
	local tmp status
	tmp="$(mktemp)"
	status="$(cb_request PATCH "$(cb_api)/repos/${repo}" "$tmp" \
		-H 'Content-Type: application/json' -d '{"has_releases":true}')" || true
	rm -f "$tmp"
	if [ "$status" != "200" ]; then
		echo "codeberg: cannot enable releases on ${repo} (HTTP ${status})" >&2
		return 1
	fi
}

# cb_release_id TAG [REPO] -> release id, empty when the tag has no release
cb_release_id() {
	local tag="$1" repo="${2:-$(cb_repo)}"
	local tmp status id
	tmp="$(mktemp)"
	status="$(cb_request GET \
		"$(cb_api)/repos/${repo}/releases/tags/$(cb_urlencode "$tag")" "$tmp")" || true
	id=""
	if [ "$status" = "200" ]; then
		id="$(cb_json id "$tmp" 2>/dev/null || true)"
	fi
	rm -f "$tmp"
	printf '%s\n' "$id"
}

# cb_release_create TAG NAME BODY_FILE PRERELEASE TARGET [REPO] -> release id
#   BODY_FILE may be empty. A tag that already has a release answers 409 and
#   yields an empty id: the caller then re-reads it, which also covers two jobs
#   creating the same run release at once.
cb_release_create() {
	local tag="$1" name="$2" body_file="$3" prerelease="$4" target="$5"
	local repo="${6:-$(cb_repo)}"
	local tmp status id payload body=""
	[ -n "$body_file" ] && [ -f "$body_file" ] && body="$(cat "$body_file")"
	payload="$(cb_json create-payload "$tag" "$name" "$body" "$target" "$prerelease")"
	tmp="$(mktemp)"
	status="$(cb_request POST "$(cb_api)/repos/${repo}/releases" "$tmp" \
		-H 'Content-Type: application/json' -d "$payload")" || true
	id=""
	case "$status" in
	201)
		id="$(cb_json id "$tmp" 2>/dev/null || true)"
		;;
	409)
		echo "codeberg: release ${tag} already exists" >&2
		;;
	*)
		echo "codeberg: cannot create release ${tag} (HTTP ${status}): $(head -c 300 "$tmp")" >&2
		;;
	esac
	rm -f "$tmp"
	printf '%s\n' "$id"
}

# cb_release_update ID NAME BODY_FILE PRERELEASE [REPO]
#   Rewrites the title, notes and prerelease flag of an existing release. The
#   tag stays where it is: a rolling channel is a name the manager polls, not a
#   pointer at the commit that built it.
cb_release_update() {
	local id="$1" name="$2" body_file="$3" prerelease="$4"
	local repo="${5:-$(cb_repo)}"
	local tmp status payload body=""
	[ -n "$body_file" ] && [ -f "$body_file" ] && body="$(cat "$body_file")"
	payload="$(cb_json update-payload "$name" "$body" "$prerelease")"
	tmp="$(mktemp)"
	status="$(cb_request PATCH "$(cb_api)/repos/${repo}/releases/${id}" "$tmp" \
		-H 'Content-Type: application/json' -d "$payload")" || true
	rm -f "$tmp"
	if [ "$status" != "200" ]; then
		echo "codeberg: cannot update release ${id} (HTTP ${status})" >&2
		return 1
	fi
}

# cb_release_assets ID [REPO] -> "<asset id>\t<name>" per line
cb_release_assets() {
	local id="$1" repo="${2:-$(cb_repo)}"
	local tmp status
	tmp="$(mktemp)"
	status="$(cb_request GET "$(cb_api)/repos/${repo}/releases/${id}" "$tmp")" || true
	if [ "$status" = "200" ]; then
		cb_json assets "$tmp" 2>/dev/null || true
	fi
	rm -f "$tmp"
}

# cb_release_asset_names TAG [REPO] -> one asset name per line
cb_release_asset_names() {
	local tag="$1" repo="${2:-$(cb_repo)}"
	local tmp status
	tmp="$(mktemp)"
	status="$(cb_request GET \
		"$(cb_api)/repos/${repo}/releases/tags/$(cb_urlencode "$tag")" "$tmp")" || true
	if [ "$status" != "200" ]; then
		echo "codeberg: cannot list assets of ${tag} (HTTP ${status})" >&2
		rm -f "$tmp"
		return 1
	fi
	cb_json asset-names "$tmp" 2>/dev/null || true
	rm -f "$tmp"
}

# cb_release_clear_assets ID [REPO]
#   Deletes every asset of the release. A release is a snapshot, so a rebuild
#   replaces its files instead of piling next to the previous build's.
cb_release_clear_assets() {
	local id="$1" repo="${2:-$(cb_repo)}"
	local assets asset_id name
	assets="$(cb_release_assets "$id" "$repo")"
	[ -n "$assets" ] || return 0
	while IFS="$(printf '\t')" read -r asset_id name; do
		[ -n "$asset_id" ] || continue
		cb_release_delete_asset "$id" "$asset_id" "$repo" || return 1
	done <<EOF
${assets}
EOF
}

# cb_release_delete_asset ID ASSET_ID [REPO]
cb_release_delete_asset() {
	local id="$1" asset_id="$2" repo="${3:-$(cb_repo)}"
	local tmp status
	tmp="$(mktemp)"
	status="$(cb_request DELETE \
		"$(cb_api)/repos/${repo}/releases/${id}/assets/${asset_id}" "$tmp")" || true
	rm -f "$tmp"
	case "$status" in
	204 | 404) return 0 ;;
	*)
		echo "codeberg: cannot delete asset ${asset_id} (HTTP ${status})" >&2
		return 1
		;;
	esac
}

# cb_release_drop_asset ID NAME [REPO]
#   Deletes the asset called NAME if the release has one. Re-uploading the same
#   name is the normal path for a job that runs twice, and the API would
#   otherwise answer 409.
cb_release_drop_asset() {
	local id="$1" name="$2" repo="${3:-$(cb_repo)}"
	local asset_id
	asset_id="$(cb_release_assets "$id" "$repo" |
		awk -F"$(printf '\t')" -v want="$name" '$2 == want { print $1; exit }')"
	[ -n "$asset_id" ] || return 0
	cb_release_delete_asset "$id" "$asset_id" "$repo"
}

# cb_release_upload ID FILE [REPO]
cb_release_upload() {
	local id="$1" file="$2" repo="${3:-$(cb_repo)}"
	local name size tmp status got
	name="$(basename "$file")"
	size="$(wc -c <"$file" | tr -d ' ')"
	tmp="$(mktemp)"
	status="$(cb_request POST \
		"$(cb_api)/repos/${repo}/releases/${id}/assets?name=$(cb_urlencode "$name")" \
		"$tmp" -F "attachment=@${file}")" || true
	if [ "$status" != "201" ]; then
		echo "codeberg: cannot upload ${name} (HTTP ${status}): $(head -c 300 "$tmp")" >&2
		rm -f "$tmp"
		return 1
	fi
	got="$(cb_json size "$tmp" 2>/dev/null || echo 0)"
	rm -f "$tmp"
	# A truncated upload would otherwise look like a successful publish.
	if [ "$got" != "$size" ]; then
		echo "codeberg: ${name} uploaded ${got} of ${size} bytes" >&2
		return 1
	fi
}

# cb_release_tags [REPO] -> one release tag per line
cb_release_tags() {
	local repo="${1:-$(cb_repo)}"
	local tmp status
	tmp="$(mktemp)"
	status="$(cb_request GET "$(cb_api)/repos/${repo}/releases?limit=200" "$tmp")" || true
	if [ "$status" = "200" ]; then
		cb_json tags "$tmp" 2>/dev/null || true
	fi
	rm -f "$tmp"
}

# cb_release_delete TAG [REPO]
#   Drops the release and the tag it created. The tag is deleted separately:
#   Forgejo keeps it when the release goes, and a leftover tag would make the
#   next create answer 409 instead of publishing.
cb_release_delete() {
	local tag="$1" repo="${2:-$(cb_repo)}"
	local id tmp status
	id="$(cb_release_id "$tag" "$repo")"
	if [ -n "$id" ]; then
		tmp="$(mktemp)"
		status="$(cb_request DELETE "$(cb_api)/repos/${repo}/releases/${id}" "$tmp")" || true
		rm -f "$tmp"
		case "$status" in
		204 | 404) ;;
		*)
			echo "codeberg: cannot delete release ${tag} (HTTP ${status})" >&2
			return 1
			;;
		esac
	fi
	tmp="$(mktemp)"
	status="$(cb_request DELETE \
		"$(cb_api)/repos/${repo}/tags/$(cb_urlencode "$tag")" "$tmp")" || true
	rm -f "$tmp"
	case "$status" in
	204 | 404) return 0 ;;
	*)
		echo "codeberg: cannot delete tag ${tag} (HTTP ${status})" >&2
		return 1
		;;
	esac
}

# cb_release_ensure TAG NAME BODY_FILE PRERELEASE TARGET [REPO] -> release id
cb_release_ensure() {
	local tag="$1" name="$2" body_file="$3" prerelease="$4" target="$5"
	local repo="${6:-$(cb_repo)}"
	local id
	id="$(cb_release_id "$tag" "$repo")"
	if [ -z "$id" ]; then
		id="$(cb_release_create "$tag" "$name" "$body_file" "$prerelease" "$target" "$repo")"
		# Lost the create race with another job: the release exists now.
		[ -n "$id" ] || id="$(cb_release_id "$tag" "$repo")"
	fi
	[ -n "$id" ] || {
		echo "codeberg: release ${tag} is neither readable nor creatable" >&2
		return 1
	}
	cb_release_update "$id" "$name" "$body_file" "$prerelease" "$repo" || return 1
	printf '%s\n' "$id"
}

# cb_asset_url TAG NAME [REPO] -> the public download URL of one asset
cb_asset_url() {
	local tag="$1" name="$2" repo="${3:-$(cb_repo)}"
	printf '%s/%s/releases/download/%s/%s\n' \
		"$(cb_web)" "$repo" "$(cb_urlencode "$tag")" "$(cb_urlencode "$name")"
}

# cb_asset_files DIR -> "<asset name>\t<path>" per line
#   Release assets have no directories, so a tree is flattened by basename.
cb_asset_files() {
	local dir="$1" file
	find "$dir" -type f ! -name manifest.json | sort | while IFS= read -r file; do
		printf '%s\t%s\n' "$(basename "$file")" "$file"
	done
}
