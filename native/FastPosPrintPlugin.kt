package `in`.fastpos.app

import android.content.Context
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
