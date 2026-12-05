package com.chessbridge.mobile.mode.shizuku

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import com.chessbridge.mobile.BuildConfig
import com.chessbridge.mobile.aidl.IShellService
import com.chessbridge.mobile.data.BoardStateRepository
import com.chessbridge.mobile.data.BridgeMode
import com.chessbridge.mobile.data.BridgeState
import com.chessbridge.mobile.data.ShizukuConnection
import rikka.shizuku.Shizuku

class ShizukuController(
    private val appContext: Context,
    private val onAccessibilityReady: () -> Unit,
    private val onNeedAccessibilityFallback: () -> Unit,
    private val onBinderDead: () -> Unit
) {
    companion object {
        const val REQ_CODE_SHIZUKU = 4101
        private const val SHIZUKU_PKG = "moe.shizuku.privileged.api"
    }

    private var shellService: IShellService? = null
    private var bound = false
    private var pendingStart = false

    private val userServiceArgs by lazy {
        Shizuku.UserServiceArgs(
            ComponentName(appContext.packageName, ShizukuShellService::class.java.name)
        )
            .daemon(false)
            .processNameSuffix("shizuku_shell")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
    }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            shellService = IShellService.Stub.asInterface(service)
            bound = true
            BoardStateRepository.setShizukuConnection(ShizukuConnection.CONNECTED)
            BoardStateRepository.appendLog("Shizuku UserService connected")
            enableAccessibilityViaShizukuOrFallback()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            shellService = null
            bound = false
            BoardStateRepository.appendLog("Shizuku UserService disconnected")
        }
    }

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        BoardStateRepository.setShizukuConnection(ShizukuConnection.CONNECTED)
        BoardStateRepository.appendLog("Shizuku binder received")
        if (pendingStart) {
            pendingStart = false
            startMode()
        }
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        bound = false
        shellService = null
        BoardStateRepository.setShizukuConnection(ShizukuConnection.DISCONNECTED)
        BoardStateRepository.appendLog("Shizuku binder died")
        onBinderDead()
    }

    private val permissionResultListener =
        Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            if (requestCode == REQ_CODE_SHIZUKU) {
                if (grantResult == PackageManager.PERMISSION_GRANTED) {
                    BoardStateRepository.setShizukuConnection(ShizukuConnection.CONNECTED)
                    BoardStateRepository.appendLog("Shizuku permission granted")
                    bindAndEnableAccessibility()
                } else {
                    BoardStateRepository.appendLog("Shizuku permission denied; checking Accessibility fallback")
                    ensureAccessibilityOrFallback()
                }
            }
        }

    fun register() {
        Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
        Shizuku.addBinderDeadListener(binderDeadListener)
        Shizuku.addRequestPermissionResultListener(permissionResultListener)
        refreshConnectionStatus()
    }

    fun unregister() {
        Shizuku.removeBinderReceivedListener(binderReceivedListener)
        Shizuku.removeBinderDeadListener(binderDeadListener)
        Shizuku.removeRequestPermissionResultListener(permissionResultListener)
        unbindUserService()
    }

    fun isShizukuInstalled(): Boolean {
        return try {
            appContext.packageManager.getPackageInfo(SHIZUKU_PKG, 0)
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun isAccessibilityEnabled(): Boolean {
        val am = appContext.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
            ?: return false
        val enabledList = am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
        val expectedComponent = ComponentName(appContext, ChessAccessibilityService::class.java).flattenToString()
        val expectedShort = "${appContext.packageName}/${ChessAccessibilityService::class.java.name}"
        if (enabledList.any {
                val id = it.resolveInfo?.serviceInfo?.let { si -> "${si.packageName}/${si.name}" }
                id == expectedComponent || id == expectedShort
            }
        ) {
            return true
        }
        val raw = Settings.Secure.getString(
            appContext.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        return raw.split(':').any { it.equals(expectedComponent, ignoreCase = true) || it.equals(expectedShort, ignoreCase = true) }
    }

    fun startMode() {
        BoardStateRepository.setMode(BridgeMode.SHIZUKU_ACCESSIBILITY)
        BoardStateRepository.setShizukuConnection(ShizukuConnection.CONNECTING)
        BoardStateRepository.updateState(
            BridgeState.WaitingForGame(BridgeMode.SHIZUKU_ACCESSIBILITY, "Starting Shizuku + Accessibility mode...")
        )

        if (isAccessibilityEnabled()) {
            refreshConnectionStatus()
            BoardStateRepository.appendLog("AccessibilityService already enabled")
            onAccessibilityReady()
            return
        }

        if (!Shizuku.pingBinder()) {
            BoardStateRepository.setShizukuConnection(ShizukuConnection.DISCONNECTED)
            val hint = if (isShizukuInstalled()) {
                "Shizuku service is not running. Start Shizuku or enable Accessibility manually."
            } else {
                "Shizuku app not installed. Opening Accessibility Settings fallback."
            }
            BoardStateRepository.appendLog(hint)
            BoardStateRepository.updateState(
                BridgeState.WaitingForGame(BridgeMode.SHIZUKU_ACCESSIBILITY, hint)
            )
            onAccessibilityReady()
            onNeedAccessibilityFallback()
            return
        }

        try {
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                bindAndEnableAccessibility()
            } else if (Shizuku.shouldShowRequestPermissionRationale()) {
                BoardStateRepository.appendLog("Shizuku permission needed; falling back to Accessibility Settings")
                ensureAccessibilityOrFallback()
            } else {
                pendingStart = true
                Shizuku.requestPermission(REQ_CODE_SHIZUKU)
            }
        } catch (se: SecurityException) {
            BoardStateRepository.appendLog("Shizuku SecurityException: ${se.message}")
            ensureAccessibilityOrFallback()
        } catch (t: Throwable) {
            BoardStateRepository.appendLog("Shizuku check failed: ${t.message}")
            ensureAccessibilityOrFallback()
        }
    }

    private fun bindAndEnableAccessibility() {
        if (isAccessibilityEnabled()) {
            refreshConnectionStatus()
            onAccessibilityReady()
            return
        }
        try {
            if (bound && shellService != null) {
                enableAccessibilityViaShizukuOrFallback()
            } else {
                Shizuku.bindUserService(userServiceArgs, serviceConnection)
            }
        } catch (se: SecurityException) {
            BoardStateRepository.appendLog("Shizuku bind SecurityException (Android 12+ restricted): ${se.message}")
            ensureAccessibilityOrFallback()
        } catch (t: Throwable) {
            BoardStateRepository.appendLog("Shizuku bind failed: ${t.message}")
            ensureAccessibilityOrFallback()
        }
    }

    private fun enableAccessibilityViaShizukuOrFallback() {
        val service = shellService
        if (service == null) {
            ensureAccessibilityOrFallback()
            return
        }
        try {
            val component = ComponentName(appContext, ChessAccessibilityService::class.java).flattenToString()
            val currentOut = service.exec("settings get secure enabled_accessibility_services")
            if (currentOut.contains("SecurityException", ignoreCase = true) ||
                currentOut.startsWith("ERR:")
            ) {
                throw SecurityException(currentOut)
            }
            val current = currentOut.lineSequence()
                .drop(1)
                .joinToString("")
                .trim()
                .takeIf { it.isNotEmpty() && it != "null" }
            val services = current?.split(':')?.filter { it.isNotBlank() }?.toMutableSet()
                ?: mutableSetOf()
            services.add(component)
            val joined = services.joinToString(":")
            val setRes = service.exec(
                "settings put secure enabled_accessibility_services '$joined' && settings put secure accessibility_enabled 1"
            )
            if (setRes.contains("SecurityException", ignoreCase = true) || !setRes.startsWith("EXIT:0")) {
                throw SecurityException(setRes)
            }
            BoardStateRepository.appendLog("AccessibilityService enabled via Shizuku")
            onAccessibilityReady()
        } catch (se: SecurityException) {
            BoardStateRepository.appendLog("Programmatic Accessibility enable blocked (${se.message}); opening Accessibility Settings")
            ensureAccessibilityOrFallback()
        } catch (t: Throwable) {
            BoardStateRepository.appendLog("Shizuku accessibility enable failed: ${t.message}")
            ensureAccessibilityOrFallback()
        }
    }

    private fun ensureAccessibilityOrFallback() {
        refreshConnectionStatus()
        onAccessibilityReady()
        if (!isAccessibilityEnabled()) {
            onNeedAccessibilityFallback()
        }
    }

    private fun refreshConnectionStatus() {
        val binderAlive = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        BoardStateRepository.setShizukuConnection(
            if (binderAlive) ShizukuConnection.CONNECTED else ShizukuConnection.DISCONNECTED
        )
    }

    fun openAccessibilitySettingsIntent(): Intent {
        return Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun stop() {
        pendingStart = false
        unbindUserService()
    }

    private fun unbindUserService() {
        if (bound) {
            try {
                Shizuku.unbindUserService(userServiceArgs, serviceConnection, true)
            } catch (_: Throwable) {
            }
            bound = false
            shellService = null
        }
    }
}
