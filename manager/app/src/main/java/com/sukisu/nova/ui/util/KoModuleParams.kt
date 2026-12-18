package com.sukisu.nova.ui.util

/**
 * One parameter a kernel module declares in its `.modinfo` section.
 * `parmtype=` carries the type when the kernel (or modpost) emits it, and
 * `parm=` carries the description or, on older modpost output, the type.
 */
data class KoParamInfo(
    val name: String,
    val type: String = "",
    val description: String = "",
) {
    val label: String
        get() = if (type.isBlank()) name else "$name ($type)"
}

/** Collects `parm=` / `parmtype=` entries from a `.modinfo` section. */
internal fun parseModinfoParams(entries: List<String>): List<KoParamInfo> {
    val result = LinkedHashMap<String, KoParamInfo>()
    for (entry in entries) {
        if (entry.startsWith("parm=")) {
            val body = entry.substringAfter('=').trim()
            val name = body.substringBefore(':').trim()
            if (name.isEmpty()) continue
            val description = body.substringAfter(':', "").trim()
            val existing = result[name] ?: KoParamInfo(name)
            result[name] = existing.copy(description = description)
        } else if (entry.startsWith("parmtype=")) {
            val body = entry.substringAfter('=').trim()
            val name = body.substringBefore(':').trim()
            if (name.isEmpty()) continue
            val type = body.substringAfter(':', "").trim()
            val existing = result[name] ?: KoParamInfo(name)
            result[name] = existing.copy(type = type)
        }
    }
    return result.values.toList()
}

/**
 * Reads the parameter string a package ships in a plain params file
 * (`params`, `params.txt`, `args`, `args.txt`) or a config file with a
 * `params=` / `args=` line.
 */
internal fun parseArchiveParamsText(text: String): String {
    val lines = text.lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("#") }
        .toList()
    if (lines.isEmpty()) return ""
    val explicit = lines.firstOrNull { it.startsWith("params=") || it.startsWith("args=") }
    if (explicit != null) return explicit.substringAfter('=').trim()
    return lines.joinToString(" ")
}

/**
 * Reads only the explicit `params=` / `args=` line of a config-style file, so
 * unrelated settings in the same file are not mistaken for load parameters.
 */
internal fun parseConfigParamsText(text: String): String {
    return text.lineSequence()
        .map { it.trim() }
        .firstOrNull {
            it.isNotEmpty() &&
                !it.startsWith("#") &&
                (it.startsWith("params=") || it.startsWith("args="))
        }
        ?.substringAfter('=')
        ?.trim()
        .orEmpty()
}

/**
 * Extracts the arguments a package script passes to [fileName] (insmod) or
 * [moduleName] (modprobe). Only the first matching command with arguments is
 * returned; a command without arguments yields an empty string.
 */
internal fun insmodParamsFromScript(
    script: String,
    fileName: String,
    moduleName: String,
): String {
    for (rawLine in script.lineSequence()) {
        val line = rawLine.substringBefore('#').trim()
        if (line.isEmpty()) continue
        val tokens = splitShellWords(line)
        val commandIndex = tokens.indexOfFirst { it == "insmod" || it == "modprobe" }
        if (commandIndex < 0) continue
        val targetIndex = (commandIndex + 1..tokens.lastIndex)
            .firstOrNull { !tokens[it].startsWith("-") }
            ?: continue
        val target = tokens[targetIndex]
        val targetMatches = if (tokens[commandIndex] == "insmod") {
            target.substringAfterLast('/') == fileName
        } else {
            target == moduleName || target.replace('-', '_') == moduleName
        }
        if (!targetMatches) continue
        val params = tokens.drop(targetIndex + 1)
            .takeWhile { it !in ShellOperators }
            .filter { it.isNotBlank() }
        if (params.isNotEmpty()) {
            return params.joinToString(" ") { quoteShellWord(it) }
        }
    }
    return ""
}

/** Splits one shell line into words, honoring single/double quotes and `\`. */
internal fun splitShellWords(line: String): List<String> {
    val tokens = ArrayList<String>()
    val current = StringBuilder()
    var quote: Char? = null
    var escaped = false
    var started = false

    fun flush() {
        if (started) {
            tokens += current.toString()
            current.clear()
            started = false
        }
    }

    for (ch in line) {
        when {
            escaped -> {
                current.append(ch)
                escaped = false
                started = true
            }

            ch == '\\' && quote != '\'' -> {
                escaped = true
                started = true
            }

            quote != null -> {
                if (ch == quote) quote = null else current.append(ch)
            }

            ch == '\'' || ch == '"' -> {
                quote = ch
                started = true
            }

            ch.isWhitespace() -> flush()

            else -> {
                current.append(ch)
                started = true
            }
        }
    }
    flush()
    return tokens
}

private val ShellOperators = setOf(
    ";", "&&", "||", "|", "&", ">", ">>", "<", "2>", "2>>", "2>&1",
)

private fun quoteShellWord(word: String): String =
    if (word.any { it.isWhitespace() }) {
        "\"" + word.replace("\"", "\\\"") + "\""
    } else {
        word
    }
