package com.copiloto.feature.settings

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.Build
import com.copiloto.core.common.AppError
import com.copiloto.core.common.AppResult
import com.copiloto.core.domain.SpanishPhoneticNormalizer
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

data class InstalledApp(
    val packageName: String,
    val label: String,
)

data class InstalledAppRow(
    val app: InstalledApp,
    val added: Boolean,
)

/** Lógica pura de deduplicación, ordenación y filtrado de apps instaladas. */
object InstalledAppsFilter {
    private fun normalize(value: String): String = SpanishPhoneticNormalizer.normalizeText(value)

    fun sortAndDedupe(apps: List<InstalledApp>): List<InstalledApp> {
        val byPackage = LinkedHashMap<String, InstalledApp>()
        for (raw in apps) {
            val pkg = raw.packageName.trim()
            if (pkg.isEmpty()) continue
            val label = raw.label.trim().takeIf { it.isNotEmpty() } ?: pkg
            val existing = byPackage[pkg]
            if (existing == null || (existing.label == existing.packageName && label != pkg)) {
                byPackage[pkg] = InstalledApp(pkg, label)
            }
        }
        return byPackage.values.sortedWith(
            compareBy<InstalledApp>({ normalize(it.label) }, { it.packageName.lowercase(Locale.ROOT) }),
        )
    }

    fun filterRows(
        installed: List<InstalledApp>,
        query: String,
        blockedPackages: Set<String>,
    ): List<InstalledAppRow> {
        val sorted = sortAndDedupe(installed)
        val normalizedQuery = normalize(query)
        val rawQuery = query.trim().lowercase(Locale.ROOT)
        val filtered = if (normalizedQuery.isEmpty()) {
            sorted
        } else {
            sorted.filter { app ->
                normalize(app.label).contains(normalizedQuery) ||
                    app.packageName.lowercase(Locale.ROOT).contains(rawQuery)
            }
        }
        return filtered.map { InstalledAppRow(it, it.packageName in blockedPackages) }
    }
}

/** Fuente desacoplada de aplicaciones lanzables (testeable con fakes). */
interface InstalledAppsLookup {
    suspend fun listLaunchableApps(): AppResult<List<InstalledApp>>
    suspend fun loadIcon(packageName: String): Drawable? = null
}

class AndroidInstalledAppsLookup(
    context: Context,
) : InstalledAppsLookup {
    private val appContext = context.applicationContext
    private val packageManager: PackageManager = appContext.packageManager

    override suspend fun listLaunchableApps(): AppResult<List<InstalledApp>> = withContext(Dispatchers.IO) {
        try {
            val launchIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val resolveInfos = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.queryIntentActivities(launchIntent, PackageManager.ResolveInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                packageManager.queryIntentActivities(launchIntent, 0)
            }
            val apps = ArrayList<InstalledApp>(resolveInfos.size)
            for (info in resolveInfos) {
                val pkg = info.activityInfo?.packageName?.trim().orEmpty()
                if (pkg.isEmpty()) continue
                val label = runCatching { info.loadLabel(packageManager)?.toString() }
                    .getOrNull()
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?: pkg
                apps.add(InstalledApp(pkg, label))
            }
            AppResult.Success(InstalledAppsFilter.sortAndDedupe(apps))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppResult.Failure(AppError.Unexpected("No se pudo leer la lista de aplicaciones: ${e.message}", e))
        }
    }

    override suspend fun loadIcon(packageName: String): Drawable? = withContext(Dispatchers.IO) {
        try {
            packageManager.getApplicationIcon(packageName)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }
}

interface BlockedPackageRepository {
    val blockedPackages: Flow<Set<String>>
    suspend fun addPackage(packageName: String)
    suspend fun removePackage(packageName: String)
}

class SettingsBlockedPackageRepository(
    private val settingsStore: com.copiloto.core.platform.SettingsStore,
) : BlockedPackageRepository {
    override val blockedPackages: Flow<Set<String>> = settingsStore.extraBlockedPackages
    override suspend fun addPackage(packageName: String) = settingsStore.addBlockedPackage(packageName)
    override suspend fun removePackage(packageName: String) = settingsStore.removeBlockedPackage(packageName)
}
