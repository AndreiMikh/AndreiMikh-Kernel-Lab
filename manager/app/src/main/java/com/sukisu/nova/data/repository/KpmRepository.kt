package com.sukisu.nova.data.repository

import android.content.Context
import com.sukisu.nova.data.model.KpmConfig
import com.sukisu.nova.data.model.KpmModule
import com.sukisu.nova.data.model.KpmOverview
import com.sukisu.nova.ui.util.KpmRunResult
import java.io.File

interface KpmRepository {
    suspend fun getModuleOverview(): Result<KpmOverview>
    suspend fun getModuleInfo(moduleId: String): Result<String>
    suspend fun loadModule(path: String, args: String? = null): Result<Unit>
    suspend fun unloadModule(moduleId: String): Result<Unit>
    suspend fun controlModule(moduleId: String, args: String? = null): Result<Int>
    suspend fun getModuleCommands(moduleId: String): Result<String>
    suspend fun getModuleHelp(moduleId: String): Result<String>
    suspend fun runModule(moduleId: String, args: String): Result<KpmRunResult>
    suspend fun readKernelLog(moduleId: String): List<String>

    suspend fun installModule(
        context: Context,
        tempFile: File,
        moduleId: String,
        stage: String?,
        args: String?,
        load: Boolean,
    ): Result<Unit>

    suspend fun uninstallModule(moduleId: String): Result<Unit>
    suspend fun setModule(
        moduleId: String,
        enabled: Boolean? = null,
        stage: String? = null,
        args: String? = null,
        order: Int? = null,
    ): Result<Unit>

    suspend fun getConfig(moduleId: String): Result<KpmConfig>
    suspend fun setConfig(
        context: Context,
        moduleId: String,
        text: String,
        apply: Boolean,
    ): Result<Unit>

    suspend fun captureConfig(moduleId: String, apply: Boolean): Result<Unit>
    suspend fun clearConfig(moduleId: String): Result<Unit>
    suspend fun reloadModule(moduleId: String): Result<Unit>
}

/** Shared by the fallback parser and the JSON parser. */
internal fun parseKpmInfo(name: String, info: String): KpmModule {
    if (info.isBlank()) {
        return KpmModule(id = name)
    }
    val properties = info.lineSequence()
        .filter { line ->
            val trimmed = line.trim()
            trimmed.isNotEmpty() && !trimmed.startsWith("#")
        }
        .mapNotNull { line ->
            line.split("=", limit = 2).let { parts ->
                when (parts.size) {
                    2 -> parts[0].trim() to parts[1].trim()
                    1 -> parts[0].trim() to ""
                    else -> null
                }
            }
        }
        .toMap()

    return KpmModule(
        id = name,
        name = properties["name"] ?: name,
        version = properties["version"] ?: "",
        author = properties["author"] ?: "",
        description = properties["description"] ?: "",
        args = properties["args"] ?: "",
        loaded = true,
        enabled = true,
        hasAction = properties["ctl0"] == "1",
        hasConfig = false,
    )
}
