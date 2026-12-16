#!/usr/bin/env bash
# LZ4-Upgrade.sh
# Upgrade the Kernel LZ4 Implementation to the Unified Upstream Version
# Usage: LZ4-Upgrade.sh [--dry-run] [--require-clean] [--skip-workqueue] [KernelDir]

set -Eeuo pipefail

# Report the Failing Line and Command on Any Unhandled Error
trap 'echo "⚠️ [Error] Line ${LINENO}: ${BASH_COMMAND}" >&2' ERR

# Script and Repository Paths, Where the Repository Supplies the New Sources
SCRIPTDIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd -P)"
REPODIR="$(cd "${SCRIPTDIR}/.." && pwd -P)"
SOURCEDIR="${REPODIR}/lib/lz4"

# Command-Line Option Defaults
DRYRUN=0
REQUIRECLEAN=0
SKIPWQ=0
KERNELDIR=""

# Whether the Git Tree was Verified Clean at the Start, Used For the Rollback Hint
TREECLEAN=0

# Result Counters
PATCHED=0
SKIPPED=0
FAILED=0
WARNED=0
TOTALSTEPS=7

# New Files Copied From the Repository into Lib/LZ4/
NEWFILES=(
  lz4.c
  lz4.h
  lz4hc.c
  lz4hc.h
  Makefile
  lz4armv8/lz4accel.c
  lz4armv8/lz4accel.h
  lz4armv8/lz4armv8.S
)

# Old Files Removed From the Kernel Tree
OLDFILES=(
  lib/lz4/lz4_compress.c
  lib/lz4/lz4_decompress.c
  lib/lz4/lz4defs.h
  lib/lz4/lz4hc_compress.c
)

# Regex Matching the INCFS Decompression Call, Spanning One or Two Lines
INCFSPATTERN='(\t+)result = LZ4_decompress_safe\(src\.data, dst\.data, src\.len,\s*\n\s*dst\.len\);'

# Show Usage Information
usage() {
  cat <<'EOF'
Usage: LZ4-Upgrade.sh [Options] [KernelDir]

Options:
  -n, --dry-run         Show What Would Change Without Modifying Any File
  -c, --require-clean   Abort When the Git Tree Has Uncommitted Changes
  -f, --force           Deprecated No-OP, Kept so Existing Callers Do Not Break
      --skip-workqueue  Skip the Unrelated Power-Efficient Workqueue Tweak
  -h, --help            Show This Help

KernelDir Defaults to the Current Directory
Dirty Git Tree Only Warns by Default, Because Earlier Integration Steps may Already have Modified the Tree
EOF
}

# Print an Informational Message
info() { echo "ℹ️ [Info] $*"; }

# Record a Successful Step
pass() { echo "📜 [Pass] $*"; PATCHED=$((PATCHED + 1)); }

# Record a Skipped Step
skip() { echo "⏭️ [Skip] $*"; SKIPPED=$((SKIPPED + 1)); }

# Record a Failed Step
fail() { echo "⚠️ [Fail] $*"; FAILED=$((FAILED + 1)); }

# Record a Non-Fatal Warning
warn() { echo "🔎 [Warn] $*"; WARNED=$((WARNED + 1)); }

# Check Whether a File Contains a Fixed String
contains() {
  grep -qF -- "$1" "$2" 2>/dev/null
}

# Run a Command Unless Dry Run is Enabled
run() {
  if [[ "$DRYRUN" -eq 1 ]]; then
    return 0
  fi
  "$@"
}

# Confirm that a File Holds Every Marker, or Accept it in Dry Run
verified() {
  local FILE="$1" MARKER
  shift
  if [[ "$DRYRUN" -eq 1 ]]; then
    return 0
  fi
  
  for MARKER in "$@"; do
    contains "$MARKER" "$FILE" || return 1
    
  done
  
  return 0
}

# Abort When Any Step has Failed
abortiffailed() {
  if [[ "$FAILED" -gt 0 ]]; then
    echo ""
    echo "--- LZ4-Upgrade Aborted: ${FAILED} Failed ---"
    exit 1
  fi
}

# Map Repository Paths to Readable Descriptions
filedescription() {
  case "$1" in
    lib/lz4/lz4.c)
      echo "Lib/LZ4/LZ4 Source"
      ;;
      
    lib/lz4/lz4.h)
      echo "Lib/LZ4/LZ4 Header"
      ;;
      
    lib/lz4/lz4hc.c)
      echo "Lib/LZ4/LZ4HC Source"
      ;;
      
    lib/lz4/lz4hc.h)
      echo "Lib/LZ4/LZ4HC Header"
      ;;
      
    lib/lz4/Makefile)
      echo "Lib/LZ4/Makefile"
      ;;
      
    lib/lz4/lz4armv8/lz4accel.c)
      echo "Lib/LZ4/LZ4ARMv8/LZ4Accel Source"
      ;;
      
    lib/lz4/lz4armv8/lz4accel.h)
      echo "Lib/LZ4/LZ4ARMv8/LZ4Accel Header"
      ;;
      
    lib/lz4/lz4armv8/lz4armv8.S)
      echo "Lib/LZ4/LZ4ARMv8/LZ4ARMv8 Assembly Source"
      ;;
      
    lib/lz4/lz4_compress.c)
      echo "Lib/LZ4/LZ4 Compress Source"
      ;;
      
    lib/lz4/lz4_decompress.c)
      echo "Lib/LZ4/LZ4 Decompress Source"
      ;;
      
    lib/lz4/lz4defs.h)
      echo "Lib/LZ4/LZ4 Definitions Header"
      ;;
      
    lib/lz4/lz4hc_compress.c)
      echo "Lib/LZ4/LZ4HC Compress Source"
      ;;
      
    crypto/lz4.c)
      echo "Crypto/LZ4 Source"
      ;;
      
    crypto/lz4hc.c)
      echo "Crypto/LZ4HC Source"
      ;;
      
    fs/f2fs/Makefile)
      echo "FS/F2FS/Makefile"
      ;;
      
    fs/f2fs/compress.c)
      echo "FS/F2FS/Compress Source"
      ;;
      
    fs/incfs/data_mgmt.c)
      echo "FS/INCFS/DataMgmt Source"
      ;;
      
    include/linux/lz4.h)
      echo "Include/Linux/LZ4 Header"
      ;;
      
    *)
      echo "$1"
      ;;
      
  esac
}

# Emit the Compatibility Wrapper Header
# Static Linking Macros Come First Because Upstream Hides the Sized Stream
# Macros Behind them, and the Accel Header is Pulled in For Every Consumer
wrappercontent() {
  cat <<'EOF'
/* SPDX-License-Identifier: BSD-2-Clause */
/* LZ4 Compatibility Wrapper For Linux Kernel */
#ifndef __LINUX_LZ4_H__
#define __LINUX_LZ4_H__

/* Expose the Sized Stream Macros that Upstream Hides Behind these Guards */
#ifndef LZ4_STATIC_LINKING_ONLY
#define LZ4_STATIC_LINKING_ONLY
#endif
#ifndef LZ4_HC_STATIC_LINKING_ONLY
#define LZ4_HC_STATIC_LINKING_ONLY
#endif

#include "../../lib/lz4/lz4.h"
#include "../../lib/lz4/lz4hc.h"

/* Declare the ARM64 Neon Decompressor For Every Consumer of this Header */
#if defined(CONFIG_ARM64) && defined(CONFIG_KERNEL_MODE_NEON)
#include "../../lib/lz4/lz4armv8/lz4accel.h"
#endif

/* Map Legacy Kernel Names to the Upstream Names */
#define LZ4_MEM_COMPRESS       LZ4_STREAM_MINSIZE
#define LZ4HC_MEM_COMPRESS     LZ4_STREAMHC_MINSIZE
#define LZ4HC_MIN_CLEVEL       LZ4HC_CLEVEL_MIN
#define LZ4HC_DEFAULT_CLEVEL   LZ4HC_CLEVEL_DEFAULT
#define LZ4HC_MAX_CLEVEL       LZ4HC_CLEVEL_MAX

#endif
EOF
}

# Warn About Stale References that Remain Outside Lib/LZ4/
auditstale() {
  local PATTERN="$1" LABEL="$2" HITS
  HITS="$(grep -rnIE \
    --include='*.c' --include='*.h' --include='*.S' \
    --include='Makefile*' --include='Kconfig*' \
    --exclude-dir=.git -- "$PATTERN" . 2>/dev/null |
    grep -v -e '^\./lib/lz4/' -e '^\./include/linux/lz4\.h:' || true)"
  if [[ -n "$HITS" ]]; then
    warn "${LABEL}"
    echo "$HITS" | sed 's/^/        /'
  fi
}

# Parse Command-Line Options
while [[ $# -gt 0 ]]; do
  case "$1" in
    -n|--dry-run)
      DRYRUN=1
      ;;
      
    -c|--require-clean)
      REQUIRECLEAN=1
      ;;
      
    -f|--force)
      # Deprecated No-OP, Kept so Existing Callers Do Not Break
      ;;
      
    --skip-workqueue)
      SKIPWQ=1
      ;;
      
    -h|--help)
      usage
      exit 0
      ;;
      
    -*)
      echo "⚠️ [Fail] Unknown Option: $1" >&2
      usage >&2
      exit 2
      ;;
      
    *)
      KERNELDIR="$1"
      ;;
      
  esac
  shift
  
done

echo "--- LZ4-Upgrade: Starting LZ4 Script ---"
if [[ "$DRYRUN" -eq 1 ]]; then
  info "Dry Run Enabled, No File Will be Modified"
fi

# Preflight: Resolve and Validate the Target Kernel Tree
KERNELDIR="${KERNELDIR:-$PWD}"
if [[ ! -d "$KERNELDIR" ]]; then
  fail "Kernel Directory Not Found: $KERNELDIR"
  exit 1
fi

KERNELDIR="$(cd "$KERNELDIR" && pwd -P)"

# Refuse to Modify the Repository that Supplies the Sources
if [[ "$KERNELDIR" == "$REPODIR" ]]; then
  fail "Kernel Directory is the Source Repository: $KERNELDIR"
  exit 1
fi

# Require the Markers of a Kernel Source Tree
for MARKER in Makefile lib fs include/linux; do
  if [[ ! -e "${KERNELDIR}/${MARKER}" ]]; then
    fail "Not a Kernel Tree, Missing: ${KERNELDIR}/${MARKER}"
  fi
  
done

abortiffailed

# Preflight: Validate Every New Source Before Anything is Deleted
if [[ ! -d "$SOURCEDIR" ]]; then
  fail "LZ4 Source Directory Not Found: $SOURCEDIR"
  exit 1
fi

for F in "${NEWFILES[@]}"; do
  if [[ ! -s "${SOURCEDIR}/${F}" ]]; then
    fail "LZ4 Source File Missing or Empty: ${SOURCEDIR}/${F}"
  fi
  
done

abortiffailed

# Preflight: Check the Git Tree State
# A Dirty Tree Only Warns by Default, because Earlier CI Steps Often Modify
# the Tree Before this Script Runs, Use --require-clean to Make it Fatal
if [[ "$DRYRUN" -eq 0 ]]; then
  if command -v git >/dev/null 2>&1 &&
     git -C "$KERNELDIR" rev-parse --is-inside-work-tree >/dev/null 2>&1; then
    # Porcelain Status Also Reports Untracked Files, Unlike Git Diff
    if [[ -n "$(git -C "$KERNELDIR" status --porcelain)" ]]; then
      if [[ "$REQUIRECLEAN" -eq 1 ]]; then
        fail "Git Tree Has Uncommitted Changes, Commit or Stash Them or Drop --require-clean"
        exit 1
      fi
      warn "Git Tree Has Uncommitted Changes, Continuing Without a Clean Rollback Point"
    else
      TREECLEAN=1
    fi

  else
    warn "Not a Git Work Tree, No Easy Rollback is Available"
  fi
fi

# All Patch Paths Below are Relative to the Kernel Tree
cd "$KERNELDIR"
info "Kernel Tree: $KERNELDIR"
info "LZ4 Sources: $SOURCEDIR"

# Replace the Lib/LZ4/ Directory with the Unified Upstream LZ4 Implementation
echo ""
echo "[1/${TOTALSTEPS}] Replacing Lib/LZ4/"

# Remove the Old Split Implementation Files
for OLD in "${OLDFILES[@]}"; do
  if [[ -f "$OLD" ]]; then
    info "Removing: $(filedescription "$OLD")"
    run rm -f -- "$OLD"
  fi
done

# Remove the Old F2FS LZ4 ARMv8 Implementation
if [[ -d "fs/f2fs/lz4armv8" ]]; then
  info "Removing: FS/F2FS/LZ4ARMv8 Directory"
  run rm -rf -- "fs/f2fs/lz4armv8"
fi

# Create the New LZ4 ARMv8 Directory
run mkdir -p lib/lz4/lz4armv8

# Copy the New LZ4 Files, Which Were Validated In Preflight
for F in "${NEWFILES[@]}"; do
  info "Writing: $(filedescription "lib/lz4/${F}")"
  run cp -f -- "${SOURCEDIR}/${F}" "lib/lz4/${F}"
  
done

pass "Lib/LZ4 Replacement Completed"

# Generate the Include/Linux/LZ4 Header Compatibility Wrapper
echo ""
echo "[2/${TOTALSTEPS}] Generating Include/Linux/LZ4 Header"
WRAPPER="include/linux/lz4.h"
if cmp -s <(wrappercontent) "$WRAPPER" 2>/dev/null; then
  skip "$(filedescription "$WRAPPER") is Already up to Date"
else
  info "Writing: $(filedescription "$WRAPPER")"
  if [[ "$DRYRUN" -eq 0 ]]; then
    mkdir -p include/linux
    wrappercontent > "$WRAPPER"
  fi
  
  if verified "$WRAPPER" \
       'lib/lz4/lz4.h' 'lib/lz4/lz4hc.h' \
       'lz4armv8/lz4accel.h' 'LZ4_STATIC_LINKING_ONLY'; then
    pass "$(filedescription "$WRAPPER") Generated Successfully"
  else
    fail "$(filedescription "$WRAPPER") Generation Failed"
  fi
fi

# Modify Crypto/LZ4/LZ4HC to Add the ARM64 Neon Branch
echo ""
echo "[3/${TOTALSTEPS}] Modifying Crypto/LZ4/LZ4HC Source"
CRYPTOCALL='int out_len = LZ4_decompress_safe(src, dst, slen, *dlen);'
for FILE in crypto/lz4.c crypto/lz4hc.c; do
  if [[ ! -f "$FILE" ]]; then
    skip "$(filedescription "$FILE") Does Not Exist"
    continue
  fi

  if contains 'LZ4_arm64_decompress_safe' "$FILE"; then
    skip "$(filedescription "$FILE") is Already Patched"
    continue
  fi

  # Fail Loudly When the Expected Call is Not Present
  if ! contains "$CRYPTOCALL" "$FILE"; then
    fail "$(filedescription "$FILE") has No Expected Decompress Call to Patch"
    continue
  fi

  # Wrapper Header Declares the Neon Function, so it must be Included
  if ! contains '<linux/lz4.h>' "$FILE"; then
    warn "$(filedescription "$FILE") Does Not Include <Linux/LZ4 Header>, Check the Neon Declaration"
  fi

  run perl -i -pe '
    if (/\tint out_len = LZ4_decompress_safe\(src, dst, slen, \*dlen\);/) {
      $_ = "\tint out_len;\n\n"
         . "#if defined(CONFIG_ARM64) && defined(CONFIG_KERNEL_MODE_NEON)\n"
         . "\tout_len = LZ4_arm64_decompress_safe(src, dst, slen, *dlen, false);\n"
         . "#else\n"
         . "\tout_len = LZ4_decompress_safe(src, dst, slen, *dlen);\n"
         . "#endif\n";
    }
  ' "$FILE"

  if verified "$FILE" 'LZ4_arm64_decompress_safe'; then
    pass "$(filedescription "$FILE") Neon Branch Added Successfully"
  else
    fail "$(filedescription "$FILE") Failed to Add Neon Branch"
  fi
  
done

# Modify FS/F2FS/Makefile and FS/F2FS/Compress Source
# Remove the Old LZ4ARMv8 Build Entry and Include
echo ""
echo "[4/${TOTALSTEPS}] Modifying FS/F2FS/"

# 4A: Remove the LZ4ARMv8 Build Entry From FS/F2FS/Makefile
F2FSMK="fs/f2fs/Makefile"
if [[ -f "$F2FSMK" ]]; then
  if contains 'lz4armv8' "$F2FSMK"; then
    # Support Both Block and Single-Line Formats
    run perl -i -0777 -pe '
      # Remove the IFEQ...ENDIF Block Containing LZ4ARMv8
      s/\nifeq \(\$\(CONFIG_F2FS_FS_COMPRESSION_FIXED_OUTPUT\),y\)\nf2fs-\$\(CONFIG_ARM64\) \+= \$\(addprefix lz4armv8\/,.*?\)\nendif//gs;
      # Remove the Single-Line Format if Present
      s/\nf2fs-\$\(CONFIG_ARM64\) \+= \$\(addprefix lz4armv8\/,.*\)//g;
    ' "$F2FSMK"

    if [[ "$DRYRUN" -eq 1 ]] || ! contains 'lz4armv8' "$F2FSMK"; then
      pass "$(filedescription "$F2FSMK") LZ4ARMv8 Removal Completed"
    else
      fail "$(filedescription "$F2FSMK") Failed to Remove LZ4ARMv8"
    fi
    
  else
    skip "$(filedescription "$F2FSMK") has No LZ4ARMv8 Entry (Already Removed or Not Present)"
  fi
  
else
  skip "$(filedescription "$F2FSMK") Does Not Exist"
fi

# 4B: Remove the LZ4ARMv8 Include From FS/F2FS/Compress Source
COMPRESSC="fs/f2fs/compress.c"
if [[ -f "$COMPRESSC" ]]; then
  if contains 'lz4armv8/lz4accel.h' "$COMPRESSC"; then
    run sed -i '/#include "lz4armv8\/lz4accel\.h"/d' "$COMPRESSC"

    if [[ "$DRYRUN" -eq 1 ]] || ! contains 'lz4armv8/lz4accel.h' "$COMPRESSC"; then
      pass "$(filedescription "$COMPRESSC") LZ4ARMv8 Include Removal Completed"
    else
      fail "$(filedescription "$COMPRESSC") Failed to Remove the Include"
    fi
    
  else
    skip "$(filedescription "$COMPRESSC") has No LZ4ARMv8/LZ4Accel Header Include (Already Removed or Not Present)"
  fi

  # Wrapper Header Now Declares the Neon Function For F2FS
  if ! contains '<linux/lz4.h>' "$COMPRESSC"; then
    warn "$(filedescription "$COMPRESSC") Does Not Include <Linux/LZ4 Header>, Check the Neon Declaration"
  fi
  
else
  skip "$(filedescription "$COMPRESSC") Does Not Exist"
fi

# Add the ARM64 Neon Branch to the INCFS LZ4 Decompression Call
echo ""
echo "[5/${TOTALSTEPS}] Modifying FS/INCFS/DataMgmt Source"
INCFS="fs/incfs/data_mgmt.c"
if [[ ! -f "$INCFS" ]]; then
  skip "$(filedescription "$INCFS") Does Not Exist (Kernel Version has No DataMgmt Source)"
elif contains 'LZ4_arm64_decompress_safe' "$INCFS"; then
  skip "$(filedescription "$INCFS") LZ4 Neon Branch is Already Patched"
elif ! LZ4PAT="$INCFSPATTERN" perl -0777 -ne 'exit(/$ENV{LZ4PAT}/ ? 0 : 1)' "$INCFS"; then
  fail "$(filedescription "$INCFS") has No Expected Decompress Call to Patch"
else
  run env LZ4PAT="$INCFSPATTERN" perl -i -0777 -pe '
    s~$ENV{LZ4PAT}~#if defined(CONFIG_ARM64) && defined(CONFIG_KERNEL_MODE_NEON)\n${1}result = LZ4_arm64_decompress_safe(src.data, dst.data, src.len, dst.len, false);\n#else\n${1}result = LZ4_decompress_safe(src.data, dst.data, src.len, dst.len);\n#endif~
  ' "$INCFS"

  if verified "$INCFS" 'LZ4_arm64_decompress_safe'; then
    pass "$(filedescription "$INCFS") LZ4 Neon Branch Added Successfully"
  else
    fail "$(filedescription "$INCFS") Failed to Add LZ4 Neon Branch"
  fi

  # Wrapper Header Now Declares the Neon Function For INCFS
  if ! contains '<linux/lz4.h>' "$INCFS"; then
    warn "$(filedescription "$INCFS") Does Not Include <Linux/LZ4 Header> Check the Neon Declaration"
  fi
fi

# Optional Tweak, Unrelated to LZ4 Itself
# Queue the INCFS Wakeup Work on the Power-Efficient Workqueue to Save Power
# Use Skip-Workqueue to Leave this Behavior Untouched
echo ""
echo "[6/${TOTALSTEPS}] Optional Power-Efficient Workqueue Tweak"
WQOLD='schedule_delayed_work(&log->ml_wakeup_work,'
WQNEW='queue_delayed_work(system_power_efficient_wq, &log->ml_wakeup_work,'
if [[ "$SKIPWQ" -eq 1 ]]; then
  skip "Workqueue Tweak Skipped By --skip-workqueue"
elif [[ ! -f "$INCFS" ]]; then
  skip "$(filedescription "$INCFS") Does Not Exist"
elif contains "$WQNEW" "$INCFS"; then
  skip "$(filedescription "$INCFS") Queue Delayed Work Is Already Patched"
elif ! contains "$WQOLD" "$INCFS"; then
  skip "$(filedescription "$INCFS") Has No Matching Schedule Delayed Work Call"
else
  run sed -i \
    's/schedule_delayed_work(&log->ml_wakeup_work,/queue_delayed_work(system_power_efficient_wq, \&log->ml_wakeup_work,/' \
    "$INCFS"

  if verified "$INCFS" "$WQNEW"; then
    pass "$(filedescription "$INCFS") Queue Delayed Work Replacement Completed"
  else
    fail "$(filedescription "$INCFS") Failed to Replace Queue Delayed Work"
  fi
fi

# Final Audit: Look For References That the Replacement May Have Broken
echo ""
echo "[7/${TOTALSTEPS}] Auditing the Kernel Tree"

# Dry Run the New Files are Not Copied yet, so Inspect the Sources Instead
if [[ "$DRYRUN" -eq 1 ]]; then
  CHECKDIR="$SOURCEDIR"
else
  CHECKDIR="lib/lz4"
fi

# Kernel Expects Exported Symbols and Config-Driven Object Lines
for CSRC in lz4.c lz4hc.c; do
  if ! contains 'EXPORT_SYMBOL' "${CHECKDIR}/${CSRC}"; then
    warn "Lib/LZ4/${CSRC} has No EXPORT SYMBOL, Modular Users may Fail to Link"
  fi
  
done

if ! grep -qE 'obj-\$\(CONFIG_LZ4' "${CHECKDIR}/Makefile" 2>/dev/null; then
  warn "Lib/LZ4/Makefile Has No obj-\$(CONFIG_LZ4...) Line, Check the Build Rules"
fi

# Look For Leftover References to Removed Files and Symbols
auditstale 'lz4armv8' "Leftover LZ4ARMv8 References Outside Lib/LZ4/"
auditstale 'lz4defs\.h|lz4_compress\.c|lz4_decompress\.c|lz4hc_compress\.c' \
  "References to Removed LZ4 Files"
auditstale 'LZ4_decompress_fast' \
  "Use of LZ4 DECOMPRESS FAST, Which Newer Upstream Deprecates"

# List Other Consumers so they can be Reviewed by Hand
# Typical Examples are EROFS, SQUASHFS, ZRAM and Decompress UNLZ4
mapfile -t CONSUMERS < <(
  grep -rlIE --include='*.c' --include='*.h' --exclude-dir=.git \
    -- '<linux/lz4\.h>' . 2>/dev/null |
    grep -v '^\./lib/lz4/' | sort || true
)

for CONSUMER in "${CONSUMERS[@]}"; do
  info "Review LZ4 Consumer: ${CONSUMER#./}"
  
done

pass "Audit Completed"

echo ""
if [[ "$DRYRUN" -eq 1 ]]; then
  echo "--- LZ4-Upgrade Dry Run Completed: ${PATCHED} Planned, ${SKIPPED} Skipped, ${WARNED} Warnings, ${FAILED} Failed ---"
else
  echo "--- LZ4-Upgrade Completed: ${PATCHED} Successful, ${SKIPPED} Skipped, ${WARNED} Warnings, ${FAILED} Failed ---"
  # Only Suggest a Full Restore When Nothing Else was Changed Before this Script
  if [[ "$TREECLEAN" -eq 1 ]]; then
    info "Rollback: git restore --staged --worktree . && git clean -fd lib/lz4 fs/f2fs"
  else
    info "Tree was Not Clean at the Start, Review Changes With git diff Before Any Rollback"
  fi
fi

if [[ "$FAILED" -gt 0 ]]; then
  exit 1
fi
