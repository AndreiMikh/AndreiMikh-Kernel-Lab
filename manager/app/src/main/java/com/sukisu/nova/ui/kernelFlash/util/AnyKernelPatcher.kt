package com.sukisu.nova.ui.kernelFlash.util

object AnyKernelPatcher {
    private const val CHMOD_ANCHOR = "chmod -R 755 tools bin;"

    internal fun quote(value: String): String = "'" + value.replace("'", "'\"'\"'") + "'"

    fun buildMkbootfsWrapper(ksudPath: String): String {
        return "#!/system/bin/sh\nexec ${quote(ksudPath)} mkbootfs \"\$@\"\n"
    }

    fun injectMkbootfsCopy(updateBinaryScript: String, mkbootfsPath: String): String {
        val injection = "cp -f ${quote(mkbootfsPath)} \"\$AKHOME/tools/mkbootfs\";"
        val trailingNewline = updateBinaryScript.endsWith("\n")
        val rawLines = updateBinaryScript.split("\n")
        val contentLines = if (trailingNewline) rawLines.dropLast(1) else rawLines
        return buildString {
            for (index in contentLines.indices) {
                val line = contentLines[index].removeSuffix("\r")
                if (line.contains(CHMOD_ANCHOR)) {
                    append(injection)
                    append('\n')
                }
                append(line)
                if (index < contentLines.lastIndex || trailingNewline) {
                    append('\n')
                }
            }
        }
    }
}
