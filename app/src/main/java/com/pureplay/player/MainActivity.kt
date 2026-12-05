package com.pureplay.player

import android.Manifest
import android.content.ComponentName
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.pureplay.player.service.PlaybackService
import com.pureplay.player.ui.devices.DeviceSelectorDialog
import com.pureplay.player.ui.devices.DevicesViewModel
import com.pureplay.player.ui.folders.FolderBrowserActions
import com.pureplay.player.ui.folders.FolderBrowserScreen
import com.pureplay.player.ui.folders.FolderBrowserViewModel
import com.pureplay.player.ui.player.AudioInfoDialog
import com.pureplay.player.ui.player.SoundModeDialog
import com.pureplay.player.ui.player.PlayerScreen
import com.pureplay.player.ui.player.PlayerViewModel
import com.pureplay.player.ui.playlist.ActivePlaylistActions
import com.pureplay.player.ui.playlist.ActivePlaylistScreen
import com.pureplay.player.ui.theme.PurePlayTheme
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import com.pureplay.player.domain.model.ConnectionState

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    private val playerViewModel: PlayerViewModel by viewModels()
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var lastVolumeToast = 0L

    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}
    private val phoneStatePermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) playerViewModel.receivers.startCallMonitoring()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        lifecycleScope.launch {
            playerViewModel.controller.restore()
            playerViewModel.receivers.autoReconnect()
        }
        lifecycleScope.launch {
            playerViewModel.messages.collect { Toast.makeText(this@MainActivity, it, Toast.LENGTH_SHORT).show() }
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)

        // Android 12+ needs READ_PHONE_STATE to see call state. Only receiver playback needs it (local
        // playback pauses via audio focus), so ask once a receiver is first connected. Denial is fine.
        if (Build.VERSION.SDK_INT >= 31 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED
        ) lifecycleScope.launch {
            playerViewModel.receivers.state.first { it.connection == ConnectionState.CONNECTED }
            phoneStatePermission.launch(Manifest.permission.READ_PHONE_STATE)
        }

        setContent { PurePlayTheme { PurePlayRoot(playerViewModel) } }
    }

    @OptIn(UnstableApi::class)
    override fun onStart() {
        super.onStart()
        // Idempotent; picks up a READ_PHONE_STATE grant made in system Settings.
        playerViewModel.receivers.startCallMonitoring()
        // Binding a controller creates the MediaSession (notification, lock screen controls).
        controllerFuture = MediaController.Builder(this, SessionToken(this, ComponentName(this, PlaybackService::class.java))).buildAsync()
    }

    override fun onStop() {
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        lifecycleScope.launch { playerViewModel.controller.persistNow() }
        super.onStop()
    }

    /**
     * While a receiver session is active, hardware volume keys control the receiver (through the
     * safety guard) instead of phone media volume, and show PurePlay's volume overlay. Consuming the
     * key here also prevents the system volume panel, so the two never appear together. During
     * local playback the key is not consumed and normal Android behaviour applies.
     */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (isVolumeKey(keyCode) && playerViewModel.receivers.isRemoteActive) {
            val up = keyCode == KeyEvent.KEYCODE_VOLUME_UP
            lifecycleScope.launch {
                val refusal = playerViewModel.onVolumeKey(up)
                val now = System.currentTimeMillis()
                if (refusal != null && now - lastVolumeToast > 2_000) {
                    lastVolumeToast = now
                    Toast.makeText(this@MainActivity, refusal, Toast.LENGTH_SHORT).show()
                }
            }
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (isVolumeKey(keyCode) && playerViewModel.receivers.isRemoteActive) return true
        return super.onKeyUp(keyCode, event)
    }

    private fun isVolumeKey(keyCode: Int) = keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN
}

@Composable
private fun PurePlayRoot(playerViewModel: PlayerViewModel) {
    var showBrowser by rememberSaveable { mutableStateOf(false) }
    var showDevices by rememberSaveable { mutableStateOf(false) }
    var showInfo by rememberSaveable { mutableStateOf(false) }
    var showSoundModes by rememberSaveable { mutableStateOf(false) }
    var showPlaylist by rememberSaveable { mutableStateOf(false) }

    val state by playerViewModel.uiState.collectAsStateWithLifecycle()
    val volumeOverlay by playerViewModel.volumeOverlay.collectAsStateWithLifecycle()

    if (showBrowser) {
        val vm: FolderBrowserViewModel = hiltViewModel()
        val browser by vm.state.collectAsStateWithLifecycle()
        val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            uri?.let { vm.onRootAdded(it.toString()) }
        }
        val context = androidx.compose.ui.platform.LocalContext.current
        LaunchedEffect(browser.message) {
            browser.message?.let { Toast.makeText(context, it, Toast.LENGTH_SHORT).show(); vm.consumeMessage() }
        }
        FolderBrowserScreen(
            state = browser,
            actions = FolderBrowserActions(
                onBack = { if (!vm.up()) showBrowser = false },
                onOpen = vm::open,
                onToggle = vm::toggle,
                onQuery = vm::setQuery,
                onAddRoot = { picker.launch(null) },
                onAddToPlaylist = { vm.commit(playNow = false) { showBrowser = false } },
                onPlayNow = { vm.commit(playNow = true) { showBrowser = false } },
                onRequestCounts = vm::requestCounts,
                onClearSelection = vm::clearSelection,
                onTapFile = vm::tapFile,
                scrollFor = vm::scrollFor,
                onScroll = vm::onScroll,
                onBreadcrumb = vm::navigateTo,
                onToggleAll = vm::toggleAll,
                onPlayAll = { vm.playAll(shuffle = false) { showBrowser = false } },
                onShufflePlay = { vm.playAll(shuffle = true) { showBrowser = false } },
            ),
        )
        return
    }

    if (showPlaylist) {
        val playlist by playerViewModel.playlist.collectAsStateWithLifecycle()
        BackHandler { showPlaylist = false }
        // Reuses the player's existing actions: no extra receiver commands on open/close.
        ActivePlaylistScreen(
            state = playlist,
            actions = ActivePlaylistActions(
                onBack = { showPlaylist = false },
                onTrackClick = playerViewModel.actions.onTrackClick,
                onRemoveTrack = playerViewModel.actions.onRemoveTrack,
                onPlayPause = playerViewModel.actions.onPlayPause,
                onNext = playerViewModel.actions.onNext,
            ),
            volumeOverlay = volumeOverlay,
        )
        return
    }

    // Remembered: a new instance on every recomposition (each position tick) would defeat skipping.
    val playerActions = remember(playerViewModel) {
        playerViewModel.actions.copy(
            onFolders = { showBrowser = true },
            onPlaylist = { showPlaylist = true },
            onDevices = { showDevices = true },
            onAudioInfo = { showInfo = true },
            onSoundMode = { showSoundModes = true },
        )
    }
    PlayerScreen(
        state = state,
        actions = playerActions,
        volumeOverlay = volumeOverlay,
    )

    if (showDevices) {
        val vm: DevicesViewModel = hiltViewModel()
        val receiver by vm.receiverState.collectAsStateWithLifecycle()
        val discovered by vm.discovered.collectAsStateWithLifecycle()
        val scanning by vm.scanning.collectAsStateWithLifecycle()
        LaunchedEffect(Unit) { vm.refresh() }
        DeviceSelectorDialog(
            receiver = receiver,
            discovered = discovered,
            scanning = scanning,
            onRefresh = { vm.refresh() },
            onManual = { vm.refresh(it) },
            onSelect = { vm.connect(it) },
            onUseLocal = { vm.useLocal() },
            onDismiss = { showDevices = false },
        )
    }

    if (showSoundModes) {
        val sm = state.soundMode
        if (sm == null) showSoundModes = false // receiver gone: nothing to select
        else {
            LaunchedEffect(Unit) { playerViewModel.refreshSoundMode() }
            SoundModeDialog(sm, onSelect = { m -> playerViewModel.selectSoundMode(m) { showSoundModes = false } }, onDismiss = { showSoundModes = false })
        }
    }

    if (showInfo) {
        val c by playerViewModel.controllerState.collectAsStateWithLifecycle()
        val r by playerViewModel.receivers.state.collectAsStateWithLifecycle()
        val track = c.playback.currentTrack
        if (track == null) showInfo = false
        else AudioInfoDialog(track, c.playback.transport, c.delivery, r) { showInfo = false }
    }
}
