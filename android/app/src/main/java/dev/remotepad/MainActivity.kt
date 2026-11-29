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
import dev.remotepad.ui.TouchpadScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            RemotePadTheme {
                val vm: AppViewModel = viewModel()
                val state by vm.state.collectAsStateWithLifecycle()
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    when (val s = state) {
                        is ConnectionState.Connected -> when (vm.screen) {
                            Screen.Touchpad -> TouchpadScreen(vm, s)
                            Screen.Gamepad -> GamepadScreen(vm, s)
                        }
                        else -> ConnectScreen(vm, s)
                    }
                }
            }
        }
    }
}
