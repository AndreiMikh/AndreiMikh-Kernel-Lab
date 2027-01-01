package com.sukisu.nova.ui.kernelFlash.util

import org.junit.Assert.assertEquals
import org.junit.Test

class AnyKernelPatcherTest {

    @Test
    fun `mkbootfs wrapper delegates to bundled ksud`() {
        val wrapper = AnyKernelPatcher.buildMkbootfsWrapper("/data/app/pkg/lib/arm64/libksud.so")
        assertEquals(
            "#!/system/bin/sh\nexec '/data/app/pkg/lib/arm64/libksud.so' mkbootfs \"\$@\"\n",
            wrapper,
        )
    }

    @Test
    fun `mkbootfs wrapper safely quotes single quotes in path`() {
        val wrapper = AnyKernelPatcher.buildMkbootfsWrapper("/data/app/o'reilly/libksud.so")
        assertEquals(
            "#!/system/bin/sh\nexec '/data/app/o'\"'\"'reilly/libksud.so' mkbootfs \"\$@\"\n",
            wrapper,
        )
    }

    @Test
    fun `injects mkbootfs copy directly before chmod anchor`() {
        val script = """
            setup_bb() {
              bb=${'$'}AKHOME/tools/busybox;
              chmod 755 ${'$'}bb;
              ${'$'}bb chmod -R 755 tools bin;
              ${'$'}bb --install -s bin;
            }
        """.trimIndent() + "\n"

        val patched = AnyKernelPatcher.injectMkbootfsCopy(
            script,
            "/data/user/0/com.sukisu.nova/files/kernel_flash/mkbootfs",
        )

        val expected = """
            setup_bb() {
              bb=${'$'}AKHOME/tools/busybox;
              chmod 755 ${'$'}bb;
            cp -f '/data/user/0/com.sukisu.nova/files/kernel_flash/mkbootfs' "${'$'}AKHOME/tools/mkbootfs";
              ${'$'}bb chmod -R 755 tools bin;
              ${'$'}bb --install -s bin;
            }
        """.trimIndent() + "\n"

        assertEquals(expected, patched)
    }

    @Test
    fun `leaves script unchanged when chmod anchor is absent`() {
        val script = "#!/sbin/sh\necho hello\n"
        assertEquals(script, AnyKernelPatcher.injectMkbootfsCopy(script, "/tmp/mkbootfs"))
    }
}
