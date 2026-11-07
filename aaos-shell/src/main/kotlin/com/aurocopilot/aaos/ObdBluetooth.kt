package com.aurocopilot.aaos

import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import androidx.core.content.edit
import com.aurocopilot.domain.analytics.ObdTransport
import com.aurocopilot.domain.analytics.PairedAdapter
import com.aurocopilot.ui.analytics.ObdAdapterState
import java.io.IOException
import java.util.UUID

/**
 * ACR-O1 (ADR-091): the shell's Bluetooth half of the OBD-II seam — an RFCOMM (Serial Port Profile)
 * socket to an ELM327-class adapter the driver PAIRED in the car's own settings. No scanning (so no
 * BLUETOOTH_SCAN), no network; every command is checked against `ObdCommandPolicy` (read-only modes
 * 01–03 and AT setup only) here AND by `PolicedObdTransport` in the source.
 */
internal class BluetoothObdTransport private constructor(private val socket: BluetoothSocket) : ObdTransport {

    private val input = socket.inputStream
    private val output = socket.outputStream

    /** Writes the command and reads until the adapter's `>` prompt, or fails after [REPLY_TIMEOUT_MS]. */
    override fun send(command: String): String {
        // Defence in depth (guardian, ADR-091): the raw transport refuses anything outside the
        // read-only policy too, so no caller can reach the adapter with mode 04+.
        com.aurocopilot.domain.analytics.ObdCommandPolicy.requireAllowed(command)
        output.write((command + "\r").toByteArray(Charsets.US_ASCII))
        output.flush()
        val reply = StringBuilder()
        val deadline = System.nanoTime() + REPLY_TIMEOUT_MS * 1_000_000
        while (true) {
            if (input.available() > 0) {
                val byte = input.read()
                if (byte < 0) throw IOException("the adapter closed the connection")
                if (byte == '>'.code) return reply.toString()
                reply.append(byte.toChar())
            } else {
                if (System.nanoTime() > deadline) throw IOException("the adapter did not answer in time")
                Thread.sleep(POLL_MS)
            }
        }
    }

    override fun close() {
        runCatching { socket.close() }
    }

    companion object {
        /** The Serial Port Profile service class every ELM327 Bluetooth adapter answers on. */
        private val SPP: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

        /** A protocol search on first contact can take several seconds; no reply after this is a failure. */
        private const val REPLY_TIMEOUT_MS = 10_000L
        private const val POLL_MS = 20L

        /** Connects to the paired adapter at [address] (blocking). Throws SecurityException without BLUETOOTH_CONNECT. */
        fun open(context: Context, address: String): BluetoothObdTransport {
            val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
                ?: throw IOException("this head unit offers no Bluetooth adapter")
            // Checked explicitly so a revoked permission is the stated OBD_PERMISSION_NEEDED reason
            // (the source maps SecurityException to it), never an opaque platform failure.
            if (!hasBluetoothConnect(context)) {
                throw SecurityException("${bluetoothPermissionFor(android.os.Build.VERSION.SDK_INT)} is not granted")
            }
            val socket = adapter.getRemoteDevice(address).createRfcommSocketToServiceRecord(SPP)
            try {
                socket.connect()
            } catch (e: IOException) {
                runCatching { socket.close() }
                throw e
            }
            return BluetoothObdTransport(socket)
        }
    }
}

/** ACR-O1: the adapter the driver chose — an address and the name they saw — in the shell's own preferences. */
internal class ObdAdapterPrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("obd_adapter", Context.MODE_PRIVATE)

    fun read(): PairedAdapter? {
        val address = prefs.getString(KEY_ADDRESS, null) ?: return null
        return PairedAdapter(address, prefs.getString(KEY_NAME, null) ?: address)
    }

    fun write(adapter: PairedAdapter) {
        prefs.edit {
            putString(KEY_ADDRESS, adapter.address)
            putString(KEY_NAME, adapter.name)
        }
    }

    fun clear() {
        prefs.edit { clear() }
    }

    private companion object {
        const val KEY_ADDRESS = "address"
        const val KEY_NAME = "name"
    }
}

/**
 * The devices already paired with the head unit, sorted by name; null when there is no Bluetooth.
 *
 * BLUETOOTH_CONNECT is checked HERE, at the call that needs it, rather than trusted to the caller:
 * the driver can revoke it from system settings at any moment. Without it this throws
 * `SecurityException` — exactly what the platform throws if the permission is revoked between the
 * check and the call — so both cases reach the caller the same way ([computeObdState] maps it to
 * "permission needed"), never as an empty list that would read as "nothing paired".
 */
internal fun pairedAdapters(context: Context): List<PairedAdapter>? {
    val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: return null
    // A direct checkSelfPermission (not the hasBluetoothConnect wrapper): lint's MissingPermission
    // check only recognises the platform call itself in the same function.
    if (context.checkSelfPermission(bluetoothPermissionFor(android.os.Build.VERSION.SDK_INT)) !=
        android.content.pm.PackageManager.PERMISSION_GRANTED
    ) {
        throw SecurityException("${bluetoothPermissionFor(android.os.Build.VERSION.SDK_INT)} is not granted")
    }
    return adapter.bondedDevices.orEmpty()
        .map { PairedAdapter(it.address, it.name ?: it.address) }
        .sortedBy { it.name.lowercase() }
}

/**
 * True while this app holds the permission that opens a paired adapter: BLUETOOTH_CONNECT on Android 12 and later (runtime,
 * revocable at any time), the legacy BLUETOOTH below that (install-time, ACR-H5).
 */
internal fun hasBluetoothConnect(context: Context): Boolean =
    context.checkSelfPermission(bluetoothPermissionFor(android.os.Build.VERSION.SDK_INT)) ==
        android.content.pm.PackageManager.PERMISSION_GRANTED

/**
 * The card's state for this device right now — application context only (it is called from the
 * session scope). Null on a SIMULATED build, which has no adapter path. A SecurityException while
 * listing (the permission was revoked between checks) reads as "permission needed", never a crash.
 */
internal fun computeObdState(app: Context, reading: Boolean, platformBuild: Boolean, permissionBlocked: Boolean): ObdAdapterState? {
    if (!platformBuild) return null
    val bluetooth = app.getSystemService(BluetoothManager::class.java)?.adapter != null
    val granted = hasBluetoothConnect(app)
    val paired = if (bluetooth && granted) {
        try {
            pairedAdapters(app).orEmpty()
        } catch (e: SecurityException) {
            return ObdAdapterState.PermissionNeeded // revoked between the check and the listing
        }
    } else {
        emptyList()
    }
    return obdAdapterState(bluetooth, granted, ObdAdapterPrefs(app).read(), paired, reading, permissionBlocked)
}

/**
 * The card's state, decided purely so the JVM tests pin it: no Bluetooth beats everything; without
 * the permission nothing else can even be listed; a chosen adapter stays chosen; otherwise the driver
 * picks from what is paired (possibly nothing).
 */
internal fun obdAdapterState(
    bluetoothAvailable: Boolean,
    permissionGranted: Boolean,
    chosen: PairedAdapter?,
    paired: List<PairedAdapter>,
    reading: Boolean,
    permissionBlocked: Boolean = false,
): ObdAdapterState = when {
    !bluetoothAvailable -> ObdAdapterState.BluetoothUnavailable
    !permissionGranted && permissionBlocked -> ObdAdapterState.PermissionBlocked
    !permissionGranted -> ObdAdapterState.PermissionNeeded
    chosen != null -> ObdAdapterState.Chosen(chosen, reading)
    else -> ObdAdapterState.Choose(paired)
}

/** Android 12 (S): the first level with the runtime BLUETOOTH_CONNECT. */
internal const val ANDROID_12_API = 31

/**
 * ACR-H5 (ADR-137): the permission that opens a paired adapter on [sdkInt]. Android 12 and later use the runtime
 * BLUETOOTH_CONNECT; Android 10 and 11 use the legacy BLUETOOTH, granted at install (declared with maxSdkVersion 30, in
 * the OBD_ADAPTER build only). Never BLUETOOTH_ADMIN or a scan permission.
 */
internal fun bluetoothPermissionFor(sdkInt: Int): String =
    if (sdkInt >= ANDROID_12_API) android.Manifest.permission.BLUETOOTH_CONNECT else android.Manifest.permission.BLUETOOTH

/** ACR-H5: below Android 12 the permission is granted at install and cannot be denied, so there is nothing to ask for. */
internal fun bluetoothNeedsRuntimeRequest(sdkInt: Int): Boolean = sdkInt >= ANDROID_12_API

/**
 * ACR-H5 (ADR-137, guardian M1): the protection level of that permission, for the capabilities the adapter reports.
 * BLUETOOTH_CONNECT is DANGEROUS; the legacy BLUETOOTH below Android 12 is NORMAL, so a missing grant there reads as
 * "not declared", never "grant it in Settings", which no one could do for a normal permission.
 */
internal fun bluetoothProtectionFor(sdkInt: Int): com.aurocopilot.domain.ProtectionLevel =
    if (sdkInt >= ANDROID_12_API) com.aurocopilot.domain.ProtectionLevel.DANGEROUS else com.aurocopilot.domain.ProtectionLevel.NORMAL
