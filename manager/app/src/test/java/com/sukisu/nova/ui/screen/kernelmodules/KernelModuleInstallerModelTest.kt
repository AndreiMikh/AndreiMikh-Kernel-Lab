package com.sukisu.nova.ui.screen.kernelmodules

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KernelModuleInstallerModelTest {

    @Test
    fun `canonical names strip paths extensions and dashes`() {
        assertEquals("foo_bar", canonicalKmodName("/vendor/lib/modules/foo-bar.ko"))
        assertEquals("foo", canonicalKmodName("foo"))
        assertEquals("foo", canonicalKmodName("'foo.ko'"))
        assertEquals("foo", canonicalKmodName("foo.ko.xz"))
        assertNull(canonicalKmodName(""))
        assertNull(canonicalKmodName("(null)"))
        assertNull(canonicalKmodName("#comment"))
        // The page only manages names ksud and the shell can handle safely.
        assertNull(canonicalKmodName("foo bar.ko"))
        assertNull(canonicalKmodName("foo;rm.ko"))
    }

    @Test
    fun `file names produce a safe fallback module name`() {
        assertEquals("my_module", kmodNameFromFileName("my module.ko"))
        assertEquals("weird", kmodNameFromFileName("weird-.ko"))
        assertEquals("module", kmodNameFromFileName(".ko"))
    }

    @Test
    fun `modules dep parsing canonicalizes paths`() {
        val deps = parseKmodModulesDep(
            """
            /vendor/lib/modules/foo-bar.ko: baz
            /vendor/lib/modules/baz.ko:
            """.trimIndent(),
        )
        assertEquals(listOf("baz"), deps.getValue("foo_bar"))
        assertTrue(deps.getValue("baz").isEmpty())
    }

    @Test
    fun `dependents are a transitive cycle-safe closure`() {
        val entries = listOf(
            entry("a", depends = listOf("b")),
            entry("b", depends = listOf("c")),
            entry("c", depends = listOf("a")),
        )
        val graph = KmodDependencyGraph.build(
            manifest = entries,
            systemDeps = emptyMap(),
            loaded = emptyMap(),
            presentFiles = setOf("a", "b", "c"),
        )
        // Reverse edges: a<-b<-c<-a. Starting from b's dependents gives a and c,
        // and the walk must not add b itself through the cycle.
        assertEquals(listOf("a", "c"), graph.dependents("b"))
        assertEquals(listOf("c", "b"), graph.dependents("a"))
    }

    @Test
    fun `dependency tree marks a cycle instead of recursing forever`() {
        val entries = listOf(
            entry("a", depends = listOf("b")),
            entry("b", depends = listOf("a")),
        )
        val graph = KmodDependencyGraph.build(
            manifest = entries,
            systemDeps = emptyMap(),
            loaded = emptyMap(),
            presentFiles = setOf("a", "b"),
        )
        val chain = graph.chainTree("a")
        assertEquals(listOf("a", "b", "a"), chain.map { it.name })
        assertEquals(listOf(0, 1, 2), chain.map { it.depth })
        assertFalse(chain[1].cycle)
        assertTrue(chain[2].cycle)
        assertEquals(3, chain.size)
    }

    @Test
    fun `chain tree depth is capped`() {
        val entries = (0 until 12).map { index ->
            entry("m$index", depends = listOfNotNull((index + 1).takeIf { it < 12 }?.let { "m$it" }))
        }
        val graph = KmodDependencyGraph.build(
            manifest = entries,
            systemDeps = emptyMap(),
            loaded = emptyMap(),
            presentFiles = entries.map { it.name }.toSet(),
        )
        val chain = graph.chainTree("m0")
        assertTrue(chain.all { it.depth <= 8 })
        assertEquals(9, chain.size)
    }

    @Test
    fun `load order puts managed present dependencies first`() {
        val entries = listOf(
            entry("main", depends = listOf("a", "vendor")),
            entry("a", depends = listOf("b")),
            entry("b"),
        )
        val graph = KmodDependencyGraph.build(
            manifest = entries,
            systemDeps = mapOf("vendor" to emptyList()),
            loaded = emptyMap(),
            presentFiles = setOf("main", "a", "b"),
        )
        assertEquals(listOf("b", "a", "main"), graph.loadOrder("main"))

        // A dependency whose file is missing is not auto-loaded.
        val missingB = KmodDependencyGraph.build(
            manifest = entries,
            systemDeps = mapOf("vendor" to emptyList()),
            loaded = emptyMap(),
            presentFiles = setOf("main", "a"),
        )
        assertEquals(listOf("a", "main"), missingB.loadOrder("main"))
    }

    @Test
    fun `removal order unloads dependents before the module`() {
        val entries = listOf(
            entry("main", depends = listOf("a")),
            entry("a", depends = listOf("b")),
            entry("b"),
        )
        val graph = KmodDependencyGraph.build(
            manifest = entries,
            systemDeps = emptyMap(),
            loaded = emptyMap(),
            presentFiles = setOf("main", "a", "b"),
        )
        assertEquals(listOf("main", "a", "b"), graph.removalOrder("b"))
        assertEquals(listOf("main", "a"), graph.removalOrder("a"))
    }

    @Test
    fun `runtime used-by adds dependents that no manifest declares`() {
        val graph = KmodDependencyGraph.build(
            manifest = listOf(entry("foo")),
            systemDeps = emptyMap(),
            loaded = mapOf(
                "foo" to KmodLoadedModule("foo", 1, 1, listOf("vendor_user")),
            ),
            presentFiles = setOf("foo"),
        )
        assertEquals(listOf("vendor_user"), graph.dependents("foo"))
    }

    @Test
    fun `ksud list json maps into a snapshot`() {
        val json = """
            {
              "storage": "/data/adb/kmods",
              "kernelRelease": "5.10.101-android12",
              "manifestReadable": true,
              "modules": [
                {
                  "entry": {
                    "name": "foo",
                    "file": "foo.ko",
                    "vermagic": "5.10.101 SMP preempt",
                    "depends": ["bar"],
                    "softdep": ["baz"],
                    "method": "custom",
                    "command": "/system/bin/insmod %s %a",
                    "params": "key=value",
                    "bootStage": "post-fs-data",
                    "installedAt": 1700000000
                  },
                  "size": 4096,
                  "modifiedAt": 1700000001,
                  "loaded": true,
                  "filePresent": true,
                  "log": "loaded at boot"
                }
              ],
              "loaded": [
                {"name": "foo", "size": 4096, "refCount": 1, "usedBy": ["user"]}
              ],
              "modulesDep": "/vendor/lib/modules/foo.ko: bar",
              "dependencyDir": "/vendor/lib/modules",
              "dependencyAvailable": true
            }
        """.trimIndent()
        val response = decodeKmodList(json)
        assertTrue(response != null)
        response!!
        assertEquals("5.10.101-android12", response.kernelRelease)
        assertEquals(1, response.modules.size)
        assertEquals(KmodLoadMethod.CUSTOM, response.modules.first().entry.method)
        assertEquals(KmodBootStage.POST_FS_DATA, response.modules.first().entry.bootStage)
        assertEquals(listOf("bar"), parseKmodModulesDep(response.modulesDep).getValue("foo"))

        val snapshot = response.toSnapshot("/data/adb/ksud")
        assertEquals("/data/adb/ksud", snapshot.ksudPath)
        assertEquals(listOf("foo"), snapshot.manifest.modules.map { it.name })
        assertEquals(4096L, snapshot.files.getValue("foo").size)
        assertEquals("loaded at boot", snapshot.logs.getValue("foo"))
        assertTrue("foo" in snapshot.loaded)
        assertTrue(snapshot.depAvailable)

        val items = snapshot.managedItems()
        assertEquals(1, items.size)
        assertTrue(items.first().loaded)
        assertTrue(items.first().filePresent)
    }

    @Test
    fun `ksud command outcomes are parsed`() {
        assertEquals(
            KmodCommandOutcome(ok = true, message = null, rebootRequired = false),
            decodeKmodCommandOutcome("""{"ok":true}"""),
        )
        assertEquals(
            KmodCommandOutcome(ok = false, message = "busy", rebootRequired = true),
            decodeKmodCommandOutcome(
                """{"ok":false,"message":"busy","rebootRequired":true}""",
            ),
        )
        assertNull(decodeKmodCommandOutcome("not json"))
        assertNull(decodeKmodCommandOutcome(""))
    }

    @Test
    fun `ksud list maps the kernel blocked list`() {
        val json = """
            {
              "kernelRelease": "5.10.1",
              "modules": [],
              "loaded": [],
              "blocked": ["vr", "mkp"],
              "blockedSource": "cmdline",
              "blockedBySukisu": ["vr"]
            }
        """.trimIndent()
        val response = decodeKmodList(json)
        assertTrue(response != null)
        response!!
        assertEquals(listOf("vr", "mkp"), response.blocked)
        assertEquals(KmodBlockedSource.CMDLINE, response.blockedSource)
        assertEquals(listOf("vr"), response.blockedBySukisu)

        val snapshot = response.toSnapshot(null)
        assertEquals(listOf("vr", "mkp"), snapshot.blocked)
        assertEquals(KmodBlockedSource.CMDLINE, snapshot.blockedSource)
        assertEquals(setOf("vr"), snapshot.blockedBySukisu)

        // A ksud build that predates the blocked fields decodes as an empty list.
        val legacy = decodeKmodList("""{"kernelRelease":"5.10.1"}""")
        assertTrue(legacy != null)
        assertEquals(emptyList<String>(), legacy!!.blocked)
        assertEquals(KmodBlockedSource.NONE, legacy.blockedSource)
        assertTrue(legacy.blockedBySukisu.isEmpty())
        assertTrue(legacy.toSnapshot(null).blockedBySukisu.isEmpty())
    }

    @Test
    fun `blocked names follow the search query`() {
        val names = listOf("vr", "oplus_secure_guard", "mkp")
        assertEquals(names, filterKmodBlockedNames(names, ""))
        assertEquals(
            listOf("oplus_secure_guard"),
            filterKmodBlockedNames(names, " SECURE "),
        )
        assertEquals(emptyList<String>(), filterKmodBlockedNames(names, "zzz"))
    }

    @Test
    fun `invalid list json is rejected`() {
        assertNull(decodeKmodList("not json"))
        assertNull(decodeKmodList("""{"modules":[{"entry":{"bad":true}}]}"""))
    }

    @Test
    fun `unmanaged items flag modules listed in modules dep`() {
        val snapshot = KmodSnapshot(
            kernelRelease = "5.10.1",
            ksudPath = "/data/adb/ksud",
            manifest = KmodManifest(modules = listOf(entry("foo"))),
            manifestReadable = true,
            loaded = mapOf(
                "foo" to KmodLoadedModule("foo"),
                "zram" to KmodLoadedModule("zram"),
                "third_party" to KmodLoadedModule("third_party"),
            ),
            systemDeps = mapOf("zram" to emptyList()),
            depDir = "/vendor/lib/modules",
            depAvailable = true,
            files = mapOf("foo" to KmodFileInfo(1, 0)),
            logs = emptyMap(),
        )
        val items = snapshot.unmanagedItems(KmodDependencyGraph.build(snapshot))
        assertEquals(listOf("third_party", "zram"), items.map { it.module.name })
        assertFalse(items.first { it.module.name == "third_party" }.system)
        assertTrue(items.first { it.module.name == "zram" }.system)
    }

    @Test
    fun `SukiSU modules get their own list instead of unmanaged`() {
        val snapshot = KmodSnapshot(
            kernelRelease = "5.10.1",
            ksudPath = "/data/adb/ksud",
            manifest = KmodManifest(),
            manifestReadable = true,
            loaded = mapOf(
                "kernelsu" to KmodLoadedModule("kernelsu"),
                "kpm" to KmodLoadedModule("kpm"),
                "third_party" to KmodLoadedModule("third_party"),
            ),
            systemDeps = emptyMap(),
            depDir = null,
            depAvailable = false,
            files = emptyMap(),
            logs = emptyMap(),
        )
        val graph = KmodDependencyGraph.build(snapshot)
        assertEquals(
            listOf("kernelsu", "kpm"),
            snapshot.selfItems(graph).map { it.module.name },
        )
        assertEquals(
            listOf("third_party"),
            snapshot.unmanagedItems(graph).map { it.module.name },
        )
    }

    @Test
    fun `search matches metadata and hidden system modules`() {
        val managed = listOf(
            KmodManagedItem(
                entry = entry("foo", method = KmodLoadMethod.CUSTOM),
                loaded = true,
                filePresent = true,
                sizeBytes = 10,
                modifiedAt = 0,
                bootLog = null,
            ),
            KmodManagedItem(
                entry = entry("bar"),
                loaded = false,
                filePresent = true,
                sizeBytes = 20,
                modifiedAt = 0,
                bootLog = null,
            ),
        )
        assertEquals(listOf("foo"), filterKmodManagedItems(managed, "FOO").map { it.entry.name })
        assertEquals(listOf("foo"), filterKmodManagedItems(managed, "custom").map { it.entry.name })
        assertEquals(managed, filterKmodManagedItems(managed, "  "))

        val unmanaged = listOf(
            KmodUnmanagedItem(KmodLoadedModule("zram"), emptyList(), system = true),
            KmodUnmanagedItem(KmodLoadedModule("third_party"), emptyList()),
        )
        assertEquals(
            listOf("third_party"),
            filterKmodUnmanagedItems(unmanaged, "", includeSystem = false).map { it.module.name },
        )
        assertEquals(
            listOf("zram", "third_party"),
            filterKmodUnmanagedItems(unmanaged, "", includeSystem = true).map { it.module.name },
        )
        // Searching reaches hidden system modules without flipping the switch.
        assertEquals(
            listOf("zram"),
            filterKmodUnmanagedItems(unmanaged, "ZRA", includeSystem = false)
                .map { it.module.name },
        )
    }

    private fun entry(
        name: String,
        depends: List<String> = emptyList(),
        method: KmodLoadMethod = KmodLoadMethod.KSUD,
        command: String = "",
        params: String = "",
        bootStage: KmodBootStage = KmodBootStage.OFF,
    ): KmodEntry = KmodEntry(
        name = name,
        file = "$name.ko",
        depends = depends,
        method = method,
        command = command,
        params = params,
        bootStage = bootStage,
    )
}
