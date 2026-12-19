package com.esp32remote.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.esp32remote.app.ui.AppRoot
import com.esp32remote.app.ui.theme.EspRemoteTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as RainMakerApp).container
        setContent {
            EspRemoteTheme {
                AppRoot(container)
            }
        }
    }
}
