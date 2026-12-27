package com.gluview.app.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.preferencesDataStoreFile
import com.gluview.app.data.datastore.SettingsCopy
import com.gluview.app.data.datastore.SureDataStore
import com.gluview.app.demo.DemoMode
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun provideSettingsCopy(@ApplicationContext context: Context): SettingsCopy =
        SettingsCopy(PreferenceDataStoreFactory.create(corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() }) {
            context.preferencesDataStoreFile(DemoMode.prefsName + "_copy")
        })

    @Provides
    @Singleton
    fun provideDataStore(@ApplicationContext context: Context, copy: SettingsCopy): DataStore<Preferences> =
        // Mesmo arquivo de sempre ("gluview_prefs"); na demonstração (P5), um arquivo próprio.
        SureDataStore(PreferenceDataStoreFactory.create(corruptionHandler = ReplaceFileCorruptionHandler { copy.restore() }) {
            context.preferencesDataStoreFile(DemoMode.prefsName)
        })
}
