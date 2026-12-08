package com.sukisu.nova.ui.util

import org.junit.Assert.assertEquals
import org.junit.Test

class KoModuleParamsTest {

    @Test
    fun `modinfo params merge name type and description`() {
        val params = parseModinfoParams(
            listOf(
                "parm=debug:Enable debug logging",
                "parmtype=debug:int",
                "parm=speed:Sets the speed",
            ),
        )
        assertEquals(listOf("debug (int)", "speed"), params.map { it.label })
        assertEquals("Enable debug logging", params.first().description)
    }

    @Test
    fun `modinfo params tolerate a lone parm and empty input`() {
        assertEquals(listOf("foo"), parseModinfoParams(listOf("parm=foo")).map { it.label })
        assertEquals(emptyList<KoParamInfo>(), parseModinfoParams(emptyList()))
    }

    @Test
    fun `params file takes the explicit params line`() {
        assertEquals("a=1 b=2", parseArchiveParamsText("a=1 b=2\n# comment\n"))
        assertEquals("a=1 b=2", parseArchiveParamsText("params=a=1 b=2\n"))
        assertEquals("", parseArchiveParamsText("# nothing\n"))
    }

    @Test
    fun `config files only read the params line`() {
        assertEquals("a=1 b=2", parseConfigParamsText("other=1\nparams=a=1 b=2\n"))
        assertEquals("a=1", parseConfigParamsText("args=a=1\n"))
        assertEquals("", parseConfigParamsText("other=1\n"))
    }

    @Test
    fun `script insmod params are imported for the matching module`() {
        val script = """
            # load the module
            insmod "${'$'}MODDIR/system/lib/modules/foo.ko" debug=1 speed=5 || true
        """.trimIndent()
        assertEquals("debug=1 speed=5", insmodParamsFromScript(script, "foo.ko", "foo"))
        assertEquals("", insmodParamsFromScript(script, "bar.ko", "bar"))
    }

    @Test
    fun `script modprobe params skip flags`() {
        assertEquals(
            "key=value",
            insmodParamsFromScript("modprobe -q foo key=value", "foo.ko", "foo"),
        )
    }

    @Test
    fun `script params keep quoted values`() {
        assertEquals(
            "\"name=a b\"",
            insmodParamsFromScript("insmod /x/foo.ko name=\"a b\"", "foo.ko", "foo"),
        )
    }
}
