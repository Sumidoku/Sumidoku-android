package org.sumidoku.android.core.translation.di

import android.content.Context
import androidx.room.Room
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import org.sumidoku.android.core.translation.data.TranslationCacheDao
import org.sumidoku.android.core.translation.data.TranslationDatabase

@Module
@InstallIn(SingletonComponent::class)
object TranslationModule {
    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): TranslationDatabase =
        Room.databaseBuilder(context, TranslationDatabase::class.java, "sumidoku_translation.db").build()

    @Provides
    fun provideDao(database: TranslationDatabase): TranslationCacheDao = database.dao()
}
