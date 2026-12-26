package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.example.ui.QuickDropApp
import com.example.ui.QuickDropViewModel
import com.example.ui.theme.QuickDropTheme

class MainActivity : ComponentActivity() {
    private val viewModel: QuickDropViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            QuickDropTheme {
                QuickDropApp(
                    viewModel = viewModel,
                    onExit = { finish() },
                )
            }
        }
    }
}
