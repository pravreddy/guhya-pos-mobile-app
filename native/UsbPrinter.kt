package `in`.fastpos.app

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbManager
import android.os.Build
import android.util.Log

/**
 * Printing to a thermal printer plugged into the tablet's USB port (via OTG).
 *
 * WHY THIS IS NEEDED AT ALL
 * The LAN path in PrintAgentService covers proper network printers. But the
 * cheap 58mm printers most small cafes actually own have NO ethernet and, in
 * practice, no usable Bluetooth serial profile either -- they are USB devices.
 * Plugged into a tablet through an OTG cable they are reachable, but only with
 * UsbManager: Android has no "print raw bytes to USB" API.
 *
 * WHAT A USB PRINTER LOOKS LIKE
 * It declares interface class 7 (printer). We find that interface, take its
 * BULK OUT endpoint, and write the same ESC/POS bytes the server would have
 * sent over a socket. The server does not know or care which transport we used.
 *
 * PERMISSION
 * Android requires the USER to approve access to a USB device, once per device
 * per app install. That is a dialog, so it must be requested from the UI (the
 * plugin does it) rather than from the polling service -- a ticket arriving is
 * not the moment to ask.
 */
object UsbPrinter {

    private const val ACTION_PERMISSION = "in.fastpos.app.USB_PERMISSION"
    const val TAG = "FastPosUsb"

    private fun manager(ctx: Context) =
        ctx.getSystemService(Context.USB_SERVICE) as UsbManager

    /** Every attached device that says it is a printer. */
    fun printers(ctx: Context): List<UsbDevice> =
        manager(ctx).deviceList.values.filter { dev ->
            (0 until dev.interfaceCount).any {
                dev.getInterface(it).interfaceClass == UsbConstants.USB_CLASS_PRINTER
            }
        }

    fun first(ctx: Context): UsbDevice? = printers(ctx).firstOrNull()

    fun find(ctx: Context, vendorId: Int?, productId: Int?): UsbDevice? {
        if (vendorId == null || productId == null) return first(ctx)
        return printers(ctx).firstOrNull {
            it.vendorId == vendorId && it.productId == productId
        } ?: first(ctx)
    }

    fun hasPermission(ctx: Context, dev: UsbDevice): Boolean =
        manager(ctx).hasPermission(dev)

    /**
     * Ask the user to allow this app to use the printer. The result arrives as a
     * broadcast; [onResult] is called with true/false. Safe to call again.
     */
    fun requestPermission(ctx: Context, dev: UsbDevice, onResult: (Boolean) -> Unit) {
        if (hasPermission(ctx, dev)) { onResult(true); return }
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
            PendingIntent.FLAG_MUTABLE else 0
        val pi = PendingIntent.getBroadcast(
            ctx, 0, Intent(ACTION_PERMISSION).setPackage(ctx.packageName), flags
        )
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                if (intent.action != ACTION_PERMISSION) return
                try { c.unregisterReceiver(this) } catch (_: Exception) {}
                onResult(intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false))
            }
        }
        val filter = IntentFilter(ACTION_PERMISSION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ctx.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            ctx.registerReceiver(receiver, filter)
        }
        manager(ctx).requestPermission(dev, pi)
    }

    fun describe(dev: UsbDevice): String {
        val name = listOfNotNull(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) dev.manufacturerName else null,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) dev.productName else null
        ).filter { it.isNotBlank() }.joinToString(" ")
        return if (name.isNotBlank()) name else "USB printer"
    }

    fun address(dev: UsbDevice): String =
        String.format("0x%04x:0x%04x", dev.vendorId, dev.productId)

    /**
     * Write raw ESC/POS to the printer.
     *
     * Chunked with a small pause: cheap printers have tiny buffers and silently
     * drop the tail when flooded, which looks like "half the receipt printed".
     * Throws with a readable message -- it ends up in the owner's Settings page.
     */
    fun write(ctx: Context, dev: UsbDevice, bytes: ByteArray,
              chunk: Int = 1024, pauseMs: Long = 20) {
        val usb = manager(ctx)
        if (!usb.hasPermission(dev)) {
            throw IllegalStateException(
                "This tablet has not been allowed to use the printer. " +
                "Open Settings in FastPOS and tap the printer to allow it."
            )
        }
        var iface = -1
        var out: UsbEndpoint? = null
        for (i in 0 until dev.interfaceCount) {
            val itf = dev.getInterface(i)
            if (itf.interfaceClass != UsbConstants.USB_CLASS_PRINTER) continue
            for (e in 0 until itf.endpointCount) {
                val ep = itf.getEndpoint(e)
                if (ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK &&
                    ep.direction == UsbConstants.USB_DIR_OUT) {
                    iface = i; out = ep; break
                }
            }
            if (out != null) break
        }
        if (out == null) throw IllegalStateException("That USB device has no printer output.")

        val conn = usb.openDevice(dev)
            ?: throw IllegalStateException("Could not open the USB printer.")
        try {
            val itf = dev.getInterface(iface)
            if (!conn.claimInterface(itf, true)) {
                throw IllegalStateException(
                    "The printer is in use by another app. Close it and try again."
                )
            }
            try {
                var sent = 0
                while (sent < bytes.size) {
                    val n = minOf(chunk, bytes.size - sent)
                    val wrote = conn.bulkTransfer(out, bytes, sent, n, 8000)
                    if (wrote < 0) throw IllegalStateException(
                        "The printer stopped accepting data after $sent bytes."
                    )
                    sent += if (wrote > 0) wrote else n
                    if (pauseMs > 0) try { Thread.sleep(pauseMs) } catch (_: InterruptedException) {}
                }
                Log.i(TAG, "wrote ${bytes.size} bytes to ${address(dev)}")
            } finally {
                conn.releaseInterface(itf)
            }
        } finally {
            conn.close()
        }
    }
}
