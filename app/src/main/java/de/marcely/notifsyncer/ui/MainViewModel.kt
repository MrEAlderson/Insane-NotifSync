package de.marcely.notifsyncer.ui

import android.app.Application
import android.content.Context
import android.net.wifi.WifiManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import de.marcely.notifsyncer.MessengerApp
import de.marcely.notifsyncer.R
import de.marcely.notifsyncer.network.NetPacket
import de.marcely.notifsyncer.network.ConnectionStatus
import de.marcely.notifsyncer.security.SecurityManager
import de.marcely.notifsyncer.settings.SettingsManager
import de.marcely.notifsyncer.overlay.OverlayTypeFilter
import de.marcely.notifsyncer.overlay.OverlayPanelPosition
import de.marcely.notifsyncer.overlay.FloatingIconForm
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as MessengerApp
    private val wifiManager = application.getSystemService(Context.WIFI_SERVICE) as WifiManager

    val connectionStatus = app.connectionManager.connectionStatus
    val connectedPeers = app.connectionManager.connectedPeers
    val discoveredPairingPeers = app.connectionManager.discoveredPairingPeers

    val localIpAddress: StateFlow<String> = app.syncController.localIpAddress

    /** Same signal as the overlay's network warning (Wi-Fi/Ethernet or hotspot), so both agree. */
    val isNetworkConnected: StateFlow<Boolean> = app.syncController.hasLocalNetwork

    /** Looks at the network again, for devices whose network callbacks don't always arrive. */
    fun recheckNetwork() {
        app.syncController.onNetworkChanged()
    }

    private val _isPairingDialogOpen = MutableStateFlow(false)
    val isPairingDialogOpen = _isPairingDialogOpen.asStateFlow()

    private val _authorizedDevices = MutableStateFlow<List<SecurityManager.DeviceInfo>>(emptyList())
    val authorizedDevices = _authorizedDevices.asStateFlow()

    private val _hotspotWhitelist = MutableStateFlow(app.settingsManager.hotspotWhitelist)
    val hotspotWhitelist = _hotspotWhitelist.asStateFlow()

    private val _autoStartMode = MutableStateFlow(app.settingsManager.autoStartMode)
    val autoStartMode = _autoStartMode.asStateFlow()

    private val _automationMaxSearchSeconds = MutableStateFlow(app.settingsManager.automationMaxSearchSeconds)
    val automationMaxSearchSeconds = _automationMaxSearchSeconds.asStateFlow()

    private val _ssidWhitelist = MutableStateFlow(app.settingsManager.ssidWhitelist)
    val ssidWhitelist = _ssidWhitelist.asStateFlow()

    private val _appWhitelist = MutableStateFlow(app.settingsManager.appWhitelist)
    val appWhitelist = _appWhitelist.asStateFlow()

    private val _syncAllApps = MutableStateFlow(app.settingsManager.syncAllApps)
    val syncAllApps = _syncAllApps.asStateFlow()

    private val _showPersistentNotification = MutableStateFlow(app.settingsManager.showPersistentNotification)
    val showPersistentNotification = _showPersistentNotification.asStateFlow()

    private val _showNotifications = MutableStateFlow(app.settingsManager.showNotifications)
    val showNotifications = _showNotifications.asStateFlow()

    private val _appTheme = MutableStateFlow(app.settingsManager.appTheme)
    val appTheme = _appTheme.asStateFlow()

    private val _swipeSyncEnabled = MutableStateFlow(app.settingsManager.swipeSyncEnabled)
    val swipeSyncEnabled = _swipeSyncEnabled.asStateFlow()

    private val _overlayEnabled = MutableStateFlow(app.settingsManager.overlayEnabled)
    val overlayEnabled = _overlayEnabled.asStateFlow()

    private val _overlayIncludeLocalDevice = MutableStateFlow(app.settingsManager.overlayIncludeLocalDevice)
    val overlayIncludeLocalDevice = _overlayIncludeLocalDevice.asStateFlow()


    private val _overlayAutoStart = MutableStateFlow(app.settingsManager.overlayAutoStart)
    val overlayAutoStart = _overlayAutoStart.asStateFlow()


    private val _overlayIconSizeDp = MutableStateFlow(app.settingsManager.overlayIconSizeDp)
    val overlayIconSizeDp = _overlayIconSizeDp.asStateFlow()

    private val _overlayPanelPosition = MutableStateFlow(app.settingsManager.overlayPanelPosition)
    val overlayPanelPosition = _overlayPanelPosition.asStateFlow()

    private val _overlayPanelSizePercent = MutableStateFlow(app.settingsManager.overlayPanelSizePercent)
    val overlayPanelSizePercent = _overlayPanelSizePercent.asStateFlow()

    private val _overlayPanelMarginDp = MutableStateFlow(app.settingsManager.overlayPanelMarginDp)
    val overlayPanelMarginDp = _overlayPanelMarginDp.asStateFlow()

    private val _overlayIconBgColorHex = MutableStateFlow(app.settingsManager.overlayIconBgColorHex)
    val overlayIconBgColorHex = _overlayIconBgColorHex.asStateFlow()

    private val _overlayIconOpacity = MutableStateFlow(app.settingsManager.overlayIconOpacity)
    val overlayIconOpacity = _overlayIconOpacity.asStateFlow()

    private val _overlayIconForm = MutableStateFlow(app.settingsManager.overlayIconForm)
    val overlayIconForm = _overlayIconForm.asStateFlow()

    private val _overlaySwipeToCloseEnabled = MutableStateFlow(app.settingsManager.overlaySwipeToCloseEnabled)
    val overlaySwipeToCloseEnabled = _overlaySwipeToCloseEnabled.asStateFlow()

    private val _overlayDismissOnlyInOverlay = MutableStateFlow(app.settingsManager.overlayDismissOnlyInOverlay)
    val overlayDismissOnlyInOverlay = _overlayDismissOnlyInOverlay.asStateFlow()

    val overlayHeaderReversed = app.settingsManager.overlayHeaderReversedFlow.asStateFlow()
    val overlayHeadsUpEnabled = app.settingsManager.overlayHeadsUpEnabledFlow.asStateFlow()
    val overlayOtherAudioMode = app.settingsManager.overlayOtherAudioModeFlow.asStateFlow()
    val overlayPanelHeightPercent = app.settingsManager.overlayPanelHeightPercentFlow.asStateFlow()
    val overlayMaxConversationMessages = app.settingsManager.overlayMaxConversationMessagesFlow.asStateFlow()
    val overlayCollapsedConversationMessages = app.settingsManager.overlayCollapsedConversationMessagesFlow.asStateFlow()
    val overlayTapToExpand = app.settingsManager.overlayTapToExpandFlow.asStateFlow()
    val overlaySpeechEngine = app.settingsManager.overlaySpeechEngineFlow.asStateFlow()
    val overlayWhisperModel = app.settingsManager.overlayWhisperModelFlow.asStateFlow()
    val experimentalLanguageDetection = app.settingsManager.experimentalLanguageDetectionFlow.asStateFlow()
    /** Download state of each on-device speech model. */
    val speechModelStates = app.speechModelManager.states
    val overlayDelayedCounterReset = app.settingsManager.overlayDelayedCounterResetFlow.asStateFlow()
    val overlayCounterResetDelaySec = app.settingsManager.overlayCounterResetDelaySecFlow.asStateFlow()

    val overlayHideRemoteDeviceName = app.settingsManager.overlayHideRemoteDeviceNameFlow.asStateFlow()
    val overlayIconHideBackground = app.settingsManager.overlayIconHideBackgroundFlow.asStateFlow()
    val overlayShowImages = app.settingsManager.overlayShowImagesFlow.asStateFlow()
    private val _overlaySimpleNotificationCenter = MutableStateFlow(app.settingsManager.overlaySimpleNotificationCenter)
    val overlaySimpleNotificationCenter = _overlaySimpleNotificationCenter.asStateFlow()

    private val _overlayReplaceTextWithVoice = MutableStateFlow(app.settingsManager.overlayReplaceTextWithVoice)
    val overlayReplaceTextWithVoice = _overlayReplaceTextWithVoice.asStateFlow()

    private val _overlaySpeechLanguages = MutableStateFlow(app.settingsManager.overlaySpeechLanguages)
    val overlaySpeechLanguages = _overlaySpeechLanguages.asStateFlow()

    private val _overlayTtsVolume = MutableStateFlow(app.settingsManager.overlayTtsVolume)
    val overlayTtsVolume = _overlayTtsVolume.asStateFlow()
    val overlayTtsSpeechRate = app.settingsManager.overlayTtsSpeechRateFlow.asStateFlow()
    val overlaySoundEnabled = app.settingsManager.overlaySoundEnabledFlow.asStateFlow()
    val overlaySoundVolume = app.settingsManager.overlaySoundVolumeFlow.asStateFlow()
    val overlaySoundChannel = app.settingsManager.overlaySoundChannelFlow.asStateFlow()
    val overlayTtsChannel = app.settingsManager.overlayTtsChannelFlow.asStateFlow()
    val overlayTtsVoice = app.settingsManager.overlayTtsVoiceFlow.asStateFlow()

    fun setOverlayTtsChannel(channel: de.marcely.notifsyncer.overlay.OverlaySoundChannel) {
        app.settingsManager.overlayTtsChannel = channel
    }

    fun setOverlayTtsVoice(name: String) {
        app.settingsManager.overlayTtsVoice = name
    }

    val overlayTtsDetectLanguage = app.settingsManager.overlayTtsDetectLanguageFlow.asStateFlow()

    fun setOverlayTtsDetectLanguage(enabled: Boolean) {
        app.settingsManager.overlayTtsDetectLanguage = enabled
    }

    fun setOverlaySoundEnabled(enabled: Boolean) {
        app.settingsManager.overlaySoundEnabled = enabled
    }

    fun setOverlaySoundVolume(volume: Float) {
        app.settingsManager.overlaySoundVolume = volume
    }

    fun setOverlaySoundChannel(channel: de.marcely.notifsyncer.overlay.OverlaySoundChannel) {
        app.settingsManager.overlaySoundChannel = channel
    }

    /**
     * Reads settings from [uri] and, if that worked, restarts the app with them. Returns the
     * error message for the UI, or nothing on success (the process is replaced).
     */
    fun importSettings(uri: android.net.Uri) {
        viewModelScope.launch {
            val error = withContext(Dispatchers.IO) {
                try {
                    val json = app.contentResolver.openInputStream(uri)?.use { it.readBytes().decodeToString() }
                        ?: return@withContext app.getString(R.string.backup_read_failed)
                    app.settingsManager.importJson(json)
                    null
                } catch (e: IllegalArgumentException) {
                    e.message ?: app.getString(R.string.backup_not_settings)
                } catch (e: Exception) {
                    android.util.Log.e("MainViewModel", "Settings import failed", e)
                    app.getString(R.string.backup_read_failed)
                }
            }
            if (error != null) {
                _uiFeedback.emit(error)
            } else {
                restartApp()
            }
        }
    }

    /**
     * After an import (file or Google Drive): the backup holds the choice of speech engine, not its
     * model. If an on-device engine is selected and its model is missing here, download it.
     */
    private fun redownloadSpeechModelAfterImport() {
        val languageId = de.marcely.notifsyncer.overlay.stt.SpeechModel.LANGUAGE_ID
        if (app.settingsManager.experimentalLanguageDetection && !app.speechModelManager.isUsable(languageId)) {
            app.speechModelManager.download(languageId)
        }
        val settings = app.settingsManager
        if (!settings.consumeModelRedownloadAfterImport()) return
        if (!settings.overlayReplaceTextWithVoice) return
        val model = de.marcely.notifsyncer.overlay.stt.SpeechModel.forEngine(settings.overlaySpeechEngine, settings.overlayWhisperModel) ?: return
        if (app.speechModelManager.isUsable(model)) return
        app.speechModelManager.download(model)
        viewModelScope.launch {
            _uiFeedback.emit(app.getString(R.string.backup_model_again))
        }
    }

    /** Writes all settings to [uri], a file the user picked (any storage, Google Drive included). */
    fun exportSettings(uri: android.net.Uri) {
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) { writeSettings(uri) }
            _uiFeedback.emit(if (ok) app.getString(R.string.backup_exported) else app.getString(R.string.backup_write_failed))
        }
    }

    /**
     * Writes the settings, replacing the file's content. "wt" (truncate) isn't offered by every
     * provider; cloud providers treat plain "w" as replacing the whole file.
     */
    private fun writeSettings(uri: android.net.Uri): Boolean {
        val bytes = app.settingsManager.exportJson().toByteArray()
        for (mode in listOf("wt", "w")) {
            try {
                val written = app.contentResolver.openOutputStream(uri, mode)?.use { it.write(bytes) } != null
                if (written) return true
            } catch (e: Exception) {
                android.util.Log.w("MainViewModel", "Writing the backup with mode '$mode' failed", e)
            }
        }
        return false
    }

    /** Starts the app fresh, so every part (overlay, sync) runs with the imported settings. */
    private fun restartApp() {
        val launch = app.packageManager.getLaunchIntentForPackage(app.packageName) ?: return
        app.startActivity(android.content.Intent.makeRestartActivityTask(launch.component))
        Runtime.getRuntime().exit(0)
    }

    fun setOverlayTtsSpeechRate(rate: Float) {
        app.settingsManager.overlayTtsSpeechRate = rate
    }

    private val _destinationSharingEnabled = MutableStateFlow(app.settingsManager.destinationSharingEnabled)
    val destinationSharingEnabled = _destinationSharingEnabled.asStateFlow()

    private val _destinationSharingDirection = MutableStateFlow(app.settingsManager.destinationSharingDirection)
    val destinationSharingDirection = _destinationSharingDirection.asStateFlow()

    private val _destinationSharingRootLaunch = MutableStateFlow(app.settingsManager.destinationSharingRootLaunch)
    val destinationSharingRootLaunch = _destinationSharingRootLaunch.asStateFlow()

    private val _destinationSharingTimeoutMinutes =MutableStateFlow(app.settingsManager.destinationSharingTimeoutMinutes)
    val destinationSharingTimeoutMinutes = _destinationSharingTimeoutMinutes.asStateFlow()

    private val _isNotificationAccessGranted = MutableStateFlow(value = false)
    val isNotificationAccessGranted = _isNotificationAccessGranted.asStateFlow()

    private val _isLocationPermissionGranted = MutableStateFlow(value = false)
    val isLocationPermissionGranted = _isLocationPermissionGranted.asStateFlow()

    private val _refreshingDeviceIds = MutableStateFlow<Set<String>>(emptySet())

    /** Devices being connected right now: by a tap here, or by the automatic search. */
    val refreshingDeviceIds: StateFlow<Set<String>> = combine(
        _refreshingDeviceIds,
        app.connectionManager.searchTargets,
        app.connectionManager.connectedPeers
    ) { tapped, searched, connected -> (tapped + searched.orEmpty()) - connected }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    /** The running search for devices, for its remaining time. */
    val deviceSearch = app.connectionManager.search

    /** A search for devices is running (automatic or requested). */
    val isSearchingDevices: StateFlow<Boolean> = app.connectionManager.searchTargets
        .map { it != null }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    private val _isStealthModeActive = MutableStateFlow(app.settingsManager.stealthModeEnabled)
    val isStealthModeActive = _isStealthModeActive.asStateFlow()

    private val _uiFeedback = MutableSharedFlow<String>()
    val uiFeedback = _uiFeedback.asSharedFlow()

    private val refreshJobs = mutableMapOf<String, Job>()

    init {
        redownloadSpeechModelAfterImport()

        // Covers every change, including ones made by the peer (Deauthorize, SyncSettings) or
        // while the engine is being torn down, when engine events no longer reach us.
        viewModelScope.launch {
            app.securityManager.devicesVersion.collect {
                refreshAuthorizedDevices()
            }
        }

        viewModelScope.launch {
            app.syncController.protocolEvents.collect { message ->
                _uiFeedback.emit(message)
            }
        }
    }

    fun updatePermissionStatus(notificationGranted: Boolean, locationGranted: Boolean) {
        _isNotificationAccessGranted.value = notificationGranted
        _isLocationPermissionGranted.value = locationGranted
    }

    fun refreshAuthorizedDevices() {
        // Without waiting for them: once they are loaded, devicesVersion brings us here again.
        _authorizedDevices.value = app.securityManager.knownDevices()
        app.destinationSharingManager.updateShortcuts()
    }

    fun setDestinationSharingEnabled(enabled: Boolean) {
        app.settingsManager.destinationSharingEnabled = enabled
        _destinationSharingEnabled.value = enabled
        app.destinationSharingManager.updateShortcuts()
        // Destinations still waiting for their device must not go out once the feature is off.
        if (!enabled) app.destinationSharingManager.cancelAll()
    }

    fun setDestinationSharingDirection(direction: SettingsManager.DestinationSharingDirection) {
        app.settingsManager.destinationSharingDirection = direction
        _destinationSharingDirection.value = direction
        app.destinationSharingManager.updateShortcuts()
        if (!app.settingsManager.canSendDestinations) app.destinationSharingManager.cancelAll()
    }

    fun setDestinationSharingRootLaunch(enabled: Boolean) {
        app.settingsManager.destinationSharingRootLaunch = enabled
        _destinationSharingRootLaunch.value = enabled
    }

    fun setDestinationSharingTimeoutMinutes(minutes: Int) {
        app.settingsManager.destinationSharingTimeoutMinutes = minutes
        _destinationSharingTimeoutMinutes.value = minutes
    }

    val assistantActionsEnabled = app.settingsManager.assistantActionsEnabledFlow.asStateFlow()
    val assistantActionsForward = app.settingsManager.assistantActionsForwardFlow.asStateFlow()
    val assistantActionsReceive = app.settingsManager.assistantActionsReceiveFlow.asStateFlow()

    val assistantActionsAvailable = app.assistantActionsManager.available

    /** On the settings screen: DriveBy-Auto may have come or gone meanwhile. */
    fun refreshAssistantActionsAvailability() = app.assistantActionsManager.refreshAvailability()

    /** In the car it passes actions on, on the phone it carries them out: one or the other. */
    fun setAssistantActionsRole(inCar: Boolean) {
        setAssistantActionsForward(inCar)
        setAssistantActionsReceive(!inCar)
    }

    fun setAssistantActionsEnabled(enabled: Boolean) {
        if (enabled && !app.assistantActionsManager.available.value) return
        app.settingsManager.assistantActionsEnabled = enabled
        // Turning it on trusts the DriveBy-Auto installed now; off, the next one is asked anew.
        app.settingsManager.trustedDriveByAutoCert = if (enabled) {
            de.marcely.notifsyncer.assistant.AssistantActionsProvider.certDigest(app, de.marcely.notifsyncer.assistant.AssistantActionsProvider.DRIVE_BY_AUTO)
        } else null
    }

    fun setAssistantActionsForward(enabled: Boolean) {
        app.settingsManager.assistantActionsForward = enabled
    }

    fun setAssistantActionsReceive(enabled: Boolean) {
        app.settingsManager.assistantActionsReceive = enabled
    }

    fun setAutoStartMode(mode: SettingsManager.AutoStartMode) {
        app.settingsManager.autoStartMode = mode
        _autoStartMode.value = mode
        // "Off": a search that is already running must not carry on either.
        if (mode == SettingsManager.AutoStartMode.MANUAL) app.connectionManager.stopRunningSearch()
    }

    private val _stopSearchWhenAway = MutableStateFlow(app.settingsManager.stopSearchWhenAway)
    val stopSearchWhenAway = _stopSearchWhenAway.asStateFlow()

    fun setStopSearchWhenAway(enabled: Boolean) {
        app.settingsManager.stopSearchWhenAway = enabled
        _stopSearchWhenAway.value = enabled
    }

    fun setAutomationMaxSearchSeconds(seconds: Int) {
        app.settingsManager.automationMaxSearchSeconds = seconds
        _automationMaxSearchSeconds.value = seconds
        if (app.settingsManager.isSearchConstant) app.connectionManager.skipRetryPause()
    }

    fun setAppTheme(theme: SettingsManager.AppTheme) {
        app.settingsManager.appTheme = theme
        _appTheme.value = theme
    }

    fun setSwipeSyncEnabled(enabled: Boolean) {
        app.settingsManager.swipeSyncEnabled = enabled
        _swipeSyncEnabled.value = enabled
        app.connectionManager.sendEvent(NetPacket.SyncSettings(app.connectionManager.connectionStatus.value is ConnectionStatus.Connected, enabled))
    }

    fun addHotspotDevice(deviceId: String) = setHotspotWhitelist(app.settingsManager.hotspotWhitelist + deviceId)

    fun removeHotspotDevice(deviceId: String) = setHotspotWhitelist(app.settingsManager.hotspotWhitelist - deviceId)

    private fun setHotspotWhitelist(deviceIds: Set<String>) {
        app.settingsManager.hotspotWhitelist = deviceIds
        _hotspotWhitelist.value = deviceIds
        // The new list counts from now on, even after earlier connects by hand.
        app.connectionManager.userRequestedPeers.clear()
    }

    fun addSsid(ssid: String) {
        app.settingsManager.addSsid(ssid)
        _ssidWhitelist.value = app.settingsManager.ssidWhitelist
    }

    fun removeSsid(ssid: String) {
        app.settingsManager.removeSsid(ssid)
        _ssidWhitelist.value = app.settingsManager.ssidWhitelist
    }

    fun getCurrentSsid(): String? {
        @Suppress("DEPRECATION")
        val info = wifiManager.connectionInfo
        if ((info == null) || (info.bssid == null)) return null
        return info.ssid.removeSurrounding("\"")
    }

    fun connectAll() {
        val devices = _authorizedDevices.value
        for (device in devices) {
            if (!connectedPeers.value.contains(device.id) && !refreshingDeviceIds.value.contains(device.id)) {
                refreshConnection(device.id)
            }
        }
    }

    /** Stops the running search; automatic retries pause until the network changes or the user connects. */
    fun cancelConnecting() {
        val jobs = refreshJobs.values.toList()
        refreshJobs.clear()
        jobs.forEach { it.cancel() }
        _refreshingDeviceIds.value = emptySet()
        app.connectionManager.cancelSearch()
        viewModelScope.launch {
            _uiFeedback.emit(
                if (app.settingsManager.autoStartMode == SettingsManager.AutoStartMode.MANUAL) app.getString(R.string.event_search_stopped)
                else app.getString(R.string.event_connecting_paused)
            )
        }
    }

    fun disconnect() {
        app.connectionManager.closeByUser()
    }

    fun stopAll() {
        app.connectionManager.stop()
    }

    fun acceptPairing(request: NetPacket.PairingRequest) {
        viewModelScope.launch {
            app.connectionManager.acceptPairing(request)
            refreshAuthorizedDevices()
        }
    }

    fun initiatePairing() {
        app.connectionManager.initiatePairing()
    }

    fun openPairingDialog() {
        _isPairingDialogOpen.value = true
        app.connectionManager.startPairingDiscovery()
    }

    fun closePairingDialog() {
        _isPairingDialogOpen.value = false
        app.connectionManager.stopPairingDiscovery()
        if (connectionStatus.value !is ConnectionStatus.Connected) {
            app.connectionManager.disconnect()
            app.connectionManager.updateStatus(ConnectionStatus.Idle)
        }
    }

    override fun onCleared() {
        // The app was closed with "Pair Device" open: stop announcing that we are pairing.
        if (_isPairingDialogOpen.value) app.connectionManager.stopPairingDiscovery()
    }

    fun connectToPairingPeer(host: String, port: Int, peerName: String) {
        app.connectionManager.connectTo(host, port, peerName, onConnected = {
            initiatePairing()
        })
    }

    fun declinePairing() {
        app.connectionManager.declinePairing()
    }

    fun removeDevice(deviceId: String) {
        // Not in the view model's scope: closing the app right after must not undo it.
        app.connectionManagerScope.launch {
            if (app.connectionManager.currentPeerId == deviceId) {
                app.connectionManager.sendDeauthorize()
                delay(300.milliseconds)
                app.connectionManager.disconnect()
            }
            app.connectionManager.userClosedPeers.remove(deviceId)
            // Encrypts and stores the pairings: not on the main thread.
            withContext(Dispatchers.IO) { app.securityManager.removeDevice(deviceId) }

            refreshJobs[deviceId]?.cancel()
            refreshJobs.remove(deviceId)
            _refreshingDeviceIds.update { it - deviceId }

            if (app.securityManager.getAuthorizedDevices().isEmpty()) {
                stopAll()
            }

            refreshAuthorizedDevices()
        }
    }

    fun toggleDeviceSync(deviceId: String) {
        val device = _authorizedDevices.value.find { it.id == deviceId } ?: return
        val newState = !device.isSyncEnabled
        app.connectionManagerScope.launch {
            withContext(Dispatchers.IO) { app.securityManager.setDeviceSyncEnabled(deviceId, newState) }

            if (app.connectionManager.currentPeerId == deviceId) {
                app.connectionManager.sendEvent(NetPacket.SyncSettings(newState, app.settingsManager.swipeSyncEnabled))
            }

            refreshAuthorizedDevices()
        }
    }

    fun toggleAppWhitelist(packageName: String) {
        val current = app.settingsManager.appWhitelist.toMutableSet()
        if (current.contains(packageName)) current.remove(packageName) else current.add(packageName)
        app.settingsManager.appWhitelist = current
        _appWhitelist.value = current
    }

    fun setSyncAllApps(syncAll: Boolean) {
        app.settingsManager.syncAllApps = syncAll
        _syncAllApps.value = syncAll
    }

    fun setShowPersistentNotification(show: Boolean) {
        app.settingsManager.showPersistentNotification = show
        _showPersistentNotification.value = show
    }

    fun setShowNotifications(enabled: Boolean) {
        app.settingsManager.showNotifications = enabled
        _showNotifications.value = enabled
    }

    fun setOverlayEnabled(enabled: Boolean) {
        app.settingsManager.overlayEnabled = enabled
        _overlayEnabled.value = enabled
    }

    fun setOverlayIncludeLocalDevice(include: Boolean) {
        app.settingsManager.overlayIncludeLocalDevice = include
        _overlayIncludeLocalDevice.value = include
        app.overlayManager.checkConsistency()
    }

    val overlayContentTypes = app.settingsManager.overlayContentTypesFlow.asStateFlow()

    fun setOverlayContentType(type: de.marcely.notifsyncer.overlay.OverlayContentType, shown: Boolean) {
        val current = app.settingsManager.overlayContentTypes
        app.settingsManager.overlayContentTypes = if (shown) current + type else current - type
        app.overlayManager.checkConsistency()
    }

    fun setOverlayIconSizeDp(sizeDp: Int) {
        app.settingsManager.overlayIconSizeDp = sizeDp
        _overlayIconSizeDp.value = sizeDp
    }

    val overlayIconPosition = app.settingsManager.overlayIconPositionFlow.asStateFlow()

    fun setOverlayIconPosition(x: Int, y: Int) = app.settingsManager.setOverlayIconPosition(x, y)

    fun resetOverlayIconPosition() = app.settingsManager.resetOverlayIconPosition()

    fun setOverlayPanelPosition(position: OverlayPanelPosition) {
        app.settingsManager.overlayPanelPosition = position
        _overlayPanelPosition.value = position
    }

    fun setOverlayPanelSizePercent(percent: Int) {
        app.settingsManager.overlayPanelSizePercent = percent
        _overlayPanelSizePercent.value = percent
    }

    fun setOverlayPanelMarginDp(marginDp: Int) {
        app.settingsManager.overlayPanelMarginDp = marginDp
        _overlayPanelMarginDp.value = marginDp
    }

    fun setOverlayIconBgColorHex(hex: String) {
        app.settingsManager.overlayIconBgColorHex = hex
        _overlayIconBgColorHex.value = hex
    }

    fun setOverlayIconOpacity(opacity: Float) {
        app.settingsManager.overlayIconOpacity = opacity
        _overlayIconOpacity.value = opacity
    }

    fun setOverlayIconForm(form: FloatingIconForm) {
        app.settingsManager.overlayIconForm = form
        _overlayIconForm.value = form
    }

    fun setOverlaySwipeToCloseEnabled(enabled: Boolean) {
        app.settingsManager.overlaySwipeToCloseEnabled = enabled
        _overlaySwipeToCloseEnabled.value = enabled
    }

    fun setOverlayDismissOnlyInOverlay(enabled: Boolean) {
        app.settingsManager.overlayDismissOnlyInOverlay = enabled
        _overlayDismissOnlyInOverlay.value = enabled
    }

    fun setOverlayHeadsUpEnabled(enabled: Boolean) {
        app.settingsManager.overlayHeadsUpEnabled = enabled
    }

    val experimentalCarAppsEnabled = app.settingsManager.experimentalCarAppsEnabledFlow.asStateFlow()

    fun setExperimentalCarAppsEnabled(enabled: Boolean) {
        app.settingsManager.experimentalCarAppsEnabled = enabled
    }

    val carAppsShareEnabled = app.settingsManager.carAppsShareEnabledFlow.asStateFlow()

    fun setCarAppsShareEnabled(enabled: Boolean) {
        app.settingsManager.carAppsShareEnabled = enabled
    }

    val carAppsImagesOnMobileData = app.settingsManager.carAppsImagesOnMobileDataFlow.asStateFlow()

    fun setCarAppsImagesOnMobileData(enabled: Boolean) {
        app.settingsManager.carAppsImagesOnMobileData = enabled
    }

    val overlayCloseOnOutsideTap = app.settingsManager.overlayCloseOnOutsideTapFlow.asStateFlow()

    fun setOverlayCloseOnOutsideTap(enabled: Boolean) {
        app.settingsManager.overlayCloseOnOutsideTap = enabled
    }

    val locationHistoryEnabled = app.settingsManager.locationHistoryEnabledFlow.asStateFlow()

    fun setLocationHistoryEnabled(enabled: Boolean) {
        app.settingsManager.locationHistoryEnabled = enabled
        // Turning it off forgets what was kept: nothing stays behind unseen.
        if (!enabled) app.locationHistory.clear()
    }

    val locationHistoryDays = app.settingsManager.locationHistoryDaysFlow.asStateFlow()

    fun setLocationHistoryDays(days: Int) {
        app.settingsManager.locationHistoryDays = days
        app.locationHistory.prune(days)
    }

    val overlayClockHeadsUpEnabled = app.settingsManager.overlayClockHeadsUpEnabledFlow.asStateFlow()

    fun setOverlayClockHeadsUpEnabled(enabled: Boolean) {
        app.settingsManager.overlayClockHeadsUpEnabled = enabled
    }

    fun setOverlayOtherAudioMode(mode: de.marcely.notifsyncer.overlay.OverlayOtherAudioMode) {
        app.settingsManager.overlayOtherAudioMode = mode
    }

    fun setOverlayPanelHeightPercent(percent: Int) {
        app.settingsManager.overlayPanelHeightPercent = percent
    }

    fun setOverlayMaxConversationMessages(count: Int) {
        app.settingsManager.overlayMaxConversationMessages = count
    }

    fun setOverlayCollapsedConversationMessages(count: Int) {
        app.settingsManager.overlayCollapsedConversationMessages = count
    }

    fun setOverlayTapToExpand(enabled: Boolean) {
        app.settingsManager.overlayTapToExpand = enabled
    }

    fun setOverlaySpeechEngine(engine: de.marcely.notifsyncer.overlay.SpeechEngineType) {
        app.settingsManager.overlaySpeechEngine = engine
        // A loaded on-device model holds hundreds of MB; another engine doesn't need it.
        app.speechModelManager.releaseRecognizer()
    }

    fun setOverlayWhisperModel(size: de.marcely.notifsyncer.overlay.WhisperModelSize) {
        app.settingsManager.overlayWhisperModel = size
        app.speechModelManager.releaseRecognizer()
    }

    fun setExperimentalLanguageDetection(enabled: Boolean) {
        app.settingsManager.experimentalLanguageDetection = enabled
        val model = de.marcely.notifsyncer.overlay.stt.SpeechModel.LANGUAGE_ID
        if (enabled) {
            if (!app.speechModelManager.isUsable(model)) app.speechModelManager.download(model)
        } else {
            app.speechModelManager.cancelDownload(model)
            de.marcely.notifsyncer.overlay.stt.LanguageId.release()
        }
    }

    fun downloadSpeechModel(model: de.marcely.notifsyncer.overlay.stt.SpeechModel) {
        app.speechModelManager.download(model)
    }

    fun cancelSpeechModelDownload(model: de.marcely.notifsyncer.overlay.stt.SpeechModel) {
        app.speechModelManager.cancelDownload(model)
    }

    fun deleteSpeechModel(model: de.marcely.notifsyncer.overlay.stt.SpeechModel) {
        app.speechModelManager.delete(model)
    }

    fun setOverlayHeaderReversed(enabled: Boolean) {
        app.settingsManager.overlayHeaderReversed = enabled
    }

    fun setOverlayDelayedCounterReset(enabled: Boolean) {
        app.settingsManager.overlayDelayedCounterReset = enabled
    }

    fun setOverlayCounterResetDelaySec(seconds: Float) {
        app.settingsManager.overlayCounterResetDelaySec = seconds
    }

    fun setOverlayHideRemoteDeviceName(enabled: Boolean) {
        app.settingsManager.overlayHideRemoteDeviceName = enabled
    }

    fun setOverlayIconHideBackground(enabled: Boolean) {
        app.settingsManager.overlayIconHideBackground = enabled
    }

    fun setOverlayShowImages(enabled: Boolean) {
        app.settingsManager.overlayShowImages = enabled
    }

    fun setOverlaySimpleNotificationCenter(enabled: Boolean) {
        app.settingsManager.overlaySimpleNotificationCenter = enabled
        _overlaySimpleNotificationCenter.value = enabled
    }

    fun setOverlayReplaceTextWithVoice(enabled: Boolean) {
        app.settingsManager.overlayReplaceTextWithVoice = enabled
        _overlayReplaceTextWithVoice.value = enabled
    }

    fun setOverlaySpeechLanguages(languages: List<String>) {
        app.settingsManager.overlaySpeechLanguages = languages
        _overlaySpeechLanguages.value = app.settingsManager.overlaySpeechLanguages
    }

    fun setOverlayTtsVolume(volume: Float) {
        app.settingsManager.overlayTtsVolume = volume
        _overlayTtsVolume.value = volume
    }



    fun setOverlayAutoStart(enabled: Boolean) {
        app.settingsManager.overlayAutoStart = enabled
        _overlayAutoStart.value = enabled
    }

    fun refreshConnection(deviceId: String) {
        refreshJobs[deviceId]?.cancel()
        lateinit var job: Job
        job = viewModelScope.launch {
            try {
                _refreshingDeviceIds.update { it + deviceId }

                app.connectionManager.connectToDevice(deviceId)

                var connected = withTimeoutOrNull(12.seconds) {
                    connectedPeers.first { it.contains(deviceId) }
                } != null

                // A search that was already running took this request over (the engine runs one
                // at a time): wait for it to finish instead of reporting a timeout too early.
                if (!connected && app.connectionManager.searchTargets.value?.contains(deviceId) == true) {
                    connected = withTimeoutOrNull((app.settingsManager.automationMaxSearchSeconds + 5).seconds) {
                        combine(connectedPeers, app.connectionManager.searchTargets) { peers, targets ->
                            peers.contains(deviceId) || targets?.contains(deviceId) != true
                        }.first { it }
                        connectedPeers.value.contains(deviceId)
                    } == true
                }

                if (connected) {
                    _uiFeedback.emit(app.getString(R.string.event_reconnected))
                } else {
                    _uiFeedback.emit(app.getString(R.string.event_reconnect_timeout))
                }
            } finally {
                // Not if a newer attempt for the same device replaced this one.
                if (refreshJobs[deviceId] === job) {
                    _refreshingDeviceIds.update { it - deviceId }
                    refreshJobs.remove(deviceId)
                }
            }
        }
        refreshJobs[deviceId] = job
    }

    fun toggleStealthMode() {
        val newState = !app.settingsManager.stealthModeEnabled
        app.settingsManager.stealthModeEnabled = newState
        _isStealthModeActive.value = newState
        if (newState) {
            viewModelScope.launch {
                _uiFeedback.emit(app.getString(R.string.event_stealth_enabled))
            }
        }
    }

    fun retryConnection() {
        app.connectionManager.stop()
        app.connectionManager.start()
        // The new engine doesn't know that the pairing screen is open.
        if (_isPairingDialogOpen.value) app.connectionManager.startPairingDiscovery()
    }
}
