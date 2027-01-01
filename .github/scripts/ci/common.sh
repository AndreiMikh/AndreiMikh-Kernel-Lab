#!/usr/bin/env bash
# Shared helpers for the self-hosted Forgejo runner.
#
# The workflows were originally written for github.com hosted runners and used
# marketplace actions for checkout, toolchain setup and artifact passing. This
# runner has no access to github.com, so every one of those actions is replaced
# with a plain script. Artifacts are stored in Forgejo Actions (the
# upload-artifact / download-artifact actions seeded into .ci-actions) and
# cached in the host directory the runner mounts into each job container (see
# CI_ARTIFACT_ROOT) for the fast same-host path.

set -eu
# The job shell differs per image (bash on the hosted-like images, dash in
# the ddk-min container), so only enable pipefail where it exists.
if [ -n "${BASH_VERSION:-}" ]; then
	set -o pipefail
fi

CI_REMOTE="${CI_REMOTE:-https://git.nya.shirkneko.top:20003}"
CI_ARTIFACT_ROOT="${CI_ARTIFACT_ROOT:-/ci/runs/${GITHUB_RUN_ID:-local}}"
# Jobs may land on different runners, and a re-run may need another run's
# output. ci_artifact_put keeps a copy in /ci (fast path on the same host), and
# every producer job uploads the same files as Forgejo Actions artifacts
# (`./.ci-actions/upload-artifact`), which is what carries them across hosts
# and across runs. Nothing is stored as a repository release.

# The release API helpers live in codeberg.sh. Prefer the directory this file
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
}

# ci_artifact_names RUN_ID
#   One artifact name per line: this host's /ci tree merged with the run's
#   Forgejo Actions artifacts. Both are needed -- a producer on another runner
#   leaves no /ci entry here, and a local-only run may have no Actions
#   artifact yet. Only /ci entries with a manifest.json count, which excludes
#   the `manager-ci/<sha>` tree.
ci_artifact_names() {
	local run_id="${1:-${GITHUB_RUN_ID:-0}}" names="" local_dir entry json="" token site api
	local_dir="/ci/runs/${run_id}"
	if [ -d "$local_dir" ]; then
		for entry in "$local_dir"/*/; do
			[ -f "${entry%/}/manifest.json" ] || continue
			names="$(printf '%s\n%s\n' "$names" "$(basename "$entry")" |
				sed '/^$/d' | sort -u)"
		done
	fi

	token="${TOKEN:-${GITHUB_TOKEN:-}}"
	if [ -n "$token" ]; then
		site="${CI_ARTIFACT_BASE:-https://git.nya.shirkneko.top:20003}"
		api="${site}/api/v1/repos/${GITHUB_REPOSITORY}"
		if ! curl -fsS --max-time 4 "${site}/api/v1/version" >/dev/null 2>&1; then
			site="${FORGEJO_PUBLIC_URL:-https://git.nya.shirkneko.top:20003}"
			api="${site}/api/v1/repos/${GITHUB_REPOSITORY}"
		fi
		if json="$(curl -fsS --max-time 30 -H "Authorization: token ${token}" \
			"${api}/actions/artifacts?limit=100")"; then
			names="$(printf '%s\n%s\n' "$names" \
				"$(printf '%s' "$json" | jq -r --argjson rid "${run_id:-0}" \
					'.[] | select(.expired == false) | select($rid == 0 or .run_id == $rid) | .name' |
					sort -u)" | sed '/^$/d' | sort -u)"
		fi
	fi
	[ -n "$names" ] || return 1
	printf '%s\n' "$names"
}

# ci_download_artifact NAME DEST [RUN_ID]
#   Fetch one artifact into DEST, cheapest source first: this host's /ci copy,
#   the EasyTier peer, then the Forgejo Actions artifact API.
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
#   One directory per artifact. The names come from ci_artifact_names, so
#   artifacts uploaded to Forgejo Actions by another runner are visible too.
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
#   Job Summary: one row per artifact that links at the artifact's page in this
#   run's Actions output (`/actions/runs/<run>/artifacts/<name>`), where the
#   producer's upload-artifact step put it.
ci_summary_artifacts() {
	local summary="${FORGEJO_STEP_SUMMARY:-${GITHUB_STEP_SUMMARY:-}}"
	[ -n "$summary" ] || return 0
	local site="${FORGEJO_PUBLIC_URL:-${CI_REMOTE:-https://git.nya.shirkneko.top:20003}}"
	local run="${site}/${GITHUB_REPOSITORY}/actions/runs/${GITHUB_RUN_NUMBER:-${GITHUB_RUN_ID}}"
	local name dir size
	{
		echo "## 构建产物"
		echo
		echo "| Artifact | 大小 | 下载 |"
		echo "| --- | --- | --- |"
		for name in "$@"; do
			dir="${CI_ARTIFACT_ROOT}/${name}"
			size="?"
			[ -d "$dir" ] && size="$(du -sh "$dir" 2>/dev/null | cut -f1)"
			echo "| \`${name}\` | ${size:-?} | [下载](${run}/artifacts/${name}) |"
		done
		echo
		echo "[运行详情](${run})"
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
