package com.sukisu.nova.ui.util

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.InputStream
import java.util.Locale
import java.util.zip.ZipFile

/** A picked .ko or module archive staged in the app cache. */
private const val MAX_ARCHIVE_BYTES = 128L * 1024 * 1024
private const val MAX_ARCHIVE_KO_BYTES = 32 * 1024 * 1024
private const val MAX_ARCHIVE_ENTRIES = 64
private const val MAX_ARCHIVE_SCAN_BYTES = 64L * 1024 * 1024
private const val MAX_ARCHIVE_TEXT_BYTES = 256 * 1024

private val RawParamFileNames = setOf("params", "params.txt", "args", "args.txt")
private val ConfigParamFileNames = setOf("kmod.conf", "module.params")

private val PreferredScripts = setOf("post-fs-data.sh", "service.sh", "late-load.sh")

sealed class KoStageResult {
    data class Ok(val file: File, val isZip: Boolean) : KoStageResult()

    data object TooLarge : KoStageResult()

    data object Unreadable : KoStageResult()
}

/** One valid `.ko` found inside a picked module archive. */
data class KoArchiveCandidate(
    val path: String,
    val fileName: String,
    val info: KoModInfo,
    val matches: Boolean,
) {
    val vermagic: String
        get() = info.vermagic.orEmpty()

    /** Full KMI when recorded, otherwise the kernel line (e.g. `6.1`). */
    val kmi: String?
        get() = vermagicKmiOrLine(vermagic)
}

/**
 * Copies the picked document into the app cache so it can be probed and
 * installed without reopening the content URI. Zip archives may be much larger
 * than a single module, so the cap depends on the detected file type.
 */
fun stagePickedKoFile(context: Context, uri: Uri, displayName: String): KoStageResult {
    val target = File(
        context.cacheDir,
        "kmod-pick-${System.currentTimeMillis()}-${cacheSafeName(displayName, "module")}",
    )
    return try {
        val input = context.contentResolver.openInputStream(uri)
            ?: return KoStageResult.Unreadable
        input.use { stream ->
            target.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                var isZip = false
                var firstChunk = true
                while (true) {
                    val read = stream.read(buffer)
                    if (read < 0) break
                    if (firstChunk) {
                        isZip = isZipMagic(buffer, read)
                        firstChunk = false
                    }
                    total += read
                    val cap = if (isZip) MAX_ARCHIVE_BYTES else MAX_ARCHIVE_KO_BYTES.toLong()
                    if (total > cap) {
                        target.delete()
                        return KoStageResult.TooLarge
                    }
                    output.write(buffer, 0, read)
                }
                KoStageResult.Ok(target, isZip)
            }
        }
    } catch (_: Exception) {
        target.delete()
        KoStageResult.Unreadable
    }
}

/**
 * Reads every `.ko` in [archive], keeps the ones that are valid relocatable
 * modules, and marks the ones whose KMI fits [kernelRelease] (GKI) or whose
 * release matches it exactly (pre-5.10). Entry order is by path so repeated
 * scans are stable.
 */
fun scanKoArchive(archive: File, kernelRelease: String): List<KoArchiveCandidate> {
    val result = ArrayList<KoArchiveCandidate>()
    var scanned = 0L
    try {
        ZipFile(archive).use { zip ->
            val entries = zip.entries().asSequence()
                .filter { !it.isDirectory && it.name.endsWith(".ko", ignoreCase = true) }
                .sortedBy { it.name }
            for (entry in entries) {
                if (result.size >= MAX_ARCHIVE_ENTRIES) break
                if (entry.size > MAX_ARCHIVE_KO_BYTES) continue
                if (scanned >= MAX_ARCHIVE_SCAN_BYTES) break
                val bytes = zip.getInputStream(entry).use { readCapped(it) } ?: continue
                scanned += bytes.size
                val info = probeKoBytes(bytes).info ?: continue
                result += KoArchiveCandidate(
                    path = entry.name,
                    fileName = entry.name.substringAfterLast('/'),
                    info = info,
                    matches = koModuleMatchesDevice(
                        info.vermagic.orEmpty(),
                        kernelRelease,
                    ),
                )
            }
        }
    } catch (_: Exception) {
        return emptyList()
    }
    return result
}

/** Extracts [entryPath] from [archive] into the app cache. */
fun extractKoArchiveCandidate(context: Context, archive: File, entryPath: String): File? {
    return try {
        ZipFile(archive).use { zip ->
            val entry = zip.getEntry(entryPath) ?: return null
            if (entry.isDirectory) return null
            val target = File(
                context.cacheDir,
                "kmod-pick-${System.currentTimeMillis()}-" +
                    cacheSafeName(entry.name.substringAfterLast('/'), "module.ko"),
            )
            val bytes = zip.getInputStream(entry).use { readCapped(it) } ?: return null
            target.outputStream().use { output -> output.write(bytes) }
            target
        }
    } catch (_: Exception) {
        null
    }
}

/**
 * Load parameters shipped with the archive: an explicit params/config file
 * wins, then the first `insmod`/`modprobe` line that loads this module.
 */
fun readKoArchiveParams(archive: File, candidate: KoArchiveCandidate): String {
    return try {
        ZipFile(archive).use { zip ->
            val paramEntry = zip.entries().asSequence()
                .filter {
                    !it.isDirectory &&
                        (entryName(it) in RawParamFileNames ||
                            entryName(it) in ConfigParamFileNames)
                }
                .filter { it.size < 0 || it.size <= MAX_ARCHIVE_TEXT_BYTES }
                .minByOrNull { it.name.count { ch -> ch == '/' } }
            if (paramEntry != null) {
                val name = entryName(paramEntry)
                val text = zip.getInputStream(paramEntry).use { readTextCapped(it) }
                val params = if (name in RawParamFileNames) {
                    parseArchiveParamsText(text)
                } else {
                    parseConfigParamsText(text)
                }
                if (params.isNotBlank()) return params
            }

            val moduleName = canonicalArchiveModuleName(candidate)
            val scripts = zip.entries().asSequence()
                .filter { !it.isDirectory && it.name.endsWith(".sh", ignoreCase = true) }
                .filter { it.size < 0 || it.size <= MAX_ARCHIVE_TEXT_BYTES }
                .sortedWith(
                    compareBy(
                        { if (entryName(it) in PreferredScripts) 0 else 1 },
                        { it.name },
                    ),
                )
            for (entry in scripts) {
                val text = zip.getInputStream(entry).use { readTextCapped(it) }
                val params = insmodParamsFromScript(text, candidate.fileName, moduleName)
                if (params.isNotBlank()) return params
            }
            ""
        }
    } catch (_: Exception) {
        ""
    }
}

private fun entryName(entry: java.util.zip.ZipEntry): String =
    entry.name.substringAfterLast('/').lowercase(Locale.ROOT)

private fun canonicalArchiveModuleName(candidate: KoArchiveCandidate): String {
    val declared = candidate.info.name?.replace('-', '_')
    if (!declared.isNullOrBlank()) return declared
    return candidate.fileName.substringBeforeLast('.').replace('-', '_')
}

private fun readTextCapped(input: InputStream): String {
    val bytes = readCapped(input, MAX_ARCHIVE_TEXT_BYTES) ?: ByteArray(0)
    return String(bytes, Charsets.UTF_8)
}

private fun isZipMagic(buffer: ByteArray, read: Int): Boolean {
    if (read < 4) return false
    if (buffer[0] != 'P'.code.toByte() || buffer[1] != 'K'.code.toByte()) return false
    val third = buffer[2].toInt()
    val fourth = buffer[3].toInt()
    return (third == 3 && fourth == 4) ||
        (third == 5 && fourth == 6) ||
        (third == 7 && fourth == 8)
}

private fun cacheSafeName(raw: String, fallback: String): String {
    val base = raw.substringAfterLast('/').take(64)
    val cleaned = buildString {
        base.forEach { ch ->
            append(if (ch.isLetterOrDigit() || ch == '.' || ch == '_' || ch == '-') ch else '_')
        }
    }.trim('.', '_', '-')
    return cleaned.ifEmpty { fallback }
}
