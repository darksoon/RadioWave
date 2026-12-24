// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.update

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import de.darksoon.radiowave.core.data.update.UpdateSource
import de.darksoon.radiowave.core.data.update.UpdateStore
import de.darksoon.radiowave.core.model.update.AppVersion
import java.time.LocalDate
import javax.inject.Singleton
import okhttp3.OkHttpClient

@Module
@InstallIn(SingletonComponent::class)
object UpdateSourceModule {
    @Provides
    @Singleton
    fun provideUpdateSource(
        @ApplicationContext context: Context,
        store: UpdateStore,
        client: OkHttpClient,
    ): UpdateSource {
        val releases = GitHubReleases(client)
        return GitHubUpdateSource(
            store = store,
            installed = installedVersion(context),
            fromPlayStore = installer(context) == GitHubUpdateSource.PLAY_STORE_PACKAGE,
            isOnline = { isOnline(context) },
            today = { LocalDate.now().toEpochDay() },
            latest = releases::latest,
        )
    }

    private fun installedVersion(context: Context): AppVersion? = runCatching {
        AppVersion.parse(context.packageManager.getPackageInfo(context.packageName, 0).versionName)
    }.getOrNull()

    private fun installer(context: Context): String? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            context.packageManager.getInstallSourceInfo(context.packageName).installingPackageName
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getInstallerPackageName(context.packageName)
        }
    }.getOrNull()

    /** Without a connection nothing is asked and the day is not used up. */
    private fun isOnline(context: Context): Boolean {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val capabilities = manager.getNetworkCapabilities(manager.activeNetwork) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }
}
