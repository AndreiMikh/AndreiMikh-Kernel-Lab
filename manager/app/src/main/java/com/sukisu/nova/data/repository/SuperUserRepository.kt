package com.sukisu.nova.data.repository

import com.sukisu.nova.data.model.AppInfo
import com.sukisu.nova.data.model.AppList

interface SuperUserRepository {
    suspend fun getAppList(force: Boolean = false): Result<AppList>
    suspend fun refreshProfiles(currentApps: List<AppInfo>): Result<List<AppInfo>>
}
