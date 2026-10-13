package dev.raka.nfile

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.raka.nfile.ui.App
import dev.raka.nfile.ui.NFileTheme
import dev.raka.nfile.fs.SevenZip
import dev.raka.nfile.ui.Onboarding

class MainActivity : ComponentActivity() {
    private var granted by mutableStateOf(false)
    private var state: AppState? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        // Packaged as a "library" so it is extracted where the OS allows exec (see native/build-7zz.sh).
        SevenZip.exe = applicationInfo.nativeLibraryDir + "/lib7zz.so"
        super.onCreate(savedInstanceState)
        granted = Environment.isExternalStorageManager()
        setContent {
            NFileTheme {
                if (granted) {
                    val s = state ?: AppState(this).also { state = it }
                    val notif = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
                    LaunchedEffect(Unit) {
                        if (Build.VERSION.SDK_INT >= 33 && !s.prefs.askedNotifications) {
                            s.prefs.askedNotifications = true
                            notif.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    }
                    App(s)
                } else {
                    Onboarding {
                        startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        granted = Environment.isExternalStorageManager()
        state?.onResume()
    }

    // Before Compose focus handling, so shortcuts work without a focused node. Dialogs have their own windows.
    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        state?.onKey(event) == true || super.dispatchKeyEvent(event)
}
