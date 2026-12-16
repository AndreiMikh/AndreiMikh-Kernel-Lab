#!/usr/bin/env bash
set -Eeuo pipefail

# APT Package Cache Configuration
BASEDIR="${1:-${APTCACHEDIR:-$HOME/.apt-pkg-cache}}"

# Validate Required Environment Variables
if [[ -z "${APTPACKAGES:-}" ]]; then
    echo "⚠️ APTPACKAGES Environment Variable is Not Set" >&2
    exit 1
fi

# Parse and Normalize Requested Packages
read -r -a PACKAGES <<< "$APTPACKAGES"
if [[ ${#PACKAGES[@]} -eq 0 ]]; then
    echo "⚠️ No APT Packages were Provided" >&2
    exit 1
fi

mapfile -t PACKAGES < <(
    printf '%s\n' "${PACKAGES[@]}" |
        sed '/^[[:space:]]*$/d' |
        sort -u
)

# Build a Cache Key From the Distro Codename, Architecture, and Script Revision
# Archives From a Different Runner Image or Script Version are Never Reused
SCRIPTPATH="$0"
CODENAME="$(. /etc/os-release && echo "${VERSIONCODENAME:-unknown}")"
ARCH="$(dpkg --print-architecture)"
SCRIPTHASH="$(sha256sum "$SCRIPTPATH" | cut -c1-12)"
CACHEKEY="${CODENAME}-${ARCH}-${SCRIPTHASH}"

# Keep the key in the directory path so actions/cache can key on it directly
CACHEDIR="$BASEDIR/$CACHEKEY"
DEBDIR="$CACHEDIR/debs"
REQMANIFEST="$CACHEDIR/request-manifest.txt"
FULLMANIFEST="$CACHEDIR/full-manifest.txt"
CHECKSUMS="$CACHEDIR/checksums.txt"

# Prepare Cache Directories
mkdir -p "$DEBDIR"

# Prevent Concurrent Cache Modifications
exec 9>"$CACHEDIR/.cache.lock"
flock -x 9

# Generate the Expected Request Manifest (Cache Key First, Then Packages)
expectedrequest() {
    {
        echo "$CACHEKEY"
        printf '%s\n' "${PACKAGES[@]}"
    }
}

# Validate Existing Cache
cachevalidity() {
    [[ -f "$REQMANIFEST" ]] || return 1
    [[ -f "$FULLMANIFEST" ]] || return 1
    [[ -f "$CHECKSUMS" ]] || return 1
    [[ "$(cat "$REQMANIFEST")" == "$(expectedrequest)" ]] || return 1
    [[ -s "$FULLMANIFEST" ]] || return 1
    (
        cd "$CACHEDIR"
        while IFS= read -r deb; do
            [[ -n "$deb" && -f "$deb" ]] || exit 1
        done < "$FULLMANIFEST"
        sha256sum --quiet -c checksums.txt
    ) || return 1
    return 0
}

# Refresh Package Indexes Once Per Run, Used by Both Hit and Miss Paths
UPDATEDINDEX=0
ensuredindex() {
    if [[ "$UPDATEDINDEX" -eq 0 ]]; then
        echo "🔄 Refreshing Package Indexes"
        sudo apt-get update \
            -o Acquire::Retries=5 \
            -o Acquire::http::Pipeline-Depth=0
        UPDATEDINDEX=1
    fi
}

# Restore Cached Archives and Install Without Network Access
restoredfromcache() {
    sudo mkdir -p /var/cache/apt/archives
    while IFS= read -r deb; do
        [[ -n "$deb" ]] || continue
        sudo cp -f "$CACHEDIR/$deb" /var/cache/apt/archives/
    done < "$FULLMANIFEST"

    echo "🔧 Restoring Cached Packages"
    sudo DEBIAN_FRONTEND=noninteractive apt-get install \
        -y -q \
        --no-download \
        --no-install-recommends \
        "${PACKAGES[@]}"
}

# Cache Hit Path: Restore Packages, Falling Back to the Miss Path on Failure
if cachevalidity; then
    echo "📦 APT File Cache Hit"
    echo "📌 Requested: ${PACKAGES[*]}"

    # Composite Action Clears APT Lists, so the Index Must Exist Before
    # APT-Get Can Resolve the Cached Archives
    ensuredindex

    if restoredfromcache; then
        echo "✔️ APT Cache Restore Completed"
        exit 0
    fi

    echo "⚠️ Cached Archives Do Not Match the Current Index, Falling Back to Network"
fi

# Cache Miss Path: Download, Install, and Publish a New Cache
echo "🔧 APT File Cache Miss (or Invalid Cache)"
echo "📌 Requested: ${PACKAGES[*]}"

ensuredindex

# Prepare Temporary Download Directory
WORKDIR="$(mktemp -d)"
trap 'rm -rf "$WORKDIR"' EXIT
mkdir -p "$WORKDIR/archives/partial"

# Download the Exact APT-Resolved Installation Transaction
# Reinstall Forces Every Package to Be Downloaded, so the Cache Is Complete
# Even for Packages Already Present on the Runner Image
echo "⬇️ Downloading APT Installation Transaction"
sudo DEBIAN_FRONTEND=noninteractive apt-get install \
    --download-only \
    --reinstall \
    -y -q \
    --no-install-recommends \
    -o "Dir::Cache::archives=$WORKDIR/archives/" \
    "${PACKAGES[@]}"

# Verify Downloaded DEB Archives
shopt -s nullglob
DEBFILES=("$WORKDIR/archives"/*.deb)
shopt -u nullglob
if [[ ${#DEBFILES[@]} -eq 0 ]]; then
    echo "⚠️ No DEB Archives Were Downloaded" >&2
    exit 1
fi

# Install Requested Packages
echo "🔧 Installing Requested Packages"
sudo DEBIAN_FRONTEND=noninteractive apt-get install \
    -y -q \
    --no-install-recommends \
    -o "Dir::Cache::archives=$WORKDIR/archives/" \
    "${PACKAGES[@]}"

# Stage the New Cache in a Separate Directory
NEWCACHE="$CACHEDIR/.new-cache"
rm -rf "$NEWCACHE"
mkdir -p "$NEWCACHE/debs"

for deb in "${DEBFILES[@]}"; do
    cp -f "$deb" "$NEWCACHE/debs/"
done

# Generate the File Manifest and Checksums
# Reading the Manifest Line by Line with xargs Handles File Names
# Containing Spaces or Other Unusual Characters, Unlike Word Splitting
(
    cd "$NEWCACHE"
    find debs -maxdepth 1 -type f -name '*.deb' | sort > full-manifest.txt
    xargs -r -d '\n' -a full-manifest.txt sha256sum > checksums.txt
)

# Write the Request Manifest Into the Staging Area
expectedrequest > "$NEWCACHE/request-manifest.txt"

# Validate the New Cache Before Publishing It
if ! (
    cd "$NEWCACHE"
    sha256sum --quiet -c checksums.txt
); then
    echo "⚠️ APT Cache Integrity Validation Failed" >&2
    exit 1
fi

# Publish the Cache; the Request Manifest Is Removed First and Written Last
# Interrupted Publish Leaves No Manifest and Is Treated as a Cache Miss
rm -f "$REQMANIFEST"
rm -rf "$DEBDIR"
mv "$NEWCACHE/debs" "$DEBDIR"
mv "$NEWCACHE/full-manifest.txt" "$FULLMANIFEST"
mv "$NEWCACHE/checksums.txt" "$CHECKSUMS"
mv "$NEWCACHE/request-manifest.txt" "$REQMANIFEST"
rm -rf "$NEWCACHE"

# Display Cache Summary
TOTAL="$(find "$DEBDIR" -maxdepth 1 -type f -name '*.deb' | wc -l)"
SIZE="$(du -sh "$DEBDIR" | awk '{print $1}')"
echo "✔️ APT Cache Write Completed"
echo "📦 Cached DEB Archives: $TOTAL"
echo "💾 Cache Size: $SIZE"
echo "📌 Requested: ${PACKAGES[*]}"
echo "📁 Cache Directory: $CACHEDIR"

# Expose the Cache Key to Later Steps (For Actions / Cache)
if [[ -n "${GITHUB_OUTPUT:-}" ]]; then
    echo "cache-key=$CACHEKEY" >> "$GITHUB_OUTPUT"
fi
