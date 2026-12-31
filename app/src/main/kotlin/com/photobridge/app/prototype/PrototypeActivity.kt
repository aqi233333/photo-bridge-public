package com.photobridge.app.prototype

import android.Manifest
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import com.photobridge.app.prototype.domain.Page
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.runtime.mutableStateOf
import com.photobridge.app.prototype.ui.PhotoBridgeApp
import com.photobridge.app.prototype.ui.Store
import com.photobridge.app.prototype.ui.MediaAccess
import com.photobridge.app.prototype.ui.ToastTone

class PrototypeActivity : ComponentActivity() {
    private var store: Store? = null
    private var pendingAttachDevice: UsbDevice? = null

    private fun attachedDevice(intent: Intent?): UsbDevice? =
        if (intent?.action == UsbManager.ACTION_USB_DEVICE_ATTACHED)
            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE) else null

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            val access = mediaAccess()
            store?.onPermission(access)
            if (access == MediaAccess.NONE) {
                store?.showToast("需要照片访问权限才能读取已有项目和照片", ToastTone.WARN)
            }
        }

    private fun mediaPermissions() = when {
        Build.VERSION.SDK_INT >= 34 -> arrayOf(
            Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
        )
        Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES)
        else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    private fun mediaAccess(): MediaAccess {
        fun granted(permission: String) =
            ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
        return when {
            granted(mediaPermissions().first()) -> MediaAccess.FULL
            Build.VERSION.SDK_INT >= 34 && granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) ->
                MediaAccess.PARTIAL
            else -> MediaAccess.NONE
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val displayPrefs = getSharedPreferences("display", MODE_PRIVATE)
        val clockwise = mutableStateOf(displayPrefs.getBoolean("landscape_clockwise", true))
        val avoidCutout = mutableStateOf(displayPrefs.getBoolean("avoid_display_cutout", false))
        fun applyDirection(value: Boolean) {
            requestedOrientation = if (value) {
                ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE
            } else {
                ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            }
        }
        applyDirection(clockwise.value)
        pendingAttachDevice = attachedDevice(intent)
        enableEdgeToEdge()
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        setContent {
            val scope = rememberCoroutineScope()
            val store = remember {
                Store(scope, applicationContext).also { this@PrototypeActivity.store = it }
            }
            LaunchedEffect(Unit) {
                store.onRequestPermission = { permissionLauncher.launch(mediaPermissions()) }
                val access = mediaAccess()
                store.onPermission(access)
                if (access == MediaAccess.NONE) permissionLauncher.launch(mediaPermissions())
                pendingAttachDevice?.let {
                    store.connectCameraFromUsb(it)
                    pendingAttachDevice = null
                }
            }
            Box(Modifier.fillMaxSize()) {
                PhotoBridgeApp(
                    store = store,
                    clockwise = clockwise.value,
                    onDirectionChange = { value ->
                        if (value != clockwise.value) {
                            displayPrefs.edit().putBoolean("landscape_clockwise", value).apply()
                            clockwise.value = value
                            applyDirection(value)
                        }
                    },
                    avoidCutout = avoidCutout.value,
                    onAvoidCutoutChange = { value ->
                        displayPrefs.edit().putBoolean("avoid_display_cutout", value).apply()
                        avoidCutout.value = value
                    },
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        val current = store ?: return
        val access = mediaAccess()
        if (access != current.mediaAccess || access == MediaAccess.PARTIAL) {
            current.onPermission(access)
        } else if (current.state.page == Page.EDITOR && current.state.photoId == null &&
            current.permissionGranted && !current.libraryLoading
        ) {
            current.refreshLibrary()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val device = attachedDevice(intent) ?: return
        val current = store
        if (current != null) current.connectCameraFromUsb(device) else pendingAttachDevice = device
    }

    override fun onDestroy() {
        store?.close()
        super.onDestroy()
    }
}
