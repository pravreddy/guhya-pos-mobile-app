package `in`.fastpos.app

import android.content.Context
import com.getcapacitor.JSArray
import com.getcapacitor.JSObject
import com.getcapacitor.Plugin
import com.getcapacitor.PluginCall
import com.getcapacitor.PluginMethod
import com.getcapacitor.annotation.CapacitorPlugin
import java.net.InetSocketAddress
import java.net.Socket

/**
 * The bridge between the POS (running in the WebView) and the print agent.
 *
 * The whole point of this design: the OWNER never types an IP or a key into the
 * tablet. They log into FastPOS as normal, open Settings, and tap
 * "Print from this device". The web app fetches its own agent key from the
 * server and hands it to us. One tap, no configuration, nothing to mistype.
 *
 * If the POS is opened in a normal browser instead of the app, window.Capacitor
 * simply isn't there, the button never appears, and everything falls back to
 * browser printing. Same code, both worlds.
 */
@CapacitorPlugin(name = "FastPosPrint")
class FastPosPrintPlugin : Plugin() {

    /** Store the server + key and start the agent. Called once by the web app. */
    @PluginMethod
    fun enable(call: PluginCall) {
        val server = call.getString("server") ?: ""
        val key = call.getString("key") ?: ""
        if (server.isBlank() || key.isBlank()) {
            call.reject("Server and key are required.")
            return
        }
        context.getSharedPreferences(PrintAgentService.PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString("server", server.trimEnd('/'))
            .putString("key", key)
            .apply()
        PrintAgentService.start(context)
        call.resolve(JSObject().put("running", true))
    }

    @PluginMethod
    fun disable(call: PluginCall) {
        PrintAgentService.stop(context)
        call.resolve(JSObject().put("running", false))
    }

    /** So the POS can show the owner whether this tablet is actually printing. */
    @PluginMethod
    fun status(call: PluginCall) {
        call.resolve(
            JSObject()
                .put("running", PrintAgentService.running)
                .put("status", PrintAgentService.lastStatus)
                .put("printed", PrintAgentService.printedCount)
        )
    }

    // ------------------------------------------------------------- USB (OTG)
    //
    // The cheap 58mm printers most cafes own have no network port. Plugged into
    // the tablet with an OTG cable they work, but Android requires the USER to
    // approve each device once -- which is a dialog, so it has to happen here in
    // the UI, not in the background service while a ticket is waiting.

    /** What printers are plugged in, and have we been allowed to use them? */
    @PluginMethod
    fun usbPrinters(call: PluginCall) {
        val arr = JSArray()
        for (d in UsbPrinter.printers(context)) {
            arr.put(
                JSObject()
                    .put("name", UsbPrinter.describe(d))
                    .put("address", UsbPrinter.address(d))
                    .put("vendorId", d.vendorId)
                    .put("productId", d.productId)
                    .put("allowed", UsbPrinter.hasPermission(context, d))
            )
        }
        call.resolve(JSObject().put("printers", arr))
    }

    /**
     * Ask Android for permission to use a USB printer, remember it, and switch
     * this device to USB printing. One tap in Settings, then it just works.
     */
    @PluginMethod
    fun useUsbPrinter(call: PluginCall) {
        val vid = call.getInt("vendorId")
        val pid = call.getInt("productId")
        val dev = UsbPrinter.find(context, vid, pid)
        if (dev == null) {
            call.reject("No USB printer is plugged in. Check the OTG cable and that the printer is on.")
            return
        }
        UsbPrinter.requestPermission(context, dev) { granted ->
            if (!granted) {
                call.resolve(JSObject().put("allowed", false)
                    .put("error", "Permission was declined, so this tablet cannot print."))
                return@requestPermission
            }
            context.getSharedPreferences(PrintAgentService.PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString("transport", "auto")
                .putString("local", "usb")
                .putInt("usb_vid", dev.vendorId)
                .putInt("usb_pid", dev.productId)
                .apply()
            call.resolve(
                JSObject().put("allowed", true)
                    .put("name", UsbPrinter.describe(dev))
                    .put("address", UsbPrinter.address(dev))
            )
        }
    }

    /** Print a short test ticket straight from this device. */
    @PluginMethod
    fun usbTest(call: PluginCall) {
        Thread {
            try {
                val dev = UsbPrinter.first(context)
                    ?: throw IllegalStateException("No USB printer is plugged in.")
                UsbPrinter.write(context, dev, testTicket())
                call.resolve(JSObject().put("ok", true))
            } catch (e: Exception) {
                call.resolve(JSObject().put("ok", false)
                    .put("error", e.message ?: "Printing failed."))
            }
        }.start()
    }

    // -------------------------------------------------------- Bluetooth (SPP)
    //
    // Only printers the owner has already PAIRED in Android settings. Pairing
    // needs a PIN and is a one-off; reproducing that flow inside the POS would
    // be worse than the screen Android already gives them.

    /** Paired devices, printer-ish ones first. */
    @PluginMethod
    fun btPrinters(call: PluginCall) {
        if (!BtPrinter.hasPermission(context)) {
            call.resolve(JSObject().put("needsPermission", true).put("printers", JSArray()))
            return
        }
        if (!BtPrinter.isOn(context)) {
            call.resolve(JSObject().put("bluetoothOff", true).put("printers", JSArray()))
            return
        }
        val arr = JSArray()
        for (d in BtPrinter.paired(context)) {
            arr.put(
                JSObject()
                    .put("name", BtPrinter.name(context, d))
                    .put("address", d.address)
                    .put("likely", BtPrinter.looksLikePrinter(d))
            )
        }
        call.resolve(JSObject().put("printers", arr))
    }

    /** Remember one and switch this device to Bluetooth printing. */
    @PluginMethod
    fun useBtPrinter(call: PluginCall) {
        val address = call.getString("address")
        val dev = BtPrinter.find(context, address)
        if (dev == null) {
            call.reject("No paired Bluetooth printer. Pair it in Android's Bluetooth settings first.")
            return
        }
        context.getSharedPreferences(PrintAgentService.PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString("transport", "auto")
            .putString("local", "bt")
            .putString("bt_mac", dev.address)
            .apply()
        call.resolve(
            JSObject().put("ok", true)
                .put("name", BtPrinter.name(context, dev))
                .put("address", dev.address)
        )
    }

    /** Test slip over Bluetooth. Off the UI thread: connecting blocks. */
    @PluginMethod
    fun btTest(call: PluginCall) {
        val address = call.getString("address")
        Thread {
            try {
                val dev = BtPrinter.find(context, address)
                    ?: throw IllegalStateException("No paired Bluetooth printer.")
                BtPrinter.write(context, dev, testTicket())
                call.resolve(JSObject().put("ok", true))
            } catch (e: Exception) {
                call.resolve(JSObject().put("ok", false)
                    .put("error", e.message ?: "Printing failed."))
            }
        }.start()
    }

    /**
     * If the ticket comes out with the bottom missing, the Bluetooth link is
     * being flooded. Smaller chunks and a longer pause fix it, per printer.
     */
    @PluginMethod
    fun setBtSpeed(call: PluginCall) {
        val chunk = call.getInt("chunk") ?: 256
        val pause = call.getInt("pauseMs") ?: 30
        context.getSharedPreferences(PrintAgentService.PREFS, Context.MODE_PRIVATE)
            .edit()
            .putInt("bt_chunk", chunk.coerceIn(32, 4096))
            .putInt("bt_pause_ms", pause.coerceIn(0, 500))
            .apply()
        call.resolve(JSObject().put("chunk", chunk).put("pauseMs", pause))
    }

    /** Go back to printing over the network (a real LAN printer). */
    @PluginMethod
    fun useLanPrinter(call: PluginCall) {
        context.getSharedPreferences(PrintAgentService.PREFS, Context.MODE_PRIVATE)
            .edit().putString("transport", "lan").apply()
        call.resolve(JSObject().put("transport", "lan"))
    }

    /** A 58mm ESC/POS test slip. Same command set the server uses. */
    private fun testTicket(): ByteArray {
        val esc = 0x1b.toByte(); val gs = 0x1d.toByte()
        val out = java.io.ByteArrayOutputStream()
        out.write(byteArrayOf(esc, '@'.code.toByte()))              // init
        out.write(byteArrayOf(esc, 'a'.code.toByte(), 1))           // centre
        out.write(byteArrayOf(gs, '!'.code.toByte(), 0x30))         // double size
        out.write("FastPOS\n".toByteArray())
        out.write(byteArrayOf(gs, '!'.code.toByte(), 0))
        out.write("Tablet test print\n".toByteArray())
        out.write(byteArrayOf(esc, 'a'.code.toByte(), 0))           // left
        out.write(("-".repeat(32) + "\n").toByteArray())
        out.write("If you can read this, this\ntablet can print.\n".toByteArray())
        out.write(byteArrayOf(esc, 'd'.code.toByte(), 3))           // feed 3
        out.write(byteArrayOf(gs, 'V'.code.toByte(), 'B'.code.toByte(), 0))  // cut
        return out.toByteArray()
    }

    /**
     * Prove a printer is reachable from THIS device, before the owner rings up a
     * real order and finds out the hard way. Runs off the UI thread -- a blocking
     * socket connect on the main thread would freeze the POS.
     */
    @PluginMethod
    fun probe(call: PluginCall) {
        val ip = call.getString("ip") ?: ""
        val port = call.getInt("port") ?: 9100
        if (ip.isBlank()) { call.reject("No IP."); return }
        Thread {
            try {
                Socket().use { s ->
                    s.connect(InetSocketAddress(ip, port), 4000)
                }
                call.resolve(JSObject().put("reachable", true))
            } catch (e: Exception) {
                call.resolve(
                    JSObject()
                        .put("reachable", false)
                        .put("error", e.message ?: "unreachable")
                )
            }
        }.start()
    }
}
