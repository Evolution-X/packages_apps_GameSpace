/*
 * SPDX-FileCopyrightText: 2025 DerpFest AOSP
 * SPDX-FileCopyrightText: 2026 crDroid Android Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.crdroid.gamespace.data

import android.app.ActivityManager
import android.app.usage.StorageStatsManager
import android.content.Context
import android.content.SharedPreferences
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.os.storage.StorageManager
import android.text.format.Formatter
import android.util.Log
import android.widget.Toast
import com.crdroid.gamespace.R
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class GameOptimizationManager @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val prefs: SharedPreferences = context.getSharedPreferences(
        "game_optimization_settings",
        Context.MODE_PRIVATE
    )

    var isMemoryManagementEnabled: Boolean
        get() = prefs.getBoolean(KEY_MEMORY_MANAGEMENT, false)
        set(value) = prefs.edit().putBoolean(KEY_MEMORY_MANAGEMENT, value).apply()

    var isCacheManagementEnabled: Boolean
        get() = prefs.getBoolean(KEY_CACHE_MANAGEMENT, false)
        set(value) = prefs.edit().putBoolean(KEY_CACHE_MANAGEMENT, value).apply()

    fun optimizeGameLaunch(packageName: String) {
        if (isMemoryManagementEnabled) {
            boostMemory(packageName)
        }
        if (isCacheManagementEnabled) {
            optimizeGameCache(packageName)
        }
    }

    fun boostMemory(exclude: String?) {
        val freed = clearBackgroundProcesses(exclude)
        val message = if (freed > 0) {
            context.getString(R.string.game_memory_freed, Formatter.formatShortFileSize(context, freed))
        } else {
            context.getString(R.string.game_memory_optimal)
        }
        Handler(Looper.getMainLooper()).post {
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        }
    }

    private fun clearBackgroundProcesses(exclude: String?): Long {
        val activityManager = context.getSystemService(ActivityManager::class.java)
        val targets = activityManager.runningAppProcesses.orEmpty().filter { info ->
            info.importance >= ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED &&
                info.pkgList?.contains(exclude) != true
        }
        if (targets.isEmpty()) return 0L
        // Don't sum up the PSS of the targets, reading it takes seconds with many cached apps
        val availableBefore = activityManager.availableMemory()
        targets.flatMap { it.pkgList.orEmpty().asList() }.distinct()
            .forEach { activityManager.killBackgroundProcesses(it) }
        // The processes are still exiting at this point, callers run on a worker thread
        Thread.sleep(MEMORY_SETTLE_MS)
        return (activityManager.availableMemory() - availableBefore).coerceAtLeast(0L)
    }

    private fun ActivityManager.availableMemory(): Long =
        ActivityManager.MemoryInfo().also { getMemoryInfo(it) }.availMem

    // Clearing also drops shader and code caches, so only do it when storage is actually low
    private fun optimizeGameCache(packageName: String) {
        try {
            val dataDir = Environment.getDataDirectory()
            val lowBytes = context.getSystemService(StorageManager::class.java).getStorageLowBytes(dataDir)
            if (dataDir.usableSpace >= lowBytes) return
            val pm = context.packageManager
            val userId = ActivityManager.getCurrentUser()
            val appInfo = pm.getApplicationInfoAsUser(packageName, 0, userId)
            val cacheSize = context.getSystemService(StorageStatsManager::class.java)
                .queryStatsForPackage(appInfo.storageUuid, packageName, UserHandle.of(userId))
                .cacheBytes
            if (cacheSize <= CACHE_THRESHOLD) return
            pm.deleteApplicationCacheFilesAsUser(packageName, userId, null)
        } catch (e: Exception) {
            Log.w(TAG, "Unable to optimize cache for $packageName", e)
        }
    }

    companion object {
        private const val TAG = "GameOptimization"
        private const val KEY_MEMORY_MANAGEMENT = "memory_management"
        private const val KEY_CACHE_MANAGEMENT = "cache_management"
        private const val MEMORY_SETTLE_MS = 1000L
        private const val CACHE_THRESHOLD = 100 * 1024 * 1024L
    }
}
