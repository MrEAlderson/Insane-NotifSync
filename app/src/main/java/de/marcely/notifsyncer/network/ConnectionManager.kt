package de.marcely.notifsyncer.network

import de.marcely.notifsyncer.MessengerApp
import de.marcely.notifsyncer.SyncEvent
import de.marcely.notifsyncer.settings.SettingsManager
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.*

class ConnectionManager(private val app: MessengerApp) {
    private val _engine = MutableStateFlow<SyncEngine?>(null)

    @OptIn(ExperimentalCoroutinesApi::class)
    val connectionStatus: StateFlow<ConnectionStatus> = _engine.flatMapLatest { it?.connectionStatus ?: flowOf(ConnectionStatus.Idle) }
        .stateIn(app.connectionManagerScope, SharingStarted.Eagerly, ConnectionStatus.Idle)

    @OptIn(ExperimentalCoroutinesApi::class)
    val events = _engine.flatMapLatest { it?.events ?: flowOf(emptyList()) }
        .stateIn(app.connectionManagerScope, SharingStarted.Eagerly, emptyList())

    @OptIn(ExperimentalCoroutinesApi::class)
    val incomingEvents = _engine.flatMapLatest { it?.incomingEvents ?: MutableSharedFlow() }
        .shareIn(app.connectionManagerScope, SharingStarted.Eagerly)

    @OptIn(ExperimentalCoroutinesApi::class)
    val connectedPeers = _engine.flatMapLatest { it?.connectedPeers ?: flowOf(emptySet()) }
        .stateIn(app.connectionManagerScope, SharingStarted.Eagerly, emptySet())

    val currentPeerId: String? get() = _engine.value?.currentPeerId

    companion object {
        const val PROTOCOL_MAGIC = 0x494E534E // "INSN"
        const val PROTOCOL_VERSION = 1
    }

    fun start() {
        stop() // Ensure clean state
        val newEngine = if (app.settingsManager.selectedRole == SettingsManager.Role.SERVER) {
            ServerSyncEngine(app)
        } else {
            ClientSyncEngine(app)
        }
        _engine.value = newEngine
        newEngine.start()
    }

    fun stop() {
        val engine = _engine.value ?: return
        engine.stop()
        engine.shutdown()
        _engine.value = null
    }

    fun disconnect() {
        _engine.value?.disconnect()
    }

    fun sendEvent(event: SyncEvent) {
        _engine.value?.sendEvent(event)
    }

    fun sendDeauthorize() {
        _engine.value?.sendDeauthorize()
    }

    fun clearLog() {
        _engine.value?.clearLog()
    }

    fun updateStatus(status: ConnectionStatus) {
        _engine.value?.updateStatus(status)
    }

    suspend fun acceptPairing(request: SyncEvent.PairingRequest) {
        _engine.value?.acceptPairing(request)
    }

    fun initiatePairing() {
        _engine.value?.initiatePairing()
    }

    fun declinePairing() {
        _engine.value?.declinePairing()
    }
}
