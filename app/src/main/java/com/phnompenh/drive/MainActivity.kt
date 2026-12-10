package com.phnompenh.drive

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.phnompenh.drive.audio.CityAudioEngine
import com.phnompenh.drive.ui.DriveScreen
import com.phnompenh.drive.ui.theme.PhnomPenhDriveTheme

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        hideSystemBars()

        setContent {
            PhnomPenhDriveTheme {
                DriveScreen(
                    onRadioChanged = { _ ->
                        // Car/moto & city traffic sounds are handled by CityAudioEngine
                    }
                )
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    private fun hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    override fun onPause() {
        CityAudioEngine.stop()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        CityAudioEngine.start()
    }

    override fun onDestroy() {
        CityAudioEngine.stop()
        super.onDestroy()
    }
}
