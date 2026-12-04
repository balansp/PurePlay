package com.pureplay.player.di

import com.pureplay.player.data.repository.LibraryRepository
import com.pureplay.player.data.repository.LibrarySource
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
abstract class BindingsModule {
    @Binds
    abstract fun librarySource(impl: LibraryRepository): LibrarySource
}
