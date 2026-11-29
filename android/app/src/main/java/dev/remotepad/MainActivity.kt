package dev.remotepad

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.remotepad.net.ConnectionState
import dev.remotepad.ui.ConnectScreen
import dev.remotepad.ui.GamepadScreen
import dev.remotepad.ui.RemotePadTheme
import dev.remotepad.ui.SettingsScreen
import dev.remotepad.ui.TouchpadScreen
import dev.remotepad.ui.layout.LayoutEditorScreen
import dev.remotepad.ui.layout.LayoutPlayerScreen
import dev.remotepad.ui.layout.LayoutsScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            RemotePadTheme {
                val vm: AppViewModel = viewModel()
                val state by vm.state.collectAsStateWithLifecycle()
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    if (vm.settingsOpen) {
                        SettingsScreen(vm)
                        return@Surface
                    }
                    when (val s = state) {
                        is ConnectionState.Connected -> when (vm.screen) {
                            Screen.Touchpad -> TouchpadScreen(vm, s)
                            Screen.Gamepad -> GamepadScreen(vm, s)
                            Screen.Layouts -> LayoutsScreen(vm)
                            Screen.LayoutPlay -> vm.currentLayout?.let { LayoutPlayerScreen(vm, it, s) } ?: LayoutsScreen(vm)
                            Screen.LayoutEdit -> vm.currentLayout?.let { LayoutEditorScreen(vm, it) } ?: LayoutsScreen(vm)
                        }
                        else -> ConnectScreen(vm, s)
                    }
                }
            }
        }
    }
}
