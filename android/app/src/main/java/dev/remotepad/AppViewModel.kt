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
import dev.remotepad.keyboard.KeySink
import dev.remotepad.keyboard.KeyboardController
import dev.remotepad.net.ConnectionState
import dev.remotepad.net.RemoteClient
import dev.remotepad.protocol.Protocol
import dev.remotepad.touchpad.TouchpadSettings
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** Which control surface is shown while connected. */
enum class Screen { Touchpad, Gamepad }

class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("remotepad", Context.MODE_PRIVATE)

    val client = RemoteClient(viewModelScope)
    val state: StateFlow<ConnectionState> = client.state

    var screen by mutableStateOf(Screen.Touchpad)

    val gamepad = GamepadController { state, reliable -> client.gamepad(state, reliable) }

    val keyboard = KeyboardController(object : KeySink {
        override fun key(usage: Int, pressed: Boolean) = client.key(usage, pressed)
        override fun text(text: String) = client.text(text)
    })

    var host by mutableStateOf(prefs.getString("host", "") ?: "")
    var port by mutableStateOf(prefs.getString("port", Protocol.DEFAULT_PORT.toString()) ?: "")
    var token by mutableStateOf(prefs.getString("token", "") ?: "")
    var settings by mutableStateOf(loadSettings())
        private set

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
            }
        }
    }

    fun connect() {
        // Accept "192.168.1.23:47800", as the server prints it.
        var h = host.trim()
        var p = port.trim()
        Regex("""^(.+):(\d{1,5})$""").matchEntire(h)?.let { m ->
            h = m.groupValues[1]
            p = m.groupValues[2]
        }
        host = h
        port = p
        prefs.edit {
            putString("host", h)
            putString("port", p)
            putString("token", token.trim())
        }
        val deviceName = "${Build.MANUFACTURER} ${Build.MODEL}"
        viewModelScope.launch {
            client.connect(h, p.toIntOrNull() ?: Protocol.DEFAULT_PORT, token.trim(), deviceName)
        }
    }

    fun disconnect() = client.disconnect()

    fun updateSettings(s: TouchpadSettings) {
        settings = s
        prefs.edit {
            putFloat("sensitivity", s.sensitivity)
            putFloat("acceleration", s.acceleration)
            putFloat("scrollSpeed", s.scrollSpeed)
            putBoolean("naturalScroll", s.naturalScroll)
        }
    }

    private fun loadSettings(): TouchpadSettings {
        val d = TouchpadSettings()
        return TouchpadSettings(
            sensitivity = prefs.getFloat("sensitivity", d.sensitivity),
            acceleration = prefs.getFloat("acceleration", d.acceleration),
            scrollSpeed = prefs.getFloat("scrollSpeed", d.scrollSpeed),
            naturalScroll = prefs.getBoolean("naturalScroll", d.naturalScroll),
        )
    }

    override fun onCleared() {
        client.disconnect()
        wifiLock?.release()
    }
}
