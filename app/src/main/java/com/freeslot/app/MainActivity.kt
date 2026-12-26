package com.freeslot.app

import android.Manifest
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.freeslot.app.ui.FreeSlotAppScreen
import com.freeslot.app.ui.FreeSlotTheme
import com.freeslot.app.ui.FreeSlotViewModel
import com.freeslot.app.ui.PortraitCaptureActivity
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions

class MainActivity : ComponentActivity() {
    private val viewModel: FreeSlotViewModel by viewModels()

    private val calendarPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        viewModel.onPermissionUpdated()
        if (!granted) {
            viewModel.showSnack("未授予日历读取权限，您仍可使用手动日程功能")
        }
    }

    private val qrScanLauncher = registerForActivityResult(ScanContract()) { result ->
        val raw = result.contents
        if (!raw.isNullOrBlank()) {
            viewModel.handleBindInput(raw)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleIncomingIntent(intent)

        setContent {
            FreeSlotTheme {
                val uiState by viewModel.uiState.collectAsStateWithLifecycle()
                FreeSlotAppScreen(
                    state = uiState,
                    viewModel = viewModel,
                    onRequestCalendarPermission = {
                        calendarPermissionLauncher.launch(Manifest.permission.READ_CALENDAR)
                    },
                    onLaunchQrScanner = {
                        val opts = ScanOptions().apply {
                            setCaptureActivity(PortraitCaptureActivity::class.java)
                            setOrientationLocked(true)
                            setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                            setPrompt("请扫描网页后台「日程同步」中的绑定二维码")
                            setBeepEnabled(false)
                        }
                        qrScanLauncher.launch(opts)
                    },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshLocalData()
    }

    private fun handleIncomingIntent(intent: Intent?) {
        val data = intent?.dataString ?: return
        if (data.startsWith("freeslot://", ignoreCase = true)) {
            viewModel.handleBindInput(data)
        }
    }
}
