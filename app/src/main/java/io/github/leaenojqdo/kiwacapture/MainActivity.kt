package io.github.leaenojqdo.kiwacapture

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import io.github.leaenojqdo.kiwacapture.ui.KiwaCaptureRoot
import io.github.leaenojqdo.kiwacapture.ui.KiwaCaptureViewModel

class MainActivity : ComponentActivity() {
    private val viewModel: KiwaCaptureViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            KiwaCaptureRoot(viewModel = viewModel)
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshBatteryStatus()
        viewModel.refreshStaging()
    }
}
