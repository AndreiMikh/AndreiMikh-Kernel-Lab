#!/usr/bin/env bash
# Copy refreshed git mirrors into the CI images on this host.
#
#   bash scripts/host/patch-git-mirrors.sh <dir-of-*.git> [image...]
#
# Every runner host has its own Docker images, and each one bakes the mirrors
# of the Rust git dependencies into /opt/git-mirrors: jobs cannot reach
# github.com, they fetch from there through the insteadOf rewrites. So after a
# Cargo.lock revision bump both hosts need the new mirrors, not just the one
# whose job happened to fail.
#
# Run mirror-git-deps.sh first (needs github.com access), copy the result here,
# then run this. It patches the images in place under the same tag -- the
# runner label keeps pointing at it, and a job container is unaffected because
# it already has the image id it started with. build-image.sh is only needed
# when the Dockerfile itself changes.
#
#   windows host:  bash scripts/host/patch-git-mirrors.sh X:/other/forgejo-ci/git-mirrors
#   wsl/linux:     bash scripts/host/patch-git-mirrors.sh /srv/forgejo-ci/git-mirrors
set -euo pipefail

# Git Bash rewrites container paths in docker arguments; the same switch the
# other host scripts use.
export MSYS2_ARG_CONV_EXCL='*'

src="${1:?usage: patch-git-mirrors.sh <git-mirrors-dir> [image...]}"
shift
images=("$@")
if [ "${#images[@]}" -eq 0 ]; then
	images=('forgejo-ci/full:1' 'forgejo-ci/rust:1')
fi

[ -d "$src" ] || { echo "missing mirrors: ${src}" >&2; exit 1; }
src="$(cd "$src" && pwd)"
shopt -s nullglob
mirrors=("$src"/*.git)
shopt -u nullglob
if [ "${#mirrors[@]}" -eq 0 ]; then
	echo "no *.git in ${src}" >&2
	exit 1
fi

# docker cp wants a Windows path in Git Bash; WSL and plain Linux take it as-is.
topath() {
	if command -v cygpath >/dev/null 2>&1; then
		cygpath -m "$1"
	else
		printf '%s' "$1"
	fi
}
hostsrc="$(topath "$src")"

for img in "${images[@]}"; do
	if ! docker image inspect "$img" >/dev/null 2>&1; then
		echo "skip ${img}: not on this host" >&2
		continue
	fi
	echo "== ${img}"
	cid="$(docker create "$img")"
	trap 'docker rm -f "$cid" >/dev/null 2>&1 || true' EXIT
	docker cp "${hostsrc%/}/." "${cid}:/opt/git-mirrors/"
	docker commit -m "git mirrors refreshed from ${src}" "$cid" "$img" >/dev/null
	docker rm -f "$cid" >/dev/null
	trap - EXIT
	# Show the pin tags: they are what keeps a revision that is only reachable
	# from a PR branch after the image is cloned.
	docker run --rm --entrypoint bash "$img" -c '
		set -e
		for d in /opt/git-mirrors/*.git; do
			printf "%-24s %s\n" "${d##*/}" "$(git --git-dir="$d" tag -l "pin-*" | tr "\n" " ")"
		done'
done
