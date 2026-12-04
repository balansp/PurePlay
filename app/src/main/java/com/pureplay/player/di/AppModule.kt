package com.pureplay.player.di

import android.content.Context
import androidx.room.Room
import com.pureplay.player.data.database.PurePlayDatabase
import com.pureplay.player.data.database.QueueDao
import com.pureplay.player.data.repository.RoomPlaybackPersistence
import com.pureplay.player.domain.playback.PlaybackController
import com.pureplay.player.domain.safety.ReceiverSafetyGuard
import com.pureplay.player.domain.shuffle.ShuffleEngine
import com.pureplay.player.service.LocalTransport
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import javax.inject.Named
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides @Singleton @Named("app")
    fun appScope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @Provides @Singleton
    fun database(@ApplicationContext context: Context): PurePlayDatabase =
        Room.databaseBuilder(context, PurePlayDatabase::class.java, "pureplay.db").build()

    @Provides
    fun queueDao(db: PurePlayDatabase): QueueDao = db.queueDao()

    @Provides @Singleton
    fun localTransport(@ApplicationContext context: Context): LocalTransport = LocalTransport(context)

    @Provides @Singleton
    fun safetyGuard(): ReceiverSafetyGuard = ReceiverSafetyGuard()

    @Provides @Singleton
    fun playbackController(
        @Named("app") scope: CoroutineScope,
        persistence: RoomPlaybackPersistence,
        local: LocalTransport,
    ): PlaybackController = PlaybackController(scope, persistence, ShuffleEngine(), local)
}
