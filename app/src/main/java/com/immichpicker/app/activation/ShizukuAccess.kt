package com.immichpicker.app.activation

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.net.Uri
import android.os.IBinder
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.immichpicker.app.BuildConfig
import com.immichpicker.app.diag.SearchDiag
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku

/**
 * One-tap replacement for the README's ADB commands: Shizuku runs [DeviceConfigUserService] as the
 * shell user, which writes and reads back Android's cloud provider allowlist for this app.
 * Shizuku only has to be running while the button is pressed.
 * Lives as long as the settings card: call [start] when it appears and [stop] when it goes away.
 */
class ShizukuAccess(private val context: Context, private val scope: CoroutineScope) {
    var running by mutableStateOf(false)
        private set
    var available by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)
        private set

    private var connected = false
    private var attempt = 0

    private val serviceArgs = Shizuku.UserServiceArgs(
        ComponentName(BuildConfig.APPLICATION_ID, DeviceConfigUserService::class.java.name),
    )
        .daemon(false)
        .tag("immich-picker-activation")
        .processNameSuffix("activation")
        .debuggable(BuildConfig.DEBUG)
        .version(BuildConfig.VERSION_CODE)

    private val binderReceived = Shizuku.OnBinderReceivedListener { available = isReady() }
    private val binderDead = Shizuku.OnBinderDeadListener {
        available = false
        if (running) finish(Result.failure(IllegalStateException("Shizuku stopped")))
    }
    private val permissionResult = Shizuku.OnRequestPermissionResultListener { requestCode, result ->
        if (requestCode == PERMISSION_REQUEST) {
            if (result == PackageManager.PERMISSION_GRANTED) activate() else message = DENIED
        }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            if (!running || connected) return
            connected = true
            scope.launch {
                finish(
                    runCatching {
                        withContext(Dispatchers.IO) { IActivationService.Stub.asInterface(service).activate() }
                    },
                )
            }
        }

        override fun onServiceDisconnected(name: ComponentName) {
            if (running) finish(Result.failure(IllegalStateException("Shizuku disconnected")))
        }
    }

    fun start() {
        Shizuku.addBinderReceivedListenerSticky(binderReceived)
        Shizuku.addBinderDeadListener(binderDead)
        Shizuku.addRequestPermissionResultListener(permissionResult)
        available = isReady()
    }

    fun stop() {
        Shizuku.removeBinderReceivedListener(binderReceived)
        Shizuku.removeBinderDeadListener(binderDead)
        Shizuku.removeRequestPermissionResultListener(permissionResult)
        if (running) {
            running = false
            unbind()
        }
    }

    fun onClick() {
        if (running) return
        available = isReady()
        if (!available) {
            openShizuku()
            return
        }
        runCatching {
            when {
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED -> activate()
                Shizuku.shouldShowRequestPermissionRationale() -> {
                    message = DENIED
                    openShizuku()
                }
                else -> Shizuku.requestPermission(PERMISSION_REQUEST)
            }
        }.onFailure { message = "Shizuku failed: ${it.message ?: it.javaClass.simpleName}" }
    }

    private fun activate() {
        if (running) return
        running = true
        connected = false
        message = null
        val current = ++attempt
        runCatching { Shizuku.bindUserService(serviceArgs, connection) }.onFailure {
            finish(Result.failure(it))
            return
        }
        scope.launch {
            delay(BIND_TIMEOUT_MS)
            if (running && !connected && attempt == current) {
                finish(Result.failure(IllegalStateException("Shizuku did not answer in time")))
            }
        }
    }

    private fun finish(result: Result<String>) {
        if (!running) return
        running = false
        unbind()
        message = result.fold(
            onSuccess = { SAVED },
            onFailure = { "Could not allow access: ${it.message?.lineSequence()?.firstOrNull()?.take(240) ?: it.javaClass.simpleName}" },
        )
        SearchDiag.report(
            context,
            "access " + result.fold({ "saved=$it" }, { "failed=${it.message?.take(200)}" }),
        )
    }

    private fun unbind() {
        runCatching { Shizuku.unbindUserService(serviceArgs, connection, true) }
    }

    private fun isReady() =
        runCatching { Shizuku.pingBinder() && !Shizuku.isPreV11() }.getOrDefault(false)

    private fun openShizuku() {
        val intent = context.packageManager.getLaunchIntentForPackage(SHIZUKU_PACKAGE)
            ?: Intent(Intent.ACTION_VIEW, Uri.parse("https://shizuku.rikka.app/download/"))
        runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { message = "Could not open Shizuku." }
    }

    private companion object {
        const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
        const val PERMISSION_REQUEST = 41
        const val BIND_TIMEOUT_MS = 15_000L
        const val DENIED = "Shizuku access was denied. Allow Immich Picker inside Shizuku, then try again."
        const val SAVED = "Access saved. Restart your phone once, then tap Cloud Settings and choose Immich Picker."
    }
}
