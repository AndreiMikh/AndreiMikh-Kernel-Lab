#!/usr/bin/env bash
# Refresh the bare mirrors of the Rust git dependencies.
#
#   bash .github/image/mirror-git-deps.sh [output-dir]
#
# Runs on a machine that can reach github.com (this one cannot from inside WSL:
# the tunnel resolves github.com to ::1 and only proxies a fixed domain list).
# build-image.sh copies the result into the image and git rewrites the upstream
# URLs to these local paths.
#
# The pinned revisions come from Cargo.lock; a mirror clone does not always
# contain a commit that is only reachable from a PR branch, so the revs are
# fetched explicitly afterwards.
#
# The revisions are read from Cargo.lock rather than repeated here: a
# dependency bump only has to update Cargo.lock, and a mirror that lags behind
# fails here instead of in a job hours later. That is what happened when
# prop-rs-android moved to f5c0e738 and this list still fetched ddb6ee72:
# every Rust job died with "revision ... not found" from the stale mirror.
set -euo pipefail

out="${1:-/srv/forgejo-ci/git-mirrors}"
lock="${2:-$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)/Cargo.lock}"
if [ ! -s "$lock" ]; then
	echo "missing Cargo.lock: ${lock}" >&2
	exit 1
fi
mkdir -p "$out"
cd "$out"

# name|url  -- must match the insteadOf rewrites in .github/image/Dockerfile.
specs='
libc|https://github.com/rust-lang/libc
android_bootimg|https://github.com/5ec1cff/android_bootimg
java-properties|https://github.com/KernelSU2/java-properties.git
adb_client|https://github.com/KernelSU2/adb_client
ksu_props|https://github.com/KernelSU2/ksu_props
rustix|https://github.com/KernelSU2/rustix.git
kernlog.rs|https://github.com/kstep/kernlog.rs
rustix-jm|https://github.com/JingMatrix/rustix
'

# `source = "git+<url>?rev=...&tag=...#<sha>"` for every git dependency. The
# query string differs per dependency (rev, branch, none), so compare on the
# bare URL and take the sha after '#'.
pinned_revs() {
	local url="$1" src bare
	grep -o 'source = "git+[^"]*"' "$lock" | sed 's/^source = "git+//; s/"$//' |
		while IFS= read -r src; do
			bare="${src%%[?#]*}"
			bare="${bare%.git}"
			[ "$bare" = "${url%.git}" ] || continue
			printf '%s\n' "${src##*#}"
		done | sort -u
}

printf '%s\n' "$specs" | while IFS='|' read -r name url; do
	[ -n "$name" ] || continue
	echo "== $name"
	if [ -d "${name}.git" ]; then
		git --git-dir="${name}.git" fetch -q --prune origin '+refs/*:refs/*'
	else
		git clone -q --mirror "$url" "${name}.git"
	fi
	revs="$(pinned_revs "$url" || true)"
	if [ -z "$revs" ]; then
		echo "   no pinned revision in Cargo.lock; mirroring the branch tips only"
	fi
	for rev in $revs; do
		if ! git --git-dir="${name}.git" cat-file -e "$rev" 2>/dev/null; then
			# Not on a branch tip: ask for the object directly.
			git --git-dir="${name}.git" fetch -q origin "$rev"
		fi
		git --git-dir="${name}.git" cat-file -e "$rev"
		# Keep the commit reachable from a tag. A non-branch ref would be
		# dropped by the clone in the image (clones carry heads and tags only),
		# and an unreferenced commit is not transferred at all. update-ref
		# instead of `git tag`, which would be asked to sign the tag on a host
		# with tag.gpgSign set.
		git --git-dir="${name}.git" update-ref \
			"refs/tags/pin-${rev%"${rev#????????????}"}" "$rev"
	done
done

du -sh "$out"/*.git
