package com.gluview.app.di

import android.content.Context
import androidx.room.Room
import com.gluview.app.data.local.eco.EcoRecordDatabase
import com.gluview.app.data.local.eco.RoomEcoRecordStore
import com.gluview.app.data.sibionics.EcoRecordStore
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
internal object EcoModule {
    @Provides
    @Singleton
    fun provideEcoRecordStore(@ApplicationContext context: Context): EcoRecordStore =
        RoomEcoRecordStore(Room.databaseBuilder(context, EcoRecordDatabase::class.java, EcoRecordDatabase.NAME).build().dao())
}
