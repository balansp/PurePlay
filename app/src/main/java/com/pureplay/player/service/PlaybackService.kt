package com.pureplay.player.service

import android.app.PendingIntent
import android.content.Intent
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.pureplay.player.MainActivity
import com.pureplay.player.R
import com.pureplay.player.data.metadata.MetadataExtractor
import com.pureplay.player.domain.playback.PlaybackController
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.runBlocking
import javax.inject.Inject

/**
 * Foreground media-playback service. Media3 posts the media notification and promotes the
 * service to the foreground while playing; it is demoted (no wake lock held) when paused.
 */
@UnstableApi
@AndroidEntryPoint
class PlaybackService : MediaSessionService() {

    @Inject lateinit var controller: PlaybackController
    @Inject lateinit var receivers: ReceiverManager
    @Inject lateinit var metadata: MetadataExtractor

    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val player = SessionPlayer(controller, receivers) { uri -> metadata.embeddedArtwork(uri) }
        setMediaNotificationProvider(
            DefaultMediaNotificationProvider.Builder(this).build().apply { setSmallIcon(R.drawable.ic_notification) },
        )
        val intent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaSession.Builder(this, player).setSessionActivity(intent).build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val playing = controller.state.value.playback.isPlaying
        if (!playing) {
            runBlocking { controller.persistNow() }
            stopSelf()
        }
    }

    override fun onDestroy() {
        runBlocking { controller.persistNow() }
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }
}
