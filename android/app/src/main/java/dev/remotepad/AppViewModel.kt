package dev.remotepad

import android.app.Application
import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.remotepad.gamepad.GamepadController
import dev.remotepad.layout.ControlSink
import dev.remotepad.layout.Layout
import dev.remotepad.layout.LayoutStore
import dev.remotepad.layout.rebind
import dev.remotepad.layout.remapKey
import dev.remotepad.ui.Haptics
import dev.remotepad.protocol.MouseButton
import dev.remotepad.protocol.Pad
import kotlinx.coroutines.Dispatchers
import java.io.File
import dev.remotepad.keyboard.KeySink
import dev.remotepad.keyboard.KeyboardController
import dev.remotepad.net.ConnectionState
import dev.remotepad.net.Discovery
import dev.remotepad.net.FoundServer
import dev.remotepad.net.PairedServer
import dev.remotepad.net.PairingLink
import dev.remotepad.net.RemoteClient
import dev.remotepad.net.ServerStore
import dev.remotepad.protocol.Crypto
import android.Manifest
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import dev.remotepad.protocol.Protocol
import dev.remotepad.touchpad.TouchpadSettings
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** Which screen is shown while connected. */
enum class Screen { Touchpad, Gamepad, Layouts, LayoutPlay, LayoutEdit }

class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("remotepad", Context.MODE_PRIVATE)

    val client = RemoteClient(viewModelScope)
    val state: StateFlow<ConnectionState> = client.state

    var screen by mutableStateOf(Screen.Touchpad)

    // --- Custom layouts ---------------------------------------------------
    private val layoutStore = LayoutStore(File(app.filesDir, "layouts.json"))
    // One writer at a time, so saves land in order.
    private val saveDispatcher = Dispatchers.IO.limitedParallelism(1)
    var layouts by mutableStateOf(layoutStore.load())
        private set
    private var currentLayoutId by mutableStateOf<String?>(null)
    val currentLayout: Layout? get() = layouts.find { it.id == currentLayoutId }

    fun openLayout(id: String) {
        currentLayoutId = id
        screen = Screen.LayoutPlay
    }

    fun editLayout(id: String) {
        currentLayoutId = id
        screen = Screen.LayoutEdit
    }

    /** Adds or replaces a layout. */
    fun saveLayout(layout: Layout) {
        layouts = if (layouts.any { it.id == layout.id }) {
            layouts.map { if (it.id == layout.id) layout else it }
        } else {
            layouts + layout
        }
        persistLayouts()
    }

    fun addLayout(layout: Layout): Layout {
        saveLayout(layout)
        return layout
    }

    fun deleteLayout(id: String) {
        layouts = layouts.filterNot { it.id == id }
        persistLayouts()
    }

    private fun persistLayouts() {
        val snapshot = layouts
        viewModelScope.launch(saveDispatcher) { layoutStore.save(snapshot) }
    }

    /** Where layout controls send input. */
    val controlSink: ControlSink = object : ControlSink {
        override fun key(usage: Int, pressed: Boolean) = client.key(usage, pressed)
        override fun mouseButton(button: MouseButton, pressed: Boolean) = client.button(button, pressed)
        override fun mouseMove(dx: Int, dy: Int) = client.move(dx, dy)
        override fun scroll(dx: Int, dy: Int) = client.scroll(dx, dy)
        override fun text(text: String) = client.text(text)
        override fun padButton(bit: Int, pressed: Boolean) = gamepad.setButton(bit, pressed)
        override fun padTrigger(left: Boolean, pressed: Boolean) = gamepad.setTrigger(left, pressed)
        override fun padTriggerValue(left: Boolean, value: Float) = gamepad.setTriggerValue(left, value)
        override fun padStick(left: Boolean, x: Float, y: Float) = gamepad.setStick(left, x, y)
        override fun padDpad(bits: Int) = gamepad.setButtons(Pad.DPAD_ALL, bits)
    }

    val gamepad = GamepadController { state, reliable -> client.gamepad(state, reliable) }

    val keyboard = KeyboardController(object : KeySink {
        override fun key(usage: Int, pressed: Boolean) = client.key(usage, pressed)
        override fun text(text: String) = client.text(text)
    })

    var settings by mutableStateOf(loadSettings())
        private set

    /** Settings screen shown over everything (works connected or not). */
    var settingsOpen by mutableStateOf(false)

    val haptics = Haptics(app).apply { enabled = prefs.getBoolean("vibration", true) }
    var vibrationEnabled by mutableStateOf(haptics.enabled)
        private set

    var rumbleEnabled by mutableStateOf(prefs.getBoolean("rumble", true))
        private set
    var autoLayouts by mutableStateOf(prefs.getBoolean("autoLayouts", true))
        private set

    fun changeRumble(on: Boolean) {
        rumbleEnabled = on
        prefs.edit { putBoolean("rumble", on) }
        if (!on) haptics.rumble(0f)
    }

    /** Deliver touches as they happen instead of once per screen frame (see MainActivity). */
    var lowLatencyTouch by mutableStateOf(prefs.getBoolean("lowLatencyTouch", true))
        private set

    fun changeLowLatencyTouch(on: Boolean) {
        lowLatencyTouch = on
        prefs.edit { putBoolean("lowLatencyTouch", on) }
    }

    /** The latency screen (tap the ms reading). */
    var latencyOpen by mutableStateOf(false)

    /** Controls copied in the layout editor, to paste into this or another layout. */
    var controlClip by mutableStateOf<dev.remotepad.layout.ControlClip?>(null)

    fun changeAutoLayouts(on: Boolean) {
        autoLayouts = on
        prefs.edit { putBoolean("autoLayouts", on) }
    }

    /** The app in front on the PC (null when not connected). */
    val activeApp: StateFlow<String?> = client.activeApp

    /** The first layout whose app list matches [app] (substring, any case). */
    fun layoutForApp(app: String): Layout? = layouts.firstOrNull { l ->
        l.apps.any { it.isNotBlank() && app.contains(it.trim(), ignoreCase = true) }
    }

    fun setLayoutApps(id: String, apps: List<String>) {
        layouts.find { it.id == id }?.let { saveLayout(it.copy(apps = apps.map(String::trim).filter(String::isNotEmpty).distinct())) }
    }

    fun changeVibration(on: Boolean) {
        vibrationEnabled = on
        haptics.enabled = on
        prefs.edit { putBoolean("vibration", on) }
    }

    /** Sets the keys of every control named [name] in the layouts with ids in [layoutIds]. */
    fun rebind(name: String, usages: List<Int>, layoutIds: Set<String>) {
        layouts = layouts.map { if (it.id in layoutIds) it.rebind(name, usages) else it }
        persistLayouts()
    }

    /** Replaces key [from] with [to] in the layouts with ids in [layoutIds]. */
    fun remapKey(from: Int, to: Int, layoutIds: Set<String>) {
        layouts = layouts.map { if (it.id in layoutIds) it.remapKey(from, to) else it }
        persistLayouts()
    }

    // --- Paired PCs, discovery, connecting ---------------------------------
    private val serverStore = ServerStore(File(app.filesDir, "servers.json"))
    var servers by mutableStateOf(serverStore.load().sortedByDescending { it.lastUsed })
        private set
    /** PCs answering on the network right now, by server id. */
    var found by mutableStateOf<Map<String, FoundServer>>(emptyMap())
        private set
    var autoConnect by mutableStateOf(prefs.getBoolean("autoConnect", true))
        private set
    /** Android 17+: may we talk to devices on the local network? */
    var localNetworkAllowed by mutableStateOf(checkLocalNetwork())
        private set
    /** A note for the user that isn't a connection error (e.g. a bad QR code). */
    var message by mutableStateOf<String?>(null)
    /** Set after the user disconnects or an attempt fails, so we don't keep retrying. */
    private var autoConnectPaused = false
    private var busy = false
    private var discoveryJob: Job? = null
    private val deviceName = "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}"

    // Stops the phone's Wi-Fi power saving from adding lag spikes while connected.
    private val wifiLock = app.getSystemService(WifiManager::class.java)?.let { wm ->
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            WifiManager.WIFI_MODE_FULL_LOW_LATENCY
        } else {
            @Suppress("DEPRECATION")
            WifiManager.WIFI_MODE_FULL_HIGH_PERF
        }
        wm.createWifiLock(mode, "RemotePad").apply { setReferenceCounted(false) }
    }

    init {
        viewModelScope.launch {
            state.collect { s ->
                if (s is ConnectionState.Connected) {
                    wifiLock?.acquire()
                } else {
                    wifiLock?.release()
                    // The PC released everything when the session ended.
                    keyboard.reset()
                }
                updateDiscovery()
            }
        }
        // Game rumble → the phone's vibrator.
        client.onRumble = { strong, weak ->
            if (rumbleEnabled || (strong == 0 && weak == 0)) haptics.rumble(maxOf(strong, weak) / 255f)
        }
        // Open the matching layout when the app in front on the PC changes.
        viewModelScope.launch {
            activeApp.collect { app ->
                if (app == null || !autoLayouts || settingsOpen) return@collect
                val match = layoutForApp(app) ?: return@collect
                if (screen != Screen.LayoutEdit && !(screen == Screen.LayoutPlay && currentLayout?.id == match.id)) {
                    openLayout(match.id)
                }
            }
        }
        // Forget PCs that stopped answering.
        viewModelScope.launch {
            while (true) {
                delay(2000)
                val cutoff = System.currentTimeMillis() - 6000
                if (found.values.any { it.seenAt < cutoff }) found = found.filterValues { it.seenAt >= cutoff }
            }
        }
    }

    private fun checkLocalNetwork(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.CINNAMON_BUN ||
            ContextCompat.checkSelfPermission(getApplication(), Manifest.permission.ACCESS_LOCAL_NETWORK) ==
            PackageManager.PERMISSION_GRANTED

    /** Call after the permission prompt, and when the app comes back to the front. */
    fun refreshLocalNetworkPermission() {
        localNetworkAllowed = checkLocalNetwork()
        updateDiscovery()
    }

    /** Searches the network while not connected (and allowed to). */
    private fun updateDiscovery() {
        val shouldRun = localNetworkAllowed && state.value !is ConnectionState.Connected
        if (shouldRun && discoveryJob == null) {
            discoveryJob = viewModelScope.launch {
                Discovery.search(extraHosts = { servers.flatMap { it.hosts } }).collect(::onFound)
            }
        } else if (!shouldRun) {
            discoveryJob?.cancel()
            discoveryJob = null
            found = emptyMap()
        }
    }

    private fun onFound(f: FoundServer) {
        found = found + (f.serverId to f)
        // Connect by itself to the most recently used PC when it shows up.
        val last = servers.firstOrNull() ?: return
        if (autoConnect && !autoConnectPaused && !busy && f.serverId == last.serverId &&
            state.value is ConnectionState.Disconnected
        ) {
            connectTo(last, userAction = false)
        }
    }

    fun changeAutoConnect(on: Boolean) {
        autoConnect = on
        prefs.edit { putBoolean("autoConnect", on) }
    }

    /** Connects to a paired PC: where it was just seen, else its remembered addresses. */
    fun connectTo(server: PairedServer, userAction: Boolean = true) {
        if (busy) return
        if (userAction) {
            autoConnectPaused = false
            message = null
        }
        val seenAt = found[server.serverId]
        val hosts = (listOfNotNull(seenAt?.host) + server.hosts).distinct()
        if (hosts.isEmpty()) {
            message = "Haven't found “${server.name}” on this network yet. Is the server running?"
            return
        }
        busy = true
        viewModelScope.launch {
            try {
                for (host in hosts) {
                    when (val r = client.connect(host, seenAt?.port ?: server.port, server.auth(), deviceName)) {
                        is RemoteClient.Outcome.Connected -> {
                            saveServer(server.usedAt(host, System.currentTimeMillis()))
                            return@launch
                        }
                        is RemoteClient.Outcome.Failed -> if (!r.tryOtherAddresses) break
                    }
                }
                autoConnectPaused = true
            } finally {
                busy = false
            }
        }
    }

    /** Pairs using a scanned QR code (trying each address it lists). */
    fun pair(link: PairingLink) {
        val hosts = (link.hosts + listOfNotNull(link.serverId?.let { found[it]?.host })).distinct()
        pairWith(hosts, link.port, link.code, link.serverId)
    }

    /** Pairs using a typed address (`host` or `host:port`) and code. */
    fun pairManually(address: String, code: String) {
        val normalized = Crypto.normalizePairingCode(code)
        if (normalized == null) {
            message = "That isn't a complete pairing code (16 letters and digits)."
            return
        }
        val m = Regex("""^\s*([^:\s]+)(?::(\d{1,5}))?\s*$""").matchEntire(address)
        if (m == null) {
            message = "Enter the PC's address, like 192.168.1.23"
            return
        }
        pairWith(listOf(m.groupValues[1]), m.groupValues[2].toIntOrNull() ?: Protocol.DEFAULT_PORT, normalized, null)
    }

    private fun pairWith(hosts: List<String>, port: Int, code: String, serverId: String?) {
        if (busy) return
        message = null
        autoConnectPaused = false
        if (hosts.isEmpty()) {
            message = "The QR code has no PC address. Use Enter code and type the address."
            return
        }
        busy = true
        viewModelScope.launch {
            try {
                val auth = RemoteClient.Auth.Pair(code, serverId?.let { Crypto.fromHex(it) })
                for (host in hosts) {
                    when (val r = client.connect(host, port, auth, deviceName)) {
                        is RemoteClient.Outcome.Connected -> {
                            val p = r.paired ?: return@launch
                            saveServer(
                                PairedServer(
                                    serverId = p.serverId,
                                    name = p.serverName,
                                    deviceId = p.deviceId,
                                    secret = p.secret,
                                    port = port,
                                ).usedAt(host, System.currentTimeMillis()),
                            )
                            return@launch
                        }
                        is RemoteClient.Outcome.Failed -> if (!r.tryOtherAddresses) break
                    }
                }
            } finally {
                busy = false
            }
        }
    }

    private fun saveServer(server: PairedServer) {
        servers = (listOf(server) + servers.filterNot { it.serverId == server.serverId })
            .sortedByDescending { it.lastUsed }
        val snapshot = servers
        viewModelScope.launch(saveDispatcher) { serverStore.save(snapshot) }
    }

    fun forget(server: PairedServer) {
        servers = servers.filterNot { it.serverId == server.serverId }
        val snapshot = servers
        viewModelScope.launch(saveDispatcher) { serverStore.save(snapshot) }
    }

    fun disconnect() {
        autoConnectPaused = true
        client.disconnect()
    }

    fun updateSettings(s: TouchpadSettings) {
        settings = s
        prefs.edit {
            putFloat("sensitivity", s.sensitivity)
            putFloat("acceleration", s.acceleration)
            putFloat("scrollSpeed", s.scrollSpeed)
            putBoolean("naturalScroll", s.naturalScroll)
            putBoolean("scrollStrip", s.scrollStrip)
        }
    }

    private fun loadSettings(): TouchpadSettings {
        val d = TouchpadSettings()
        return TouchpadSettings(
            sensitivity = prefs.getFloat("sensitivity", d.sensitivity),
            acceleration = prefs.getFloat("acceleration", d.acceleration),
            scrollSpeed = prefs.getFloat("scrollSpeed", d.scrollSpeed),
            naturalScroll = prefs.getBoolean("naturalScroll", d.naturalScroll),
            scrollStrip = prefs.getBoolean("scrollStrip", d.scrollStrip),
        )
    }

    override fun onCleared() {
        client.disconnect()
        wifiLock?.release()
    }
}
