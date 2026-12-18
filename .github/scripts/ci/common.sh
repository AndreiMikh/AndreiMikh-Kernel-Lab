#!/usr/bin/env bash
# Shared helpers for the self-hosted Forgejo runner.
#
# The workflows were originally written for github.com hosted runners and used
# marketplace actions for checkout, toolchain setup and artifact passing. This
# runner has no access to github.com, so every one of those actions is replaced
# with a plain script. Artifacts are exchanged through a host directory that the
# runner mounts into each job container (see CI_ARTIFACT_ROOT), because the
# runner has no artifact service of its own in this setup.

set -eu
# The job shell differs per image (bash on the hosted-like images, dash in
# the ddk-min container), so only enable pipefail where it exists.
if [ -n "${BASH_VERSION:-}" ]; then
	set -o pipefail
fi

CI_REMOTE="${CI_REMOTE:-https://git.nya.shirkneko.top:20003}"
CI_ARTIFACT_ROOT="${CI_ARTIFACT_ROOT:-/ci/runs/${GITHUB_RUN_ID:-local}}"
# Codeberg carries artifacts between runners. /ci only exists on the host that
# wrote the file, and the Forgejo artifact API is the slow endpoint, so every
# artifact is also published as the asset of one release per run
# (`run-<run_id>`): one zip per artifact, a download is a plain release URL,
# and pruning a run is deleting its release.
#
# The files live in their own repository (CODEBERG_ARTIFACT_REPO) so the
# repository the manager reads only holds published builds. Releases are what
# Codeberg expects binaries in -- branch commits were what got the CNB
# repositories removed.
CI_ARTIFACT_TAG_PREFIX="${CI_ARTIFACT_TAG_PREFIX:-run-}"
# Codeberg asks projects that go past ~1.5 GiB of attachments to file a
# resource request first, and an artifact release of a full build is ~120 MiB,
# so only the newest few runs are kept.
CI_ARTIFACT_KEEP_RUNS="${CI_ARTIFACT_KEEP_RUNS:-2}"

# The Codeberg helpers live in codeberg.sh. Prefer the directory this file
# lives in (BASH_SOURCE), then the workspace, so sourcing works from any cwd and
# from a step script that was written to a temp path.
CI_SCRIPTS_DIR=""
if [ -n "${BASH_VERSION:-}" ]; then
	eval 'CI_SCRIPTS_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" 2>/dev/null && pwd)"'
fi
if [ -n "$CI_SCRIPTS_DIR" ] && [ -f "${CI_SCRIPTS_DIR}/codeberg.sh" ]; then
	# shellcheck disable=SC1091  # computed path; the library is checked on its own
	. "${CI_SCRIPTS_DIR}/codeberg.sh"
elif [ -f "${GITHUB_WORKSPACE:-.}/.github/scripts/ci/codeberg.sh" ]; then
	CI_SCRIPTS_DIR="${GITHUB_WORKSPACE:-.}/.github/scripts/ci"
	# shellcheck disable=SC1091
	. "${CI_SCRIPTS_DIR}/codeberg.sh"
else
	echo "common.sh: codeberg.sh not found next to the script or in \$GITHUB_WORKSPACE" >&2
	exit 1
fi

# ci_provide_node
#   act runs JS actions with `node` from the container PATH, and it would
#   otherwise clone every `uses:` action from data.forgejo.org. Both are
#   pre-seeded in the shared /ci volume, so a job needs no network.
#
#   Appends to $GITHUB_PATH, so it has to run before the step that uses
#   `uses:`; a later step in the same job still picks it up.
#
#   Checkout is not here on purpose: a job must clone before it can read this
#   file. The runner host provides /ci/tools/bin/ci-checkout instead, seeded by
#   scripts/host/seed-ci-tools.sh.
ci_provide_node() {
	local found="" dir action

	for dir in /opt/acttoolcache/node/*/x64/bin /ci/tools/node/bin; do
		if [ -x "$dir/node" ]; then
			echo "$dir" >>"$GITHUB_PATH"
			found=1
			break
		fi
	done
	[ -n "$found" ] || {
		echo "node not found (tool cache and /ci/tools/node)" >&2
		return 1
	}

	mkdir -p "$GITHUB_WORKSPACE/.ci-actions"
	for action in upload-artifact download-artifact; do
		rm -rf "$GITHUB_WORKSPACE/.ci-actions/$action"
		cp -a "/ci/tools/actions/$action" "$GITHUB_WORKSPACE/.ci-actions/$action"
	done
}

# ci_artifact_path NAME -> absolute directory for one artifact
ci_artifact_path() {
	printf '%s/%s\n' "$CI_ARTIFACT_ROOT" "$1"
}

# ci_artifact_manifest DIR
#   Writes the file list consumed by the LAN peer downloader.
ci_artifact_manifest() {
	local dir="$1"
	local files escaped first
	files="$(cd "$dir" && find . -type f ! -name manifest.json | sed 's#^\./##' | sort)"
	{
		printf '{"files":['
		first=1
		printf '%s\n' "$files" | while IFS= read -r file; do
			[ -n "$file" ] || continue
			if [ "$first" = 1 ]; then
				first=0
			else
				printf ','
			fi
			escaped="$(printf '%s' "$file" | sed 's/\\/\\\\/g; s/"/\\"/g')"
			printf '"%s"' "$escaped"
		done
		printf ']}'
	} > "$dir/manifest.json"
}

# ci_artifact_put NAME PATH...
#   Copies files or directories into the artifact directory. Missing sources are
#   an error: a silent skip would hide a broken build.
ci_artifact_put() {
	local name="$1"
	shift
	local dest
	dest="$(ci_artifact_path "$name")"
	mkdir -p "$dest"
	local src
	for src in "$@"; do
		if [ ! -e "$src" ]; then
			echo "artifact source missing: $src" >&2
			return 1
		fi
		# Match upload-artifact: a directory contributes its contents, not
		# the directory itself.
		if [ -d "$src" ]; then
			cp -a "$src"/. "$dest"/
		else
			cp -a "$src" "$dest"/
		fi
	done
	ci_artifact_manifest "$dest"
	echo "stored artifact ${name} in ${dest}"
	ci_artifact_remote_put "$name" "$dest"
}

# ci_artifact_zip_dir DIR OUT
#   Packs DIR's contents (not DIR itself) into OUT. `zip` is missing from the
#   ddk-min image where the kernel modules are built; python3 is present in
#   both images, and the stdlib does the same job with no extra dependency.
ci_artifact_zip_dir() {
	python3 - "$1" "$2" <<'PY'
import os
import sys
import zipfile

root, out = sys.argv[1], sys.argv[2]
with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as archive:
    for base, _dirs, files in os.walk(root):
        for name in files:
            path = os.path.join(base, name)
            archive.write(path, os.path.relpath(path, root))
PY
}

# ci_artifact_remote_tag [RUN_ID]
#   One release per run, named after the run id so the age of a release is
#   visible without reading it and pruning a run is deleting one tag.
ci_artifact_remote_tag() {
	printf '%s%s\n' "$CI_ARTIFACT_TAG_PREFIX" "${1:-${GITHUB_RUN_ID:-local}}"
}

# ci_artifact_remote_enabled
#   Write access to the transport repository. CODEBERG_ARTIFACT_TOKEN wins so
#   the archives can use their own account; the publication token is the
#   fallback.
ci_artifact_remote_enabled() {
	[ -n "$(cb_artifact_token)" ]
}

# ci_artifact_remote_release
#   The id of this run's release, created on first use. The id is cached under
#   the run directory: every producer job uploads one artifact, and each of them
#   would otherwise create-or-fetch the same release.
ci_artifact_remote_release() {
	local cache="${CI_ARTIFACT_ROOT}/.codeberg-release" id
	if [ -s "$cache" ]; then
		cat "$cache"
		return 0
	fi
	cb_use_artifact_token
	# Best effort: a fresh transport repository is created with the Releases
	# unit off, and the create below would answer 404 until it is on.
	cb_ensure_releases "$(cb_artifact_repo)" || true
	id="$(cb_release_ensure "$(ci_artifact_remote_tag)" \
		"run ${GITHUB_RUN_ID:-local}" "" true main "$(cb_artifact_repo)")" || return 1
	printf '%s\n' "$id" >"$cache"
	printf '%s\n' "$id"
}

# ci_artifact_remote_put NAME DIR
#   Publishes DIR as `<name>.zip` on this run's release. A missing token or a
#   Codeberg outage only warns: this host still has the /ci copy, and the
#   workflows fall back to the Forgejo artifact API.
#
#   One zip per artifact instead of a file per asset: a job uploads one request
#   instead of dozens, and the archive keeps the directory layout the flat
#   release assets cannot.
ci_artifact_remote_put() {
	local name="$1" dir="$2" repo work zip id
	if ! ci_artifact_remote_enabled; then
		echo "artifact ${name}: no Codeberg token, keeping it on /ci only" >&2
		return 0
	fi
	repo="$(cb_artifact_repo)"
	work="$(mktemp -d)"
	zip="${work}/${name}.zip"
	# The build image has `zip`, but the ddk-min kernel image does not -- and
	# that is where the LKM artifacts are produced. python3 is in both.
	if ! ci_artifact_zip_dir "$dir" "$zip"; then
		echo "artifact ${name}: cannot pack ${dir} with python3 zipfile" >&2
		rm -rf "$work" 2>/dev/null || true
		return 0
	fi
	if ! id="$(ci_artifact_remote_release)"; then
		echo "artifact ${name}: no release for this run on Codeberg" >&2
		rm -rf "$work" 2>/dev/null || true
		return 0
	fi
	if cb_release_drop_asset "$id" "${name}.zip" "$repo" &&
		cb_release_upload "$id" "$zip" "$repo"; then
		echo "artifact ${name} archived on Codeberg (${repo} $(ci_artifact_remote_tag)/${name}.zip)"
		ci_artifact_remote_prune_once
	else
		echo "artifact ${name}: Codeberg upload failed, keeping the /ci copy only" >&2
	fi
	rm -rf "$work" 2>/dev/null || true
	return 0
}

# ci_artifact_remote_prune
#   Deletes the releases of every run older than the newest
#   CI_ARTIFACT_KEEP_RUNS. The run id in the tag decides the order. The run
#   doing the pruning is never a candidate: a run can be far down the id order
#   while still uploading, and deleting its release mid-run would strand the
#   files the other jobs are about to publish.
ci_artifact_remote_prune() {
	local repo keep current ids drops id
	repo="$(cb_artifact_repo)"
	keep="${CI_ARTIFACT_KEEP_RUNS:-2}"
	case "$keep" in
	'' | *[!0-9]*) keep=2 ;;
	esac
	[ "$keep" -gt 0 ] || return 0
	cb_use_artifact_token
	current="${GITHUB_RUN_ID:-local}"
	ids="$(cb_release_tags "$repo" |
		sed -n "s/^${CI_ARTIFACT_TAG_PREFIX}//p" |
		grep '^[0-9][0-9]*$' |
		sort -nr -u)" || true
	[ -n "$ids" ] || return 0
	drops="$(printf '%s\n' "$ids" | tail -n +$((keep + 1)) | grep -vx "$current")" || true
	for id in $drops; do
		echo "codeberg: pruning artifact release $(ci_artifact_remote_tag "$id") (keeping ${keep} runs)" >&2
		cb_release_delete "$(ci_artifact_remote_tag "$id")" "$repo" || true
	done
	return 0
}

# ci_artifact_remote_prune_once
#   ci_artifact_remote_prune, at most once per run per runner: every producer
#   job archives, and each of them would otherwise list the repository's
#   releases again. /ci is per host, so this is per host as well, and
#   concurrent prunes only target the same aged releases (deletion is
#   idempotent).
ci_artifact_remote_prune_once() {
	local marker="${CI_ARTIFACT_ROOT}/.codeberg-prune.done"
	if ! mkdir "$marker" 2>/dev/null; then
		return 0
	fi
	ci_artifact_remote_prune || true
}

# ci_artifact_names RUN_ID
#   One artifact name per line: everything the run's Codeberg release holds,
#   merged with this host's /ci tree. Both are needed -- a producer that could
#   not reach Codeberg leaves its artifact only on its own host, and a consumer
#   on another host only sees the Codeberg copy. Only /ci entries with a
#   manifest.json count, which excludes the `manager-ci/<sha>` tree. The Forgejo
#   API is the last resort.
ci_artifact_names() {
	local run_id="${1:-${GITHUB_RUN_ID:-0}}" names="" local_dir entry remote
	if ci_artifact_remote_enabled; then
		cb_use_artifact_token
		# A failed listing must not quietly degrade to this host's /ci: that
		# is exactly how an artifact produced on the other runner disappears
		# from the release without a single error in the log.
		if remote="$(cb_release_asset_names "$(ci_artifact_remote_tag "$run_id")" "$(cb_artifact_repo)" 2>&1)"; then
			names="$(printf '%s\n' "$remote" |
				sed -n 's/\.zip$//p' | sed '/^$/d' | sort -u)"
		else
			echo "ci_artifact_names: ${remote}" >&2
			return 1
		fi
	fi
	local_dir="/ci/runs/${run_id}"
	if [ -d "$local_dir" ]; then
		for entry in "$local_dir"/*/; do
			[ -f "${entry%/}/manifest.json" ] || continue
			names="$(printf '%s\n%s\n' "$names" "$(basename "$entry")" |
				sed '/^$/d' | sort -u)"
		done
	fi
	if [ -n "$names" ]; then
		printf '%s\n' "$names"
		return 0
	fi

	local token="${TOKEN:-${GITHUB_TOKEN:-}}"
	[ -n "$token" ] || return 1
	local site="${CI_ARTIFACT_BASE:-https://git.nya.shirkneko.top:20003}"
	local api="${site}/api/v1/repos/${GITHUB_REPOSITORY}"
	local json
	if ! curl -fsS --max-time 4 "${site}/api/v1/version" >/dev/null 2>&1; then
		site="${FORGEJO_PUBLIC_URL:-https://git.nya.shirkneko.top:20003}"
		api="${site}/api/v1/repos/${GITHUB_REPOSITORY}"
	fi
	json="$(curl -fsS --max-time 30 -H "Authorization: token ${token}" \
		"${api}/actions/artifacts?limit=100")" || return 1
	printf '%s' "$json" | jq -r --argjson rid "${run_id:-0}" \
		'.[] | select(.expired == false) | select($rid == 0 or .run_id == $rid) | .name' |
		sort -u
}

# ci_download_artifact NAME DEST [RUN_ID]
#   Fetch one artifact into DEST, cheapest source first: this host's /ci copy,
#   the EasyTier peer, the run's Codeberg release (works across hosts *and*
#   runs), then the Forgejo artifact API.
ci_download_artifact() {
	local name="$1"
	local dest="$2"
	local run_id="${3:-${GITHUB_RUN_ID:-0}}"
	mkdir -p "$dest"

	local local_root="/ci/runs/${run_id}/${name}"
	if [ -d "$local_root" ]; then
		cp -a "$local_root"/. "$dest"/
		echo "artifact ${name} copied from ${local_root}"
		return 0
	fi

	# Runner-to-runner transfer over the LAN. Each runner serves /ci/runs on
	# port 18080 (scripts/host/artifact-server.sh).
	local peers="${CI_ARTIFACT_PEERS:-192.168.11.2 192.168.11.3}"
	local host manifest files file ok
	manifest="$(mktemp)"
	for host in $peers; do
		if ! curl -fsS --max-time 3 -o "$manifest" \
			"http://${host}:18080/${run_id}/${name}/manifest.json"; then
			continue
		fi
		# tr strips CR: a manifest written or edited on Windows would otherwise
		# yield "file\r" and every download URL built from it would 404.
		files="$(jq -r '.files[]' "$manifest" | tr -d '\r')"
		[ -n "$files" ] || continue
		ok=1
		for file in $files; do
			case "$file" in
			'' | */* | ..*)
				echo "artifact ${name}: refusing unsafe file name ${file}" >&2
				ok=0
				break
				;;
			esac
			mkdir -p "$(dirname "${dest}/${file}")"
			if ! curl -fL --retry 3 --progress-bar \
				"http://${host}:18080/${run_id}/${name}/${file}" \
				-o "${dest}/${file}"; then
				ok=0
				break
			fi
		done
		if [ "$ok" = 1 ]; then
			rm -f "$manifest"
			echo "artifact ${name} copied from EasyTier peer ${host}"
			return 0
		fi
	done
	rm -f "$manifest"

	# Codeberg: the path that works across hosts and across runs. The artifact
	# was uploaded as one zip named after the artifact, so this is a single
	# anonymous download and unzip -- and the archive keeps the directory layout
	# the peer transfer cannot.
	if ci_artifact_remote_enabled; then
		local tag url zip
		tag="$(ci_artifact_remote_tag "$run_id")"
		url="$(cb_asset_url "$tag" "${name}.zip" "$(cb_artifact_repo)")"
		zip="$(mktemp)"
		if curl -fL --retry 3 --retry-all-errors --retry-delay 2 \
			--connect-timeout 10 --max-time 1800 --progress-bar \
			-o "$zip" "$url" 2>/dev/null; then
			mkdir -p "$dest"
			# python3 -m zipfile is the counterpart of ci_artifact_zip_dir:
			# ddk-min has no `unzip` either.
			if python3 -m zipfile -e "$zip" "$dest" 2>/dev/null; then
				rm -f "$zip"
				echo "artifact ${name} downloaded from Codeberg (${tag}/${name}.zip)"
				return 0
			fi
			echo "artifact ${name}: ${zip} is not a readable archive" >&2
		fi
		rm -f "$zip"
	fi

	local token="${TOKEN:-${GITHUB_TOKEN:-}}"
	[ -n "$token" ] || {
		echo "artifact ${name}: missing GITHUB_TOKEN for API download" >&2
		return 1
	}
	# Artifact traffic goes over EasyTier when the runner can reach the mesh;
	# fall back to the public endpoint for hosts outside it.
	local site="${CI_ARTIFACT_BASE:-https://git.nya.shirkneko.top:20003}"
	local api="${site}/api/v1/repos/${GITHUB_REPOSITORY}"
	local json
	if ! curl -fsS --max-time 4 "${site}/api/v1/version" >/dev/null 2>&1; then
		site="${FORGEJO_PUBLIC_URL:-https://git.nya.shirkneko.top:20003}"
		api="${site}/api/v1/repos/${GITHUB_REPOSITORY}"
	fi
	json="$(curl -fsS --max-time 30 -H "Authorization: token ${token}" \
		"${api}/actions/artifacts?name=${name}&limit=100")"
	local id
	id="$(printf '%s' "$json" | jq -r --argjson rid "${run_id:-0}" \
		'[.[] | select(.expired == false) | select($rid == 0 or .run_id == $rid)] | sort_by(.id) | last | .id // empty')"
	[ -n "$id" ] || {
		echo "artifact ${name} not found for run ${run_id}" >&2
		return 1
	}
	# Build the zip URL on the same base: archive_download_url points at the
	# public host and would bypass EasyTier.
	local url="${api}/actions/artifacts/${id}/zip"
	local zip
	zip="$(mktemp)"
	curl -fL --retry 5 --retry-all-errors --progress-bar \
		-H "Authorization: token ${token}" -o "$zip" "$url"
	unzip -q -o "$zip" -d "$dest"
	rm -f "$zip"
	echo "artifact ${name} downloaded"
}

# ci_download_all_artifacts DEST [RUN_ID]
#   One directory per artifact. The names come from ci_artifact_names, so they are
#   visible across hosts and across runs even though nothing is uploaded to
#   Forgejo any more.
ci_download_all_artifacts() {
	local dest="$1"
	local run_id="${2:-${GITHUB_RUN_ID:-0}}"
	local names name
	names="$(ci_artifact_names "$run_id")" || return 1
	[ -n "$names" ] || {
		echo "no artifacts found for run ${run_id}" >&2
		return 1
	}
	mkdir -p "$dest"
	# Not `printf | while`: that runs the loop in a subshell and a failed
	# download would be swallowed, producing a release with missing files.
	while IFS= read -r name; do
		[ -n "$name" ] || continue
		ci_download_artifact "$name" "$dest/$name" "$run_id" || return 1
	done < <(printf '%s\n' "$names")
}

# ci_summary_artifacts NAME...
#   Job Summary: one row per artifact with its download URL. The artifact lives
#   on this run's Codeberg release as `<name>.zip`, so a link resolves as soon
#   as the producer published it; nothing is copied back to Forgejo.
ci_summary_artifacts() {
	local summary="${FORGEJO_STEP_SUMMARY:-${GITHUB_STEP_SUMMARY:-}}"
	[ -n "$summary" ] || return 0
	local base="" name dir size
	if ci_artifact_remote_enabled; then
		base="$(cb_web)/$(cb_artifact_repo)/releases/download/$(ci_artifact_remote_tag)"
	fi
	{
		echo "## 构建产物"
		echo
		if [ -n "$base" ]; then
			echo "| Artifact | 大小 | 下载 |"
			echo "| --- | --- | --- |"
			for name in "$@"; do
				dir="${CI_ARTIFACT_ROOT}/${name}"
				size="?"
				[ -d "$dir" ] && size="$(du -sh "$dir" 2>/dev/null | cut -f1)"
				echo "| \`${name}\` | ${size:-?} | [下载](${base}/${name}.zip) |"
			done
		else
			echo "| Artifact |"
			echo "| --- |"
			for name in "$@"; do
				echo "| \`${name}\` |"
			done
			echo
			echo "> 本次运行的产物只归档在 \`/ci\` 上（没有 Codeberg token）。"
		fi
	} >> "$summary"
}

# ci_summary_release TITLE TAG PATH...
#   Job Summary for a published release: every file is an asset of TAG, so the
#   links are the release download URLs. A directory is flattened the same way
#   codeberg-release.sh names its assets (by basename).
ci_summary_release() {
	local title="$1" tag="$2"
	shift 2
	local summary="${FORGEJO_STEP_SUMMARY:-${GITHUB_STEP_SUMMARY:-}}"
	[ -n "$summary" ] || return 0
	local base="" path file name size list
	if [ -n "$(cb_token)" ]; then
		base="$(cb_web)/$(cb_repo)/releases/download/${tag}"
	fi
	list="$(mktemp)"
	for path in "$@"; do
		if [ -d "$path" ]; then
			find "$path" -type f ! -name notes.md | sort >>"$list"
		else
			printf '%s\n' "$path" >>"$list"
		fi
	done
	{
		echo "## ${title}"
		echo
		if [ -n "$base" ]; then
			echo "| 文件 | 大小 | 下载 |"
			echo "| --- | --- | --- |"
			while IFS= read -r file; do
				[ -n "$file" ] || continue
				name="$(basename "$file")"
				size="$(du -h "$file" 2>/dev/null | cut -f1)"
				echo "| \`${name}\` | ${size:-?} | [下载](${base}/${name}) |"
			done <"$list"
		else
			echo "| 文件 |"
			echo "| --- |"
			while IFS= read -r file; do
				[ -n "$file" ] || continue
				echo "| \`$(basename "$file")\` |"
			done <"$list"
		fi
	} >> "$summary"
	rm -f "$list"
}

# ci_summary_graph TITLE EDGE...
#   Job Summary: a Mermaid graph of the job dependencies, so the pipeline shape
#   is visible in the run page instead of being implied by the job list.
#
#   Forgejo 17 renders Mermaid in job summaries (runner 13.2+), GitHub renders
#   it natively, so one fragment works on both. It shows structure only: job
#   durations and status stay in the job list, which owns them.
#
#   EDGE is "from:to", one per argument. Job names may contain dashes; the
#   Mermaid node ids cannot, so they are substituted.
ci_summary_graph() {
	local title="$1"
	shift
	local summary="${FORGEJO_STEP_SUMMARY:-${GITHUB_STEP_SUMMARY:-}}"
	[ -n "$summary" ] || return 0
	local nodes=" " edge name from to
	{
		echo "## ${title}"
		echo
		echo '```mermaid'
		echo 'graph LR'
		for edge in "$@"; do
			for name in "${edge%%:*}" "${edge#*:}"; do
				case "$nodes" in
				*" ${name} "*) ;;
				*)
					nodes="${nodes}${name} "
					echo "  ${name//-/_}[\"${name}\"]"
					;;
				esac
			done
		done
		for edge in "$@"; do
			from="${edge%%:*}"
			to="${edge#*:}"
			echo "  ${from//-/_} --> ${to//-/_}"
		done
		echo '```'
		echo
		echo "> 分支 \`${GITHUB_REF_NAME:-unknown}\` · 提交 \`${GITHUB_SHA:-unknown}\`。"
		echo "> 图由各 job 的 \`needs\` 生成；耗时与状态见左侧 job 列表。"
	} >>"$summary"
}
