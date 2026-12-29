// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.update

import android.content.Context
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import de.darksoon.radiowave.core.data.update.UpdateSource
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object UpdateSourceModule {
    @Provides
    @Singleton
    fun provideUpdateSource(@ApplicationContext context: Context): UpdateSource =
        PlayUpdateSource(context.packageName) { AppUpdateManagerFactory.create(context) }
}
