package com.sukisu.nova.ui.screen.kpm

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * A best-effort visual model of a KPM `ctl0` command.
 *
 * The host only publishes `name`, `usage` and `help` (see `.kpm.commands`), so the
 * usage string is parsed into a small set of templates:
 *
 *  - `a|b|c` between bare keywords becomes a choice, `[a|b]` an optional choice.
 *  - alternatives that carry arguments (`add <uid>|del <uid>`) become separate
 *    usage forms, picked with a chip row, so their fields never mix.
 *  - `<a|b|c>` becomes a value choice, `<0..7>` a slider, `<num|pid|…>` a number
 *    field and `[<value>]` an optional field.
 *  - `<flag>` becomes a switch, `[--flag]` an optional switch and
 *    `--flag <value>` a flag with its value.
 *
 * Anything the parser does not understand stays as a literal token, and the raw
 * argument editor is always available as a fallback.
 */
internal enum class KpmControlKind {
    LITERAL,
    TEXT,
    NUMBER,
    CHOICE,
    TOGGLE,
    FLAG_VALUE,
}

@Immutable
internal data class KpmControlField(
    val kind: KpmControlKind,
    val label: String = "",
    val literal: String = "",
    val optional: Boolean = false,
    val numeric: Boolean = false,
    val range: IntRange? = null,
    val options: List<String> = emptyList(),
    val flag: String = "",
    val valueLabel: String = "",
)

@Immutable
internal data class KpmFieldValue(
    val text: String = "",
    val choice: String = "",
    val checked: Boolean = false,
)

/**
 * One concrete way of writing a command. Usage strings such as
 * `target all|none|add <uid>|del <uid>` describe several command shapes, and each
 * shape needs its own field list: sharing one list would demand every alternative's
 * arguments at once.
 */
@Immutable
internal data class KpmControlVariant(
    val fields: List<KpmControlField>,
    val label: String,
    /** Replaces the command name; `enable|disable` publishes one command name. */
    val command: String? = null,
)

@Immutable
internal data class KpmControlTemplate(
    val commandName: String,
    val variants: List<KpmControlVariant>,
) {
    fun build(values: Map<Int, KpmFieldValue>, variantIndex: Int = 0): String? {
        val variant = variants.getOrNull(variantIndex) ?: variants.firstOrNull() ?: return null
        val tokens = mutableListOf(variant.command ?: commandName)
        variant.fields.forEachIndexed { index, field ->
            val value = values[index] ?: KpmFieldValue()
            when (field.kind) {
                KpmControlKind.LITERAL -> tokens += field.literal
                KpmControlKind.TEXT -> {
                    if (field.optional && !value.checked) return@forEachIndexed
                    val text = value.text.trim()
                    if (text.isEmpty()) return null
                    tokens += text
                }
                KpmControlKind.NUMBER -> {
                    if (field.optional && !value.checked) return@forEachIndexed
                    val text = value.text.trim()
                    val number = text.toIntOrNull() ?: return null
                    if (field.range != null && number !in field.range) return null
                    tokens += text
                }
                KpmControlKind.CHOICE -> {
                    if (field.optional && !value.checked) return@forEachIndexed
                    val choice = value.choice.ifBlank { field.options.firstOrNull().orEmpty() }
                    if (choice.isEmpty()) return null
                    tokens += choice
                }
                KpmControlKind.TOGGLE -> if (value.checked) tokens += field.flag
                KpmControlKind.FLAG_VALUE -> {
                    if (field.optional && !value.checked) return@forEachIndexed
                    tokens += field.flag
                    when {
                        field.options.isNotEmpty() -> {
                            val choice = value.choice.ifBlank { field.options.firstOrNull().orEmpty() }
                            if (choice.isEmpty()) return null
                            tokens += choice
                        }
                        field.numeric -> {
                            val text = value.text.trim()
                            val number = text.toIntOrNull() ?: return null
                            if (field.range != null && number !in field.range) return null
                            tokens += text
                        }
                        else -> {
                            val text = value.text.trim()
                            if (text.isEmpty()) return null
                            tokens += text
                        }
                    }
                }
            }
        }
        return tokens.joinToString(" ")
    }
}

/**
 * Editor state for one [KpmControlTemplate]. Values are keyed by field index and
 * kept per usage form, so switching forms and coming back keeps what was typed.
 */
@Stable
internal class KpmControlFormState(
    val template: KpmControlTemplate,
    initialArgs: String,
) {
    private val variantValues = mutableListOf<MutableMap<Int, KpmFieldValue>>()

    var variantIndex by mutableStateOf(0)
        private set

    val variant: KpmControlVariant
        get() = template.variants[variantIndex.coerceIn(0, template.variants.lastIndex.coerceAtLeast(0))]

    val fields: List<KpmControlField> get() = variant.fields

    init {
        template.variants.forEach { variantValues.add(mutableStateMapOf<Int, KpmFieldValue>()) }
        load(initialArgs)
    }

    fun value(index: Int): KpmFieldValue =
        variantValues.getOrNull(variantIndex)?.get(index) ?: KpmFieldValue()

    fun updateText(index: Int, text: String) {
        values()[index] = value(index).copy(text = text)
    }

    fun updateChoice(index: Int, choice: String) {
        values()[index] = value(index).copy(choice = choice)
    }

    fun updateChecked(index: Int, checked: Boolean) {
        values()[index] = value(index).copy(checked = checked)
    }

    /** Switch to another usage form; its fields keep whatever was typed there. */
    fun selectVariant(index: Int) {
        if (index in template.variants.indices) variantIndex = index
    }

    fun compose(): String? = template.build(values(), variantIndex)

    /** Reset every form and apply the tokens from [args] where they match. */
    fun load(args: String) {
        template.variants.indices.forEach { reset(it) }
        val tokens = argumentTokens(args)
        if (tokens.isEmpty()) {
            variantIndex = 0
            return
        }
        val head = tokens.firstOrNull()
        val known = head == template.commandName || template.variants.any { it.command == head }
        val body = if (known) tokens.drop(1) else tokens

        var best = 0
        var bestScore = Int.MIN_VALUE
        template.variants.forEachIndexed { index, variant ->
            val score = (if (variant.command != null && variant.command == head) 8 else 0) +
                walk(variant.fields, body, into = null)
            if (score > bestScore) {
                bestScore = score
                best = index
            }
        }
        variantIndex = best
        walk(template.variants[best].fields, body, into = variantValues[best])
    }

    private fun values(): MutableMap<Int, KpmFieldValue> = variantValues[variantIndex]

    private fun reset(index: Int) {
        val map = variantValues[index]
        map.clear()
        template.variants[index].fields.forEachIndexed { fieldIndex, field ->
            map[fieldIndex] = when (field.kind) {
                KpmControlKind.CHOICE -> KpmFieldValue(
                    choice = field.options.firstOrNull().orEmpty(),
                    checked = !field.optional,
                )
                KpmControlKind.NUMBER -> KpmFieldValue(
                    text = field.range?.first?.toString() ?: if (field.optional) "0" else "",
                    checked = !field.optional,
                )
                KpmControlKind.TOGGLE -> KpmFieldValue(checked = false)
                else -> KpmFieldValue(checked = !field.optional)
            }
        }
    }

    /**
     * Walk [fields] against [tokens]. Returns a match score (literals and known
     * choices score higher than free values) and, when [into] is not null, the
     * parsed values. Used both to pick the usage form of stored arguments and to
     * fill the form from them.
     */
    private fun walk(
        fields: List<KpmControlField>,
        tokens: List<String>,
        into: MutableMap<Int, KpmFieldValue>?,
    ): Int {
        var cursor = 0
        var score = 0
        fields.forEachIndexed { index, field ->
            fun put(value: KpmFieldValue) {
                into?.put(index, value)
            }
            when (field.kind) {
                KpmControlKind.LITERAL -> {
                    if (tokens.getOrNull(cursor) == field.literal) {
                        cursor++
                        score += 2
                    }
                }
                KpmControlKind.TOGGLE -> {
                    if (tokens.getOrNull(cursor) == field.flag) {
                        cursor++
                        score += 2
                        put(KpmFieldValue(checked = true))
                    }
                }
                KpmControlKind.FLAG_VALUE -> {
                    if (tokens.getOrNull(cursor) == field.flag) {
                        cursor++
                        score += 2
                        val next = tokens.getOrNull(cursor)
                        if (next != null && !next.startsWith("-")) {
                            cursor++
                            score++
                            put(KpmFieldValue(text = next, choice = next, checked = true))
                        } else {
                            put(KpmFieldValue(checked = true))
                        }
                    }
                }
                KpmControlKind.TEXT, KpmControlKind.NUMBER -> {
                    val next = tokens.getOrNull(cursor)
                    if (next != null && !next.startsWith("-")) {
                        cursor++
                        score++
                        put(KpmFieldValue(text = next, checked = true))
                    }
                }
                KpmControlKind.CHOICE -> {
                    val next = tokens.getOrNull(cursor)
                    if (next != null && !next.startsWith("-")) {
                        cursor++
                        if (field.options.isEmpty() || next in field.options) score++
                        put(KpmFieldValue(choice = next, checked = true))
                    }
                }
            }
        }
        return score
    }
}

// ---------------------------------------------------------------------------
// Usage parsing
// ---------------------------------------------------------------------------

/** Raw item of a usage string; `[...]` keeps its own branch list. */
private sealed interface UsageToken {
    data class Word(val text: String) : UsageToken
    data class Value(val content: String) : UsageToken
    data class Optional(val branches: List<List<UsageToken>>) : UsageToken

    /** A run of keyword alternatives (`on|off`) that must stay side by side. */
    data class Choices(val options: List<String>) : UsageToken
    data object Pipe : UsageToken
}

private const val MAX_VARIANTS = 32

private val usageArgumentRegex = Regex("\"[^\"]*\"|'[^']*'|\\S+")
private val numericRangeRegex = Regex("^(-?\\d+)\\s*(?:\\.\\.|-|~)\\s*(-?\\d+)$")

private val numericWords = setOf(
    "num", "count", "size", "len", "length", "level", "port", "pid", "uid", "gid",
    "ms", "timeout", "delay", "second", "seconds", "minute", "minutes", "byte",
    "bytes", "index", "id", "idx", "offset", "pos", "slot", "cpu", "step", "retry",
    "retries", "fd", "seq", "depth", "gen", "generation", "errno", "signal", "sig", "code",
)

/**
 * Words that look like a value even though nothing marks them as one. Only used
 * for a bare word inside `[ ... ]`, where `[offset]` is a value while `[reset]`
 * is a keyword switch.
 */
private val valueWords = setOf(
    "path", "json", "file", "dir", "name", "key", "value", "val", "text", "url", "host",
    "msg", "message", "arg", "args", "pattern", "expr", "reason", "caller", "target",
    "default", "pkg", "package", "data", "buf", "str", "string", "cmd", "command",
)

internal fun parseKpmControlTemplate(command: KpmCommand): KpmControlTemplate {
    val usage = command.usage.ifBlank { command.name }.trim()
    val items = scanUsage(usage, 0, null).first
    val first = items.firstOrNull()
    val commandName = (first as? UsageToken.Word)?.text ?: command.name
    val topBranches = splitBranches(items)

    // `enable|disable`: the alternatives are command names, not arguments, and the
    // catalog only lists the first one. Keep them as separate forms.
    if (topBranches.size > 1 && topBranches.all { it.singleOrNull() is UsageToken.Word }) {
        val variants = topBranches.map { branch ->
            val word = (branch.single() as UsageToken.Word).text
            KpmControlVariant(fields = emptyList(), label = word, command = word)
        }
        return KpmControlTemplate(command.name, variants)
    }

    // The command token repeats inside later alternatives (`uid … | uid set …`);
    // drop it once so it is not emitted twice.
    val commandToken = UsageToken.Word(commandName)
    var body = if (first is UsageToken.Word) items.drop(1) else items
    var branches = splitBranches(body).map { branch ->
        if (branch.firstOrNull() == commandToken) branch.drop(1) else branch
    }.filter { it.isNotEmpty() }
    branches = mergeTrailingKeywords(branches)

    val fieldLists: List<List<KpmControlField>> = when {
        branches.isEmpty() -> listOf(emptyList())
        branches.size == 1 -> expandSequence(branches.single())
        branches.all { it.singleOrNull() is UsageToken.Word } ->
            listOf(listOf(choiceField(branches.map { (it.single() as UsageToken.Word).text }, optional = false)))
        else -> branches.flatMap { expandSequence(it) }
    }

    val variants = fieldLists.take(MAX_VARIANTS).map { fields ->
        KpmControlVariant(fields = mergeFlagValues(fields), label = variantLabel(commandName, fields))
    }
    return KpmControlTemplate(
        commandName = commandName,
        variants = variants.ifEmpty { listOf(KpmControlVariant(emptyList(), commandName)) },
    )
}

/**
 * Read a usage string into tokens. `|` separates alternatives at this level, but
 * inside `< ... >` it separates values and stays part of the placeholder.
 */
private fun scanUsage(text: String, start: Int, terminator: Char?): Pair<List<UsageToken>, Int> {
    val items = mutableListOf<UsageToken>()
    val buffer = StringBuilder()

    fun flush() {
        if (buffer.isNotEmpty()) {
            items += UsageToken.Word(buffer.toString())
            buffer.clear()
        }
    }

    var index = start
    while (index < text.length) {
        val char = text[index]
        when {
            terminator != null && char == terminator -> {
                flush()
                return items to (index + 1)
            }
            char == '[' -> {
                flush()
                val (inner, next) = scanUsage(text, index + 1, ']')
                items += UsageToken.Optional(splitBranches(inner))
                index = next
            }
            char == '<' -> {
                flush()
                val (inner, next) = scanUsage(text, index + 1, '>')
                val content = inner.filterIsInstance<UsageToken.Word>().joinToString(" ") { it.text }
                items += UsageToken.Value(content)
                index = next
            }
            char == '>' -> index++
            char == '|' -> {
                if (terminator == '>') {
                    buffer.append(char)
                } else {
                    flush()
                    items += UsageToken.Pipe
                }
                index++
            }
            char.isWhitespace() -> {
                flush()
                index++
            }
            else -> {
                buffer.append(char)
                index++
            }
        }
    }
    flush()
    return items to index
}

private fun splitBranches(items: List<UsageToken>): List<List<UsageToken>> {
    if (items.isEmpty()) return emptyList()
    val branches = mutableListOf<MutableList<UsageToken>>()
    branches.add(mutableListOf())
    items.forEach { item ->
        if (item is UsageToken.Pipe) {
            branches.add(mutableListOf())
        } else {
            branches.last().add(item)
        }
    }
    return branches.filter { it.isNotEmpty() }
}

/**
 * Fold `log on|off` into `log (on|off)`: the trailing keywords describe one slot,
 * not two whole commands. Without this the second alternative would lose the
 * shared prefix (`syscall <family> off`).
 */
private fun mergeTrailingKeywords(branches: List<List<UsageToken>>): List<List<UsageToken>> {
    if (branches.size < 2) return branches
    val merged = mutableListOf<List<UsageToken>>()
    var index = 0
    while (index < branches.size) {
        var current = branches[index]
        while (true) {
            val last = current.lastOrNull() as? UsageToken.Word ?: break
            if (current.size < 2 || last.text.startsWith("-")) break
            val options = mutableListOf(last.text)
            var next = index + 1
            while (next < branches.size) {
                val word = branches[next].singleOrNull() as? UsageToken.Word ?: break
                if (word.text.startsWith("-")) break
                options += word.text
                next++
            }
            if (options.size < 2) break
            current = current.dropLast(1) + UsageToken.Choices(options)
            index = next - 1
        }
        merged += current
        index++
    }
    return merged
}

/** Expand one alternative into every field list it can produce. */
private fun expandSequence(items: List<UsageToken>): List<List<KpmControlField>> {
    var results: List<List<KpmControlField>> = listOf(emptyList())
    items.forEach { item ->
        when (item) {
            is UsageToken.Word -> results = results.map { it + literalField(item.text) }
            is UsageToken.Value -> results = results.map { it + valueField(item.content) }
            is UsageToken.Choices -> results = results.map { it + choiceField(item.options, optional = false) }
            is UsageToken.Optional -> {
                val simple = optionalFields(item.branches)
                if (simple != null) {
                    results = results.map { it + simple }
                } else {
                    val alternatives = expandAlternatives(item.branches) + listOf(emptyList())
                    results = results.flatMap { prefix -> alternatives.map { prefix + it } }
                }
            }
            UsageToken.Pipe -> Unit
        }
    }
    return results
}

private fun expandAlternatives(branches: List<List<UsageToken>>): List<List<KpmControlField>> {
    val merged = mergeTrailingKeywords(branches)
    return when {
        merged.isEmpty() -> listOf(emptyList())
        merged.size == 1 -> expandSequence(merged.single())
        merged.all { it.singleOrNull() is UsageToken.Word } ->
            listOf(listOf(choiceField(merged.map { (it.single() as UsageToken.Word).text }, optional = false)))
        else -> merged.flatMap { expandSequence(it) }
    }
}

/** Collapse a `[ ... ]` group that is a single switch or a keyword choice. */
private fun optionalFields(branches: List<List<UsageToken>>): List<KpmControlField>? {
    if (branches.isEmpty()) return null
    if (branches.size == 1) {
        val branch = branches.single()
        val item = branch.singleOrNull() ?: return null
        return when (item) {
            is UsageToken.Word -> when {
                item.text.startsWith("-") -> listOf(toggleField(item.text, optional = true))
                isValueWord(item.text) -> listOf(valueField(item.text, optional = true))
                else -> listOf(toggleField(item.text, optional = true))
            }
            is UsageToken.Value -> listOf(valueField(item.content, optional = true))
            else -> null
        }
    }
    if (branches.all { it.singleOrNull() is UsageToken.Word }) {
        val options = branches.map { (it.single() as UsageToken.Word).text }
        return listOf(choiceField(options, optional = true))
    }
    return null
}

private fun literalField(text: String): KpmControlField =
    KpmControlField(kind = KpmControlKind.LITERAL, literal = text)

/**
 * Pair a required `--flag` with the value that follows it, so the visual form
 * shows one row (`--flag` + a field) instead of a fixed token plus a loose box.
 */
private fun mergeFlagValues(fields: List<KpmControlField>): List<KpmControlField> {
    if (fields.none { it.kind == KpmControlKind.LITERAL && it.literal.startsWith("-") }) return fields
    val merged = mutableListOf<KpmControlField>()
    var index = 0
    while (index < fields.size) {
        val literal = fields[index]
        val value = fields.getOrNull(index + 1)
        val pairsWithValue = value != null && !value.optional && value.kind in FLAG_VALUE_KINDS
        if (literal.kind == KpmControlKind.LITERAL && literal.literal.startsWith("-") &&
            !literal.literal.contains('=') && pairsWithValue
        ) {
            merged += value.copy(
                kind = KpmControlKind.FLAG_VALUE,
                flag = literal.literal,
                label = literal.literal.trimStart('-'),
                optional = false,
            )
            index += 2
        } else {
            merged += literal
            index++
        }
    }
    return merged
}

private val FLAG_VALUE_KINDS = setOf(KpmControlKind.TEXT, KpmControlKind.NUMBER, KpmControlKind.CHOICE)

private fun toggleField(flag: String, optional: Boolean): KpmControlField =
    KpmControlField(
        kind = KpmControlKind.TOGGLE,
        label = flag.trimStart('-'),
        flag = flag,
        optional = optional,
    )

private fun choiceField(options: List<String>, optional: Boolean): KpmControlField =
    KpmControlField(
        kind = KpmControlKind.CHOICE,
        label = options.joinToString("/"),
        optional = optional,
        options = options,
        valueLabel = options.joinToString("|"),
    )

private fun valueField(content: String, optional: Boolean = false): KpmControlField {
    val text = content.trim()
    val options = text.split('|').map { it.trim() }.filter { it.isNotEmpty() }
    if (options.size >= 2) {
        return KpmControlField(
            kind = KpmControlKind.CHOICE,
            label = options.joinToString("/"),
            optional = optional,
            options = options,
            valueLabel = text,
        )
    }
    numericInfo(text)?.let { (numeric, range) ->
        return KpmControlField(
            kind = KpmControlKind.NUMBER,
            label = text,
            optional = optional,
            numeric = numeric,
            range = range,
            valueLabel = text,
        )
    }
    return KpmControlField(
        kind = KpmControlKind.TEXT,
        label = text,
        optional = optional,
        valueLabel = text,
    )
}

/**
 * `0..7` becomes a slider range, a numeric placeholder becomes a plain number
 * field. Returns null when the placeholder holds free-form text.
 */
private fun numericInfo(content: String): Pair<Boolean, IntRange?>? {
    if (content.isEmpty()) return null
    numericRangeRegex.matchEntire(content)?.let { match ->
        val start = match.groupValues[1].toIntOrNull()
        val end = match.groupValues[2].toIntOrNull()
        if (start != null && end != null && start <= end) return true to (start..end)
        return null
    }
    if (content.endsWith("...")) return null
    return if (content.lowercase() in numericWords) true to null else null
}

private fun isValueWord(word: String): Boolean {
    val lower = word.lowercase()
    return lower in numericWords || lower in valueWords || word.endsWith("...")
}

private fun variantLabel(commandName: String, fields: List<KpmControlField>): String {
    val literals = fields.filter { it.kind == KpmControlKind.LITERAL }.map { it.literal }
    return (listOf(commandName) + literals).joinToString(" ")
}

private fun argumentTokens(value: String): List<String> =
    usageArgumentRegex.findAll(value).map { unquote(it.value) }.toList()

/**
 * First token of an argument string, used to line the visual command picker up
 * with the command a module was saved with (`kpm list` publishes `args`).
 */
internal fun kpmFirstArgumentToken(value: String): String? =
    argumentTokens(value).firstOrNull()

private fun unquote(value: String): String {
    if (value.length >= 2) {
        val first = value.first()
        if ((first == '"' || first == '\'') && value.last() == first) {
            return value.substring(1, value.length - 1)
        }
    }
    return value
}
