package com.sukisu.nova.ui.util

import android.content.Context
import android.net.Uri
import com.sukisu.nova.core.tasks.BootKernelVersion
import com.sukisu.nova.parseKernelVersion
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream

/** Kernel modules are small; refuse to slurp a mistyped huge file. */
private const val MAX_KO_BYTES = 32 * 1024 * 1024

/** A relocatable ELF object (`e_type`). Offset 16 in a 64-bit ELF header. */
private const val ELF_TYPE_REL = 1

private const val ELF_MACHINE_AARCH64 = 0xB7
private const val ELF_MACHINE_X86_64 = 0x3E

/**
 * The `.modinfo` entries the kernel module installer needs. `name` and
 * `vermagic` are null when the module does not declare them; the arrays are
 * empty in the same situation.
 */
data class KoModInfo(
    val name: String?,
    val vermagic: String?,
    val depends: List<String>,
    val softdep: List<String>,
    val params: List<KoParamInfo> = emptyList(),
)

/** Why a selected file cannot be used as a kernel module. */
enum class KoProbeFailure {
    /** The URI/file could not be opened. */
    UNREADABLE,

    /** The file is empty. */
    EMPTY,

    /** The file exceeds [MAX_KO_BYTES]. */
    TOO_LARGE,

    /** Missing the ELF magic or too short to hold a header. */
    NOT_ELF,

    /** ELF32 or big-endian: Android kernels load ELF64 little-endian only. */
    NOT_64BIT_LE,

    /** A shared object/executable rather than a relocatable kernel module. */
    NOT_RELOCATABLE,

    /** Neither AArch64 nor x86-64. */
    UNSUPPORTED_ARCH,
}

data class KoProbeResult(
    val info: KoModInfo? = null,
    val failure: KoProbeFailure? = null,
) {
    val isValid: Boolean get() = info != null
}

/**
 * Reads the `.modinfo` metadata of a kernel module. Returns null for anything
 * that is not a readable 64-bit little-endian relocatable ELF.
 */
fun readKoModInfo(context: Context, uri: Uri): KoModInfo? = probeKoModule(context, uri).info

fun readKoModInfo(file: File): KoModInfo? = probeKoModule(file).info

/**
 * Kernel release recorded in a kernel module's `.modinfo` section
 * (`vermagic=<release> ...`), i.e. the `uname -r` it was built against.
 */
fun readKoVermagic(context: Context, uri: Uri): String? = readKoModInfo(context, uri)?.vermagic

fun readKoVermagic(file: File): String? = readKoModInfo(file)?.vermagic

/**
 * Parses a kernel module and reports exactly why it was rejected, so the
 * installer dialog can show a useful warning instead of a generic failure.
 */
fun probeKoModule(context: Context, uri: Uri): KoProbeResult {
    return try {
        val input = context.contentResolver.openInputStream(uri)
            ?: return KoProbeResult(failure = KoProbeFailure.UNREADABLE)
        val bytes = input.use { readCapped(it) }
        when {
            // readCapped only returns null when the file exceeds the cap.
            bytes == null -> KoProbeResult(failure = KoProbeFailure.TOO_LARGE)
            bytes.isEmpty() -> KoProbeResult(failure = KoProbeFailure.EMPTY)
            else -> probeKoBytes(bytes)
        }
    } catch (_: Exception) {
        KoProbeResult(failure = KoProbeFailure.UNREADABLE)
    }
}

fun probeKoModule(file: File): KoProbeResult = try {
    when {
        !file.isFile -> KoProbeResult(failure = KoProbeFailure.UNREADABLE)
        file.length() <= 0 -> KoProbeResult(failure = KoProbeFailure.EMPTY)
        file.length() > MAX_KO_BYTES.toLong() -> KoProbeResult(failure = KoProbeFailure.TOO_LARGE)
        else -> probeKoBytes(file.readBytes())
    }
} catch (_: Exception) {
    KoProbeResult(failure = KoProbeFailure.UNREADABLE)
}

/** Reads at most [limit]; null when the stream is larger. */
internal fun readCapped(input: InputStream, limit: Int = MAX_KO_BYTES): ByteArray? {
    val output = ByteArrayOutputStream()
    val chunk = ByteArray(64 * 1024)
    var total = 0
    while (true) {
        val read = input.read(chunk)
        if (read < 0) break
        total += read
        if (total > limit) return null
        output.write(chunk, 0, read)
    }
    return output.toByteArray()
}

/**
 * The release part of a vermagic starts with the build's `uname -r`. A prefix
 * match is accepted because a running release can carry extra suffixes.
 */
fun vermagicMatchesKernel(vermagic: String, kernelRelease: String): Boolean {
    val release = vermagic.substringBefore(' ').trim()
    if (release.isEmpty() || kernelRelease.isBlank()) return false
    return release == kernelRelease || kernelRelease.startsWith(release)
}

/** `5.10.198-android13-8-...` -> `android13-5.10`; null without an android tag. */
private val KmiInVermagic = Regex("""(\d+\.\d+)(?:\S+)?(android\d+)(?:-(\d+))?""")

/**
 * KMI encoded in a kernel release or vermagic, or null when the string has no
 * `androidN` tag. Non-GKI kernels (below 5.10) never carry one. KMIs split per
 * generation (6.18 -> kg5/kg6) use the same rule as ksud's format_kmi.
 */
fun vermagicKmi(vermagic: String): String? {
    val release = vermagic.substringBefore(' ').trim()
    if (release.isEmpty()) return null
    val match = KmiInVermagic.find(release) ?: return null
    return BootKernelVersion.formatKmi(
        match.groupValues[2],
        match.groupValues[1],
        match.groupValues[3].toIntOrNull(),
    )
}

/** Major.minor of the release in a vermagic, e.g. `6.1.75-...` -> `6.1`. */
fun vermagicKernelLine(vermagic: String): String? {
    val release = vermagic.substringBefore(' ').trim()
    if (release.isEmpty()) return null
    val version = parseKernelVersion(release)
    if (version.major < 0 || version.patchLevel < 0) return null
    return "${version.major}.${version.patchLevel}"
}

/**
 * KMI when the module records one (`android14-6.1`), otherwise just its kernel
 * line (`6.1`); not every kernel module carries a complete KMI.
 */
fun vermagicKmiOrLine(vermagic: String): String? =
    vermagicKmi(vermagic) ?: vermagicKernelLine(vermagic)

/**
 * Whether a module fits the running kernel. GKI kernels (5.10+) require the
 * module's KMI when it records one; modules without the android tag fall back
 * to matching the kernel line (e.g. a 6.1 module on android14-6.1). Pre-5.10
 * vendor kernels have no KMI, so the exact build release remains the only
 * match there.
 */
fun koModuleMatchesDevice(vermagic: String, kernelRelease: String): Boolean {
    if (vermagicMatchesKernel(vermagic, kernelRelease)) return true
    if (!parseKernelVersion(kernelRelease).isGKI()) return false
    val deviceKmi = vermagicKmi(kernelRelease) ?: return false
    val moduleKmi = vermagicKmi(vermagic)
    if (moduleKmi != null) return moduleKmi == deviceKmi
    return vermagicKernelLine(vermagic) == deviceKmi.substringAfter('-')
}

internal fun probeKoBytes(bytes: ByteArray): KoProbeResult {
    if (bytes.size > MAX_KO_BYTES) return KoProbeResult(failure = KoProbeFailure.TOO_LARGE)
    if (bytes.size < 0x40) return KoProbeResult(failure = KoProbeFailure.NOT_ELF)
    if (bytes[0] != 0x7f.toByte() || bytes[1] != 'E'.code.toByte() ||
        bytes[2] != 'L'.code.toByte() || bytes[3] != 'F'.code.toByte()
    ) {
        return KoProbeResult(failure = KoProbeFailure.NOT_ELF)
    }
    // ELFCLASS64 + ELFDATA2LSB.
    if (bytes[4].toInt() != 2 || bytes[5].toInt() != 1) {
        return KoProbeResult(failure = KoProbeFailure.NOT_64BIT_LE)
    }

    fun u16(offset: Int): Int {
        if (offset < 0 || offset + 2 > bytes.size) return -1
        return (bytes[offset].toInt() and 0xff) or
            ((bytes[offset + 1].toInt() and 0xff) shl 8)
    }

    fun u32(offset: Int): Long {
        if (offset < 0 || offset + 4 > bytes.size) return -1
        return (bytes[offset].toLong() and 0xff) or
            ((bytes[offset + 1].toLong() and 0xff) shl 8) or
            ((bytes[offset + 2].toLong() and 0xff) shl 16) or
            ((bytes[offset + 3].toLong() and 0xff) shl 24)
    }

    fun u64(offset: Int): Long {
        if (offset < 0 || offset + 8 > bytes.size) return -1
        var value = 0L
        for (i in 7 downTo 0) value = (value shl 8) or (bytes[offset + i].toLong() and 0xff)
        return value
    }

    if (u16(16) != ELF_TYPE_REL) return KoProbeResult(failure = KoProbeFailure.NOT_RELOCATABLE)
    val machine = u16(18)
    if (machine != ELF_MACHINE_AARCH64 && machine != ELF_MACHINE_X86_64) {
        return KoProbeResult(failure = KoProbeFailure.UNSUPPORTED_ARCH)
    }

    val sectionTableOffset = u64(0x28)
    val sectionEntrySize = u16(0x3a)
    val sectionCount = u16(0x3c)
    val sectionNamesIndex = u16(0x3e)
    if (sectionTableOffset <= 0 || sectionEntrySize < 64 || sectionCount <= 0 ||
        sectionNamesIndex < 0 || sectionNamesIndex >= sectionCount ||
        sectionTableOffset + sectionEntrySize.toLong() * sectionCount > bytes.size
    ) {
        // A valid module always carries a section table; refuse to guess.
        return KoProbeResult(failure = KoProbeFailure.NOT_RELOCATABLE)
    }

    fun sectionHeader(index: Int): Int = (sectionTableOffset + index.toLong() * sectionEntrySize).toInt()
    fun sectionOffset(index: Int): Long = u64(sectionHeader(index) + 24)
    fun sectionSize(index: Int): Long = u64(sectionHeader(index) + 32)

    val namesOffset = sectionOffset(sectionNamesIndex)
    val namesSize = sectionSize(sectionNamesIndex)
    if (namesOffset < 0 || namesSize <= 0 || namesOffset + namesSize > bytes.size) {
        return KoProbeResult(failure = KoProbeFailure.NOT_RELOCATABLE)
    }

    fun sectionName(nameOffset: Long): String? {
        if (nameOffset < 0 || nameOffset >= namesSize) return null
        val start = (namesOffset + nameOffset).toInt()
        val limit = (namesOffset + namesSize).toInt()
        var end = start
        while (end < limit && bytes[end] != 0.toByte()) end++
        return String(bytes, start, end - start, Charsets.UTF_8)
    }

    var name: String? = null
    var vermagic: String? = null
    val depends = ArrayList<String>()
    val softdep = ArrayList<String>()
    val paramEntries = ArrayList<String>()

    for (index in 0 until sectionCount) {
        if (sectionName(u32(sectionHeader(index))) != ".modinfo") continue
        val offset = sectionOffset(index)
        val size = sectionSize(index)
        if (offset < 0 || size <= 0 || offset + size > bytes.size) {
            return KoProbeResult(failure = KoProbeFailure.NOT_RELOCATABLE)
        }
        var start = offset.toInt()
        val end = start + size.toInt()
        while (start < end) {
            var stop = start
            while (stop < end && bytes[stop] != 0.toByte()) stop++
            val entry = String(bytes, start, stop - start, Charsets.UTF_8)
            when {
                entry.startsWith("name=") ->
                    name = entry.substringAfter('=').trim().ifEmpty { null }

                entry.startsWith("vermagic=") ->
                    vermagic = entry.substringAfter('=').trim().ifEmpty { null }

                entry.startsWith("depends=") ->
                    depends += splitModinfoNames(entry.substringAfter('='))

                entry.startsWith("softdep=") ->
                    softdep += parseSoftdep(entry.substringAfter('='))

                entry.startsWith("parm=") || entry.startsWith("parmtype=") ->
                    paramEntries += entry
            }
            start = stop + 1
        }
        break
    }

    return KoProbeResult(
        info = KoModInfo(
            name = name,
            vermagic = vermagic,
            depends = depends.distinct(),
            softdep = softdep.distinct(),
            params = parseModinfoParams(paramEntries),
        ),
    )
}

private fun splitModinfoNames(value: String): List<String> =
    value.split(',', ' ', '\t')
        .map { it.trim() }
        .filter { it.isNotEmpty() }

/**
 * `softdep=` is written as `pre: foo bar post: baz`. The order markers are
 * not module names, so drop any token ending in `:` and keep the rest.
 */
private fun parseSoftdep(value: String): List<String> =
    value.split(',', ' ', '\t')
        .map { it.trim().trimEnd(',') }
        .filter { it.isNotEmpty() && !it.endsWith(':') }
