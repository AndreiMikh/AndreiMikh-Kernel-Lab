package com.sukisu.nova.ui.screen.kernelmodules

import androidx.compose.runtime.Immutable
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.Locale

/** Directory ksud owns for loose kernel modules. */
internal const val KMOD_DIR = "/data/adb/kmods"

/** How a module is handed to the kernel. Matches `ksud kmod --method`. */
@Serializable
enum class KmodLoadMethod {
    @SerialName("ksud")
    KSUD,

    @SerialName("system")
    SYSTEM,

    @SerialName("custom")
    CUSTOM;

    val id: String
        get() = when (this) {
            KSUD -> "ksud"
            SYSTEM -> "system"
            CUSTOM -> "custom"
        }
}

/** Boot stage at which ksud loads the module. */
@Serializable
enum class KmodBootStage {
    @SerialName("off")
    OFF,

    @SerialName("post-fs-data")
    POST_FS_DATA,

    @SerialName("service")
    SERVICE;

    val id: String
        get() = when (this) {
            OFF -> "off"
            POST_FS_DATA -> "post-fs-data"
            SERVICE -> "service"
        }
}

/** Where ksud read the active kernel module blacklist from. */
@Serializable
enum class KmodBlockedSource {
    @SerialName("sysfs")
    SYSFS,

    @SerialName("cmdline")
    CMDLINE,

    @SerialName("none")
    NONE,
}

/** One module managed by ksud, mirrored from `ksud kmod list`. */
@Immutable
@Serializable
data class KmodEntry(
    val name: String,
    val file: String = "",
    val vermagic: String = "",
    val depends: List<String> = emptyList(),
    val softdep: List<String> = emptyList(),
    val method: KmodLoadMethod = KmodLoadMethod.KSUD,
    val command: String = "",
    val params: String = "",
    val bootStage: KmodBootStage = KmodBootStage.OFF,
    val installedAt: Long = 0,
)

@Immutable
data class KmodManifest(
    val version: Int = 1,
    val modules: List<KmodEntry> = emptyList(),
)

@Immutable
data class KmodFileInfo(
    val size: Long,
    val modifiedAt: Long,
)

@Immutable
@Serializable
data class KmodLoadedModule(
    val name: String,
    val size: Long = 0,
    val refCount: Int = 0,
    val usedBy: List<String> = emptyList(),
)

@Immutable
@Serializable
data class KmodListModule(
    val entry: KmodEntry,
    val size: Long = 0,
    val modifiedAt: Long = 0,
    val loaded: Boolean = false,
    val filePresent: Boolean = false,
    val log: String = "",
)

/** JSON contract printed by `ksud kmod list`. */
@Immutable
@Serializable
data class KmodListResponse(
    val storage: String = KMOD_DIR,
    val kernelRelease: String = "",
    val manifestReadable: Boolean = true,
    val modules: List<KmodListModule> = emptyList(),
    val loaded: List<KmodLoadedModule> = emptyList(),
    val blocked: List<String> = emptyList(),
    val blockedSource: KmodBlockedSource = KmodBlockedSource.NONE,
    val blockedBySukisu: List<String> = emptyList(),
    val modulesDep: String = "",
    val dependencyDir: String? = null,
    val dependencyAvailable: Boolean = false,
)

/** JSON contract printed by the mutating `ksud kmod` commands. */
@Immutable
@Serializable
data class KmodCommandOutcome(
    val ok: Boolean = true,
    val message: String? = null,
    val rebootRequired: Boolean = false,
)

/**
 * Everything the page knows after one `ksud kmod list`. The manifest is ksud's
 * list; [loaded] and [systemDeps] describe the running kernel.
 */
@Immutable
data class KmodSnapshot(
    val kernelRelease: String,
    val ksudPath: String?,
    val manifest: KmodManifest,
    val manifestReadable: Boolean,
    val loaded: Map<String, KmodLoadedModule>,
    val blocked: List<String> = emptyList(),
    val blockedSource: KmodBlockedSource = KmodBlockedSource.NONE,
    val blockedBySukisu: Set<String> = emptySet(),
    val systemDeps: Map<String, List<String>>,
    val depDir: String?,
    val depAvailable: Boolean,
    val files: Map<String, KmodFileInfo>,
    val logs: Map<String, String>,
)

@Immutable
data class KmodManagedItem(
    val entry: KmodEntry,
    val loaded: Boolean,
    val filePresent: Boolean,
    val sizeBytes: Long,
    val modifiedAt: Long,
    val bootLog: String?,
)

@Immutable
data class KmodUnmanagedItem(
    val module: KmodLoadedModule,
    val dependents: List<String>,
    /** Listed in the system modules.dep, so it is hidden by default. */
    val system: Boolean = false,
)

/**
 * Loaded modules that belong to SukiSU itself rather than to this page's
 * manifest. They get their own section so the unmanaged list stays clean.
 * `KernelPatchModule` is the reference implementation's name for the KPM host,
 * which is shipped as `kpm-<kmi>.ko` but registers under its project name.
 */
private val KmodSelfModuleNames = setOf("kernelsu", "kpm", "KernelPatchModule")

@Immutable
data class KmodSelfItem(
    val module: KmodLoadedModule,
    val dependents: List<String>,
)

/** One row of the flattened dependency tree. */
@Immutable
data class KmodChainNode(
    val name: String,
    val depth: Int,
    val loaded: Boolean,
    val managed: Boolean,
    val system: Boolean,
    val cycle: Boolean,
)

internal val KmodJson: Json = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
    encodeDefaults = true
}

internal fun decodeKmodList(raw: String): KmodListResponse? = runCatching {
    KmodJson.decodeFromString(KmodListResponse.serializer(), raw.trim())
}.getOrNull()

internal fun decodeKmodCommandOutcome(raw: String?): KmodCommandOutcome? {
    val text = raw?.trim().orEmpty()
    if (text.isEmpty()) return null
    return runCatching {
        KmodJson.decodeFromString(KmodCommandOutcome.serializer(), text)
    }.getOrNull()
}

internal fun KmodListResponse.toSnapshot(ksudPath: String?): KmodSnapshot {
    val entries = modules.map { it.entry }
    val files = modules
        .filter { it.filePresent }
        .associate { it.entry.name to KmodFileInfo(it.size, it.modifiedAt) }
    val logs = modules
        .mapNotNull { module ->
            module.log.takeIf { it.isNotBlank() }?.let { module.entry.name to it }
        }
        .toMap()
    return KmodSnapshot(
        kernelRelease = kernelRelease,
        ksudPath = ksudPath,
        manifest = KmodManifest(version = 1, modules = entries),
        manifestReadable = manifestReadable,
        loaded = loaded.associateBy { it.name },
        blocked = blocked,
        blockedSource = blockedSource,
        blockedBySukisu = blockedBySukisu.toSet(),
        systemDeps = if (dependencyAvailable) {
            parseKmodModulesDep(modulesDep)
        } else {
            emptyMap()
        },
        depDir = dependencyDir,
        depAvailable = dependencyAvailable,
        files = files,
        logs = logs,
    )
}

internal fun isSafeKmodName(name: String): Boolean =
    name.length in 1..64 &&
        name.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '_' }

/**
 * Canonical module name used by /proc/modules and libmodprobe: no directory,
 * no `.ko` suffix, dashes replaced by underscores.
 */
internal fun canonicalKmodName(raw: String?): String? {
    val trimmed = raw?.trim()?.trim('"', '\'') ?: return null
    if (trimmed.isEmpty() || trimmed == "(null)" || trimmed.startsWith("#")) return null
    var base = trimmed.substringAfterLast('/')
    for (suffix in listOf(".ko.xz", ".ko.gz", ".ko")) {
        base = base.removeSuffix(suffix)
    }
    if (base.isEmpty()) return null
    return base.replace('-', '_').takeIf(::isSafeKmodName)
}

/** Fallback module name when the selected file declares no `name=`. */
internal fun kmodNameFromFileName(fileName: String): String {
    val base = fileName.substringAfterLast('/').substringBeforeLast('.')
    val normalized = buildString {
        base.forEach { ch ->
            append(
                if (ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || ch == '_') ch else '_',
            )
        }
    }.trim('_').take(64)
    return normalized.ifEmpty { "module" }
}

internal fun kmodFileName(name: String): String = "$name.ko"

internal fun formatKmodSize(bytes: Long): String {
    if (bytes <= 0) return "—"
    if (bytes < 1024) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024) return String.format(Locale.US, "%.1f KB", kb)
    return String.format(Locale.US, "%.2f MB", kb / 1024)
}

internal fun parseKmodModulesDep(raw: String?): Map<String, List<String>> {
    val result = LinkedHashMap<String, List<String>>()
    raw.orEmpty().lineSequence().forEach { line ->
        val colon = line.indexOf(':')
        if (colon <= 0) return@forEach
        val name = canonicalKmodName(line.substring(0, colon).trim()) ?: return@forEach
        val dependencies = line.substring(colon + 1)
            .trim()
            .split(Regex("\\s+"))
            .mapNotNull(::canonicalKmodName)
            .distinct()
        result[name] = dependencies
    }
    return result
}

internal fun KmodSnapshot.managedItems(): List<KmodManagedItem> =
    manifest.modules.map { entry ->
        val file = files[entry.name]
        KmodManagedItem(
            entry = entry,
            loaded = entry.name in loaded,
            filePresent = file != null,
            sizeBytes = file?.size ?: 0L,
            modifiedAt = file?.modifiedAt ?: 0L,
            bootLog = logs[entry.name]?.takeIf { it.isNotBlank() },
        )
    }.sortedWith(compareBy({ !it.loaded }, { it.entry.name }))

internal fun KmodSnapshot.unmanagedItems(
    graph: KmodDependencyGraph,
): List<KmodUnmanagedItem> {
    val managed = manifest.modules.map { it.name }.toSet()
    return loaded.values
        .asSequence()
        .filter { it.name !in managed && it.name !in KmodSelfModuleNames }
        .map {
            KmodUnmanagedItem(
                module = it,
                dependents = graph.dependents(it.name),
                system = it.name in systemDeps,
            )
        }
        .sortedBy { it.module.name }
        .toList()
}

internal fun KmodSnapshot.selfItems(graph: KmodDependencyGraph): List<KmodSelfItem> {
    val managed = manifest.modules.map { it.name }.toSet()
    return loaded.values
        .asSequence()
        .filter { it.name in KmodSelfModuleNames && it.name !in managed }
        .map { KmodSelfItem(it, graph.dependents(it.name)) }
        .sortedBy { it.module.name }
        .toList()
}

/**
 * Search matches the module name, vermagic, declared dependencies, load method
 * and boot stage. A blank query matches everything.
 */
internal fun KmodManagedItem.matchesKmodSearch(query: String): Boolean {
    val needle = query.trim().lowercase(Locale.ROOT)
    if (needle.isEmpty()) return true
    fun String.hit(): Boolean = lowercase(Locale.ROOT).contains(needle)
    return entry.name.hit() ||
        entry.vermagic.hit() ||
        entry.depends.any { it.hit() } ||
        entry.softdep.any { it.hit() } ||
        entry.method.id.hit() ||
        entry.bootStage.id.hit()
}

internal fun KmodUnmanagedItem.matchesKmodSearch(query: String): Boolean {
    val needle = query.trim().lowercase(Locale.ROOT)
    if (needle.isEmpty()) return true
    fun String.hit(): Boolean = lowercase(Locale.ROOT).contains(needle)
    return module.name.hit() || module.usedBy.any { it.hit() }
}

internal fun filterKmodManagedItems(
    items: List<KmodManagedItem>,
    query: String,
): List<KmodManagedItem> = items.filter { it.matchesKmodSearch(query) }

internal fun filterKmodBlockedNames(names: List<String>, query: String): List<String> {
    val needle = query.trim().lowercase(Locale.ROOT)
    if (needle.isEmpty()) return names
    return names.filter { it.lowercase(Locale.ROOT).contains(needle) }
}

/**
 * Modules shipped in the system modules.dep are treated as defaults and hidden
 * unless the user asks for them. An active search still looks at every loaded
 * module, so a known name can be found without flipping the toggle first.
 */
internal fun filterKmodUnmanagedItems(
    items: List<KmodUnmanagedItem>,
    query: String,
    includeSystem: Boolean,
): List<KmodUnmanagedItem> {
    val searching = query.isNotBlank()
    return items.filter {
        (includeSystem || searching || !it.system) && it.matchesKmodSearch(query)
    }
}

/**
 * Merged view of the manifest's declared dependency edges, the system
 * `modules.dep` table and the runtime used-by links in /proc/modules.
 * All algorithms are cycle-safe; vendor modules often disagree about their
 * own dependencies and must not be able to hang the page.
 */
internal class KmodDependencyGraph private constructor(
    private val declared: Map<String, List<String>>,
    private val soft: Map<String, List<String>>,
    private val system: Map<String, List<String>>,
    private val runtimeUsedBy: Map<String, List<String>>,
    private val managedNames: Set<String>,
    private val loadableNames: Set<String>,
    private val loadedNames: Set<String>,
) {
    private val reverse: Map<String, Set<String>> by lazy { buildReverse() }

    fun declaredDependencies(name: String): List<String> = declared[name].orEmpty()

    fun softDependencies(name: String): List<String> = soft[name].orEmpty()

    fun dependencies(name: String): List<String> =
        (declared[name].orEmpty() + soft[name].orEmpty() + system[name].orEmpty()).distinct()

    private fun requiredDependencies(name: String): List<String> =
        (declared[name].orEmpty() + soft[name].orEmpty()).distinct()

    /** Transitive set of modules that depend on [name], excluding itself. */
    fun dependents(name: String): List<String> {
        val seen = LinkedHashSet<String>()
        val queue = ArrayDeque<String>()
        queue.addAll(reverse[name].orEmpty())
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            if (current == name || !seen.add(current)) continue
            queue.addAll(reverse[current].orEmpty())
        }
        return seen.toList()
    }

    /**
     * Pre-order dependency tree rooted at [name]. A dependency already on the
     * current path is emitted once with [KmodChainNode.cycle] instead of being
     * expanded, so a cycle cannot recurse forever.
     */
    fun chainTree(name: String, maxDepth: Int = 8): List<KmodChainNode> {
        val result = ArrayList<KmodChainNode>()
        val path = LinkedHashSet<String>()
        fun visit(current: String, depth: Int, cycle: Boolean) {
            if (depth > maxDepth) return
            result += KmodChainNode(
                name = current,
                depth = depth,
                loaded = current in loadedNames,
                managed = current in managedNames,
                system = current in system && current !in managedNames,
                cycle = cycle,
            )
            if (cycle) return
            if (!path.add(current)) return
            dependencies(current).forEach { dependency ->
                if (depth + 1 <= maxDepth) visit(dependency, depth + 1, dependency in path)
            }
            path.remove(current)
        }
        visit(name, 0, false)
        return result
    }

    /**
     * Load order for [name]: only dependencies managed by this page and
     * present on disk are pulled in ahead of it. System/vendor modules are
     * never loaded automatically.
     */
    fun loadOrder(name: String): List<String> {
        val visited = LinkedHashSet<String>()
        val order = ArrayList<String>()
        fun visit(current: String) {
            if (!visited.add(current)) return
            requiredDependencies(current)
                .filter { it in managedNames && it in loadableNames }
                .forEach { visit(it) }
            order += current
        }
        visit(name)
        return order
    }

    /**
     * Unload order for removing [name]: loaded dependents first, then the
     * module itself. Only modules managed by this page are included.
     */
    fun removalOrder(name: String): List<String> {
        val nodes = LinkedHashSet<String>()
        nodes += name
        dependents(name).filterTo(nodes) { it in managedNames }
        val visited = HashSet<String>()
        val order = ArrayList<String>()
        fun visit(current: String) {
            if (!visited.add(current)) return
            requiredDependencies(current).filter { it in nodes }.forEach { visit(it) }
            order += current
        }
        nodes.forEach { visit(it) }
        return order.asReversed().toList()
    }

    private fun buildReverse(): Map<String, Set<String>> {
        val result = LinkedHashMap<String, LinkedHashSet<String>>()
        fun addEdge(dependent: String, dependency: String) {
            if (dependent == dependency) return
            result.getOrPut(dependency) { linkedSetOf() }.add(dependent)
        }
        declared.forEach { (name, dependencies) ->
            dependencies.forEach { addEdge(name, it) }
        }
        soft.forEach { (name, dependencies) ->
            dependencies.forEach { addEdge(name, it) }
        }
        system.forEach { (name, dependencies) ->
            dependencies.forEach { addEdge(name, it) }
        }
        runtimeUsedBy.forEach { (name, users) ->
            users.forEach { addEdge(it, name) }
        }
        return result
    }

    companion object {
        fun build(
            manifest: List<KmodEntry>,
            systemDeps: Map<String, List<String>>,
            loaded: Map<String, KmodLoadedModule>,
            presentFiles: Set<String>,
        ): KmodDependencyGraph {
            val declared = LinkedHashMap<String, List<String>>()
            val soft = LinkedHashMap<String, List<String>>()
            manifest.forEach { entry ->
                declared[entry.name] = entry.depends
                    .mapNotNull(::canonicalKmodName)
                    .distinct()
                soft[entry.name] = entry.softdep
                    .mapNotNull(::canonicalKmodName)
                    .distinct()
            }
            val system = LinkedHashMap<String, List<String>>()
            systemDeps.forEach { (name, dependencies) ->
                val canonical = canonicalKmodName(name) ?: return@forEach
                system[canonical] = dependencies.mapNotNull(::canonicalKmodName).distinct()
            }
            val runtime = LinkedHashMap<String, List<String>>()
            loaded.values.forEach { module ->
                runtime[module.name] = module.usedBy.mapNotNull(::canonicalKmodName).distinct()
            }
            return KmodDependencyGraph(
                declared = declared,
                soft = soft,
                system = system,
                runtimeUsedBy = runtime,
                managedNames = manifest.map { it.name }.toSet(),
                loadableNames = presentFiles,
                loadedNames = loaded.keys,
            )
        }

        fun build(snapshot: KmodSnapshot): KmodDependencyGraph = build(
            manifest = snapshot.manifest.modules,
            systemDeps = snapshot.systemDeps,
            loaded = snapshot.loaded,
            presentFiles = snapshot.files.keys,
        )
    }
}
