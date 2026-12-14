package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.calculateWindowSizeClass
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.ui.MainViewModel
import com.example.ui.OpenSmsApp
import com.example.ui.theme.OpenSmsTheme

class MainActivity : ComponentActivity() {
    @OptIn(ExperimentalMaterial3WindowSizeClassApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as OpenSmsApplication
        setContent {
            val widthSizeClass = calculateWindowSizeClass(this).widthSizeClass
            val mainViewModel: MainViewModel = viewModel(
                factory = MainViewModel.Factory(app.container, applicationContext)
            )
            OpenSmsTheme {
                OpenSmsApp(
                    viewModel = mainViewModel,
                    widthSizeClass = widthSizeClass
                )
            }
        }
    }
}
