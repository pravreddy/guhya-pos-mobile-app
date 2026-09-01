package `in`.fastpos.app

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import java.util.UUID

/**
 * Printing to a Bluetooth thermal printer.
 *
 * WHY THIS IS THE FIDDLIEST OF THE THREE
 * A BT printer speaks the Serial Port Profile (SPP) -- a plain byte stream over
 * RFCOMM. Three things bite, and all three are handled here:
 *
 *  1. SPP DROPS BYTES WHEN FLOODED. The radio link and the printer's small
 *     buffer cannot take a receipt at full speed; write it all at once and the
 *     bottom half of the ticket goes missing. So we write small chunks with a
 *     pause -- slower, but a whole receipt.
 *  2. SOME PRINTERS ADVERTISE NO SPP RECORD. The standard connect call does an
 *     SDP lookup and fails on those. Nearly all of them still listen on RFCOMM
 *     channel 1, so we fall back to that (this is exactly why our test printer
 *     looked dead over Bluetooth on a Mac -- macOS has no such fallback).
 *  3. DISCOVERY MUST BE OFF WHILE CONNECTING. Android's scan starves the radio
 *     and connects then time out for no visible reason.
 *
 * We only ever use printers the owner has ALREADY PAIRED in Android settings.
 * Pairing needs a PIN and is a one-off; doing it inside the POS would be a
 * worse experience than the screen Android already provides.
 */
object BtPrinter {

    const val TAG = "FastPosBt"
    private val SPP: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

    private fun adapter(ctx: Context): BluetoothAdapter? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR2)
            (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        else @Suppress("DEPRECATION") BluetoothAdapter.getDefaultAdapter()

    /** Android 12+ needs BLUETOOTH_CONNECT at runtime; older versions do not. */
    fun hasPermission(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        return ContextCompat.checkSelfPermission(ctx, Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED
    }

    fun isOn(ctx: Context): Boolean = adapter(ctx)?.isEnabled == true

    /**
     * Paired devices that look like printers, most-likely first.
     *
     * The device class is a hint, not a promise: plenty of cheap printers report
     * themselves as "uncategorised". So we rank rather than filter -- showing the
     * owner an empty list because a printer lied about its class would be worse
     * than showing them one extra headset.
     */
    fun paired(ctx: Context): List<BluetoothDevice> {
        if (!hasPermission(ctx)) return emptyList()
        val a = adapter(ctx) ?: return emptyList()
        return try {
            a.bondedDevices.orEmpty().sortedByDescending { looksLikePrinter(it) }
        } catch (e: SecurityException) {
            emptyList()
        }
    }

    fun looksLikePrinter(d: BluetoothDevice): Boolean = try {
        val c = d.bluetoothClass
        c != null && (c.deviceClass == 0x0680 ||          // imaging: printer
                      c.majorDeviceClass == 0x0600 ||     // imaging
                      c.majorDeviceClass == 0x1F00)       // uncategorised (very common)
    } catch (e: SecurityException) { false }

    fun name(ctx: Context, d: BluetoothDevice): String = try {
        if (!hasPermission(ctx)) d.address else (d.name ?: d.address)
    } catch (e: SecurityException) { d.address }

    fun find(ctx: Context, address: String?): BluetoothDevice? {
        val list = paired(ctx)
        if (address.isNullOrBlank()) return list.firstOrNull()
        return list.firstOrNull { it.address.equals(address, true) } ?: list.firstOrNull()
    }

    /**
     * Connect, write, disconnect.
     *
     * chunk/pause default deliberately low. 256 bytes every 30ms is ~8KB/s --
     * far more than a receipt needs, and slow enough that no printer we have
     * tested drops anything.
     */
    fun write(ctx: Context, dev: BluetoothDevice, bytes: ByteArray,
              chunk: Int = 256, pauseMs: Long = 30) {
        if (!hasPermission(ctx))
            throw IllegalStateException(
                "FastPOS has not been allowed to use Bluetooth. Allow it in " +
                "Android settings, then try again."
            )
        if (!isOn(ctx))
            throw IllegalStateException("Bluetooth is switched off on this device.")

        // A running scan starves the radio and makes connects time out.
        try { adapter(ctx)?.cancelDiscovery() } catch (_: SecurityException) {}

        var socket: BluetoothSocket? = null
        try {
            socket = openSocket(dev)
            val out = socket.outputStream
            var sent = 0
            while (sent < bytes.size) {
                val n = minOf(chunk, bytes.size - sent)
                out.write(bytes, sent, n)
                out.flush()
                sent += n
                if (pauseMs > 0) try { Thread.sleep(pauseMs) } catch (_: InterruptedException) {}
            }
            // Let the printer drain before the link drops, or the tail is lost.
            try { Thread.sleep(400) } catch (_: InterruptedException) {}
            Log.i(TAG, "wrote ${bytes.size} bytes to ${dev.address}")
        } catch (e: SecurityException) {
            throw IllegalStateException("Bluetooth permission was refused.")
        } finally {
            try { socket?.close() } catch (_: Exception) {}
        }
    }

    /** Standard SPP first; RFCOMM channel 1 for printers with no SDP record. */
    private fun openSocket(dev: BluetoothDevice): BluetoothSocket {
        try {
            val s = dev.createRfcommSocketToServiceRecord(SPP)
            s.connect()
            return s
        } catch (first: Exception) {
            Log.w(TAG, "SPP connect failed (${first.message}); trying channel 1")
        }
        try {
            val s = dev.createInsecureRfcommSocketToServiceRecord(SPP)
            s.connect()
            return s
        } catch (second: Exception) {
            Log.w(TAG, "insecure SPP failed (${second.message}); trying reflection")
        }
        try {
            val m = dev.javaClass.getMethod("createRfcommSocket", Int::class.javaPrimitiveType)
            val s = m.invoke(dev, 1) as BluetoothSocket
            s.connect()
            return s
        } catch (third: Exception) {
            throw IllegalStateException(
                "Could not connect to the printer. Check it is switched on, in " +
                "range, and paired in Android's Bluetooth settings."
            )
        }
    }
}
