package com.sukisu.nova.ui.screen.kpm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The usage strings below are copied verbatim from the `path-hide` and
 * `app-privacy` KernelPatch modules, which used to fall apart in the visual
 * builder: keywords such as `enable|disable`, sub-command lists such as
 * `target all|none|add <uid>` and `[offset]` were emitted as raw text or made
 * the command impossible to fill in.
 */
class KpmControlTemplateTest {

    private fun template(name: String, usage: String) =
        parseKpmControlTemplate(KpmCommand(name, usage, ""))

    private fun form(name: String, usage: String, args: String = "") =
        KpmControlFormState(template(name, usage), args)

    @Test
    fun `keyword alternatives build every command name`() {
        val enable = form("enable", "enable|disable")
        assertEquals(listOf("enable", "disable"), enable.template.variants.map { it.label })
        assertEquals("enable", enable.compose())

        enable.selectVariant(1)
        assertEquals("disable", enable.compose())

        // Restoring a stored command selects the matching form.
        val loaded = form("enable", "enable|disable", "disable")
        assertEquals(1, loaded.variantIndex)
        assertEquals("disable", loaded.compose())
    }

    @Test
    fun `trailing keyword run becomes a choice instead of a second command`() {
        val mode = form("mode", "mode seccomp|all")
        assertEquals(1, mode.template.variants.size)
        assertEquals("mode seccomp", mode.compose())
        mode.updateChoice(0, "all")
        assertEquals("mode all", mode.compose())

        val syscall = form("syscall", "syscall <get|set|ioget|ioset|all> on|off")
        assertEquals(1, syscall.template.variants.size)
        assertEquals("syscall get on", syscall.compose())
        syscall.updateChoice(0, "ioset")
        syscall.updateChoice(1, "off")
        assertEquals("syscall ioset off", syscall.compose())
    }

    @Test
    fun `sub-command lists keep their shared command name`() {
        val target = form("target", "target all|none|add <uid>|del <uid>|clear|list")
        assertEquals(
            listOf("target all", "target none", "target add", "target del", "target clear", "target list"),
            target.template.variants.map { it.label },
        )
        assertEquals("target all", target.compose())

        target.selectVariant(2)
        // The uid field starts empty, so the form cannot compose yet.
        assertNull(target.compose())
        target.updateText(target.fields.indexOfFirst { it.kind == KpmControlKind.NUMBER }, "1000")
        assertEquals("target add 1000", target.compose())

        target.selectVariant(4)
        assertEquals("target clear", target.compose())
    }

    @Test
    fun `alternatives that repeat the command name do not duplicate it`() {
        val uid = form("uid", "uid names [offset] | uid set <uid...>")
        assertEquals(listOf("uid names", "uid set"), uid.template.variants.map { it.label })
        assertEquals("uid names", uid.compose())

        uid.selectVariant(1)
        uid.updateText(uid.fields.indexOfFirst { it.kind == KpmControlKind.TEXT }, "1000")
        assertEquals("uid set 1000", uid.compose())

        val test = form("test", "test <caller> <target>|test proc <caller> <pid>")
        assertEquals(listOf("test", "test proc"), test.template.variants.map { it.label })
        test.selectVariant(1)
        test.updateText(1, "100")
        test.updateText(2, "1000")
        assertEquals("test proc 100 1000", test.compose())
    }

    @Test
    fun `optional bracket words are values when they name one`() {
        val rules = form("rules", "rules [offset]")
        val offset = rules.fields.single()
        assertEquals(KpmControlKind.NUMBER, offset.kind)
        assertTrue(offset.optional)
        assertEquals("rules", rules.compose())

        rules.updateChecked(0, true)
        assertEquals("rules 0", rules.compose())
        rules.updateText(0, "50")
        assertEquals("rules 50", rules.compose())

        // A keyword such as `reset` stays a switch.
        val stats = form("stats", "stats [reset]")
        assertEquals(KpmControlKind.TOGGLE, stats.fields.single().kind)
        assertEquals("stats", stats.compose())
        stats.updateChecked(0, true)
        assertEquals("stats reset", stats.compose())
    }

    @Test
    fun `optional keyword choices are selectable and optional`() {
        val stats = form("stats", "stats [reset|top]")
        val choice = stats.fields.single()
        assertEquals(KpmControlKind.CHOICE, choice.kind)
        assertTrue(choice.optional)
        assertEquals("stats", stats.compose())

        stats.updateChecked(0, true)
        assertEquals("stats reset", stats.compose())
        stats.updateChoice(0, "top")
        assertEquals("stats top", stats.compose())
    }

    @Test
    fun `nested alternatives expand into usable forms`() {
        val zw = form("zw", "zw [status|enable|disable|log on|off|stats [reset]|retry]")
        assertTrue(zw.template.variants.size > 1)
        assertEquals(
            listOf("zw status", "zw enable", "zw disable", "zw log", "zw stats", "zw retry", "zw"),
            zw.template.variants.map { it.label },
        )

        val log = zw.template.variants.indexOfFirst { it.label == "zw log" }
        zw.selectVariant(log)
        assertEquals("zw log on", zw.compose())
        zw.updateChoice(zw.fields.indexOfFirst { it.kind == KpmControlKind.CHOICE }, "off")
        assertEquals("zw log off", zw.compose())

        val stats = zw.template.variants.indexOfFirst { it.label == "zw stats" }
        zw.selectVariant(stats)
        assertEquals("zw stats", zw.compose())
        zw.updateChecked(zw.fields.indexOfFirst { it.kind == KpmControlKind.TOGGLE }, true)
        assertEquals("zw stats reset", zw.compose())
    }

    @Test
    fun `command alternatives restore from stored arguments`() {
        val state = form("zw", "zw [status|enable|disable|log on|off|stats [reset]|retry]", "zw log off")
        assertEquals("zw log", state.template.variants[state.variantIndex].label)
        assertEquals("zw log off", state.compose())
    }

    @Test
    fun `plain commands keep an empty form`() {
        val dump = form("dump", "dump")
        assertEquals(1, dump.template.variants.size)
        assertTrue(dump.fields.isEmpty())
        assertEquals("dump", dump.compose())

        // A usage with no usable tail still composes the command itself.
        val broken = form("weird", "")
        assertEquals("weird", broken.compose())
    }

    @Test
    fun `flag values stay a switch plus a value field`() {
        val hook = form("hook", "hook <before|after> <func> [--force]")
        assertEquals(KpmControlKind.CHOICE, hook.fields[0].kind)
        assertEquals(KpmControlKind.TEXT, hook.fields[1].kind)
        assertEquals(KpmControlKind.TOGGLE, hook.fields[2].kind)
        hook.updateText(0, "before")
        hook.updateText(1, "do_thing")
        assertEquals("hook before do_thing", hook.compose())
        hook.updateChecked(2, true)
        assertEquals("hook before do_thing --force", hook.compose())
    }

    @Test
    fun `a flag with a required value stays on one row`() {
        val state = form("add", "add --reason <text> <path>")
        assertEquals(KpmControlKind.FLAG_VALUE, state.fields[0].kind)
        assertEquals("--reason", state.fields[0].flag)
        assertEquals(KpmControlKind.TEXT, state.fields[1].kind)
        assertNull(state.compose())

        state.updateText(0, "test")
        state.updateText(1, "/data/local/tmp/x")
        assertEquals("add --reason test /data/local/tmp/x", state.compose())
    }

    @Test
    fun `stored arguments select the matching form`() {
        val target = form("target", "target all|none|add <uid>|del <uid>|clear|list", "target add 1000")
        assertEquals("target add", target.template.variants[target.variantIndex].label)
        assertEquals("target add 1000", target.compose())

        val log = form("log", "log off|hide|all", "log hide")
        assertEquals("log hide", log.compose())
        assertEquals("hide", log.value(0).choice)
    }

    @Test
    fun `unknown arguments leave the form untouched`() {
        val state = form("status", "status", "status")
        assertEquals("status", state.compose())
        assertNotNull(state.template.variants.firstOrNull())
    }
}
