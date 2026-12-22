package com.sukisu.nova.data.repository

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.sukisu.nova.data.model.Module
import com.sukisu.nova.data.model.ModuleUpdateInfo
import com.sukisu.nova.ksuApp
import com.sukisu.nova.ui.util.listModules
import com.sukisu.nova.ui.util.module.sanitizeVersionString
import com.sukisu.nova.ui.util.readJson
import okhttp3.CacheControl
import okhttp3.Request
import org.json.JSONArray

class ModuleRepositoryImpl : ModuleRepository {

    companion object {
        private const val TAG = "ModuleRepository"
    }

    override suspend fun getModules(): Result<List<Module>> = withContext(Dispatchers.IO) {
        runCatching {
            val result = listModules(requireSuccess = true)
            val array = JSONArray(result)
            (0 until array.length())
                .asSequence()
                .map { array.getJSONObject(it) }
                .map { obj ->
                    Module(
                        id = obj.getString("id"),
                        name = obj.optString("name"),
                        author = obj.optString("author", "Unknown"),
                        version = obj.optString("version", "Unknown"),
                        versionCode = obj.optLong("versionCode", 0L),
                        description = obj.optString("description"),
                        enabled = obj.getBoolean("enabled"),
                        update = obj.optBoolean("update"),
                        remove = obj.getBoolean("remove"),
                        updateJson = obj.optString("updateJson"),
                        hasWebUi = obj.optBoolean("web"),
                        hasActionScript = obj.optBoolean("action"),
                        metamodule = (obj.optInt("metamodule") != 0) || obj.optBoolean("metamodule"),
                        zygisk = (obj.optInt("zygisk") != 0) || obj.optBoolean("zygisk"),
                        actionIconPath = obj.optString("actionIcon").takeIf { it.isNotBlank() },
                        webUiIconPath = obj.optString("webuiIcon").takeIf { it.isNotBlank() },
                        preinit = obj.optString("preinit"),
                        bannerPath = obj.optString("banner").takeIf { it.isNotBlank() },
                        suppressedByBuiltin = obj.optBoolean("suppressed_by_builtin")
                    )
                }.toList()
        }
    }

    override suspend fun checkUpdate(module: Module): Result<ModuleUpdateInfo> = runCatching {
        if (module.updateJson.isEmpty() || module.remove || module.update || !module.enabled) {
            return@runCatching ModuleUpdateInfo.Empty
        }

        val request = Request.Builder().url(module.updateJson)
            .cacheControl(CacheControl.Builder().noCache().build())
            .build()
        val updateJson = ksuApp.updateHttpClient.newCall(request).readJson(timeoutMillis = 5_000)
        var version = updateJson.optString("version", "")
        version = sanitizeVersionString(version)
        val versionCode = updateJson.optLong("versionCode", 0L)
        val zipUrl = updateJson.optString("zipUrl", "")
        val changelog = updateJson.optString("changelog", "")

        if (versionCode <= module.versionCode || zipUrl.isEmpty()) {
            ModuleUpdateInfo.Empty
        } else {
            ModuleUpdateInfo(zipUrl, version, changelog, versionCode)
        }
    }
}
