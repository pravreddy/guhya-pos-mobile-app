package `in`.fastpos.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Base64
import android.util.Log
import androidx.core.app.ServiceCompat
import org.json.JSONObject
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL

/**
 * The print agent.
 *
 * WHY THIS EXISTS
 * A browser cannot open a TCP socket, so it can never talk to a thermal printer
 * on the restaurant's LAN. This service can. It is the ONLY reason the native
 * app exists at all -- everything else the POS does stays in the WebView.
 *
 * HOW IT WORKS
 * It PULLS. Every couple of seconds it asks FastPOS "any jobs for me?", and if
 * there are, it opens a socket to the printer's IP and writes raw ESC/POS bytes.
 * Because it pulls, the restaurant needs NO port forwarding, NO firewall change,
 * NO static IP and NO VPN. Our server never has to reach into their network.
 *
 * It holds almost no config: a server URL and an agent key. Every job it collects
 * already carries its own target ip:port -- so when the owner changes a printer's
 * address in Settings, this device needs no attention at all.
 *
 * It runs as a FOREGROUND service. Android will kill a background thread the
 * moment the screen sleeps, and a kitchen ticket that arrives 40 minutes late
 * because the tablet dozed off is worse than no ticket. The persistent
 * notification is the price of staying alive, and it doubles as a status light.
 *
 * Its TYPE is connectedDevice: what it keeps alive is the link to the printers.
 * (Not dataSync -- from Android 15 a dataSync service is stopped after six
 * hours a day, and a restaurant is open longer than that.)
 */
class PrintAgentService : Service() {

    companion object {
        const val TAG = "FastPosAgent"
        const val CHANNEL = "fastpos_print"
        const val NOTIF_ID = 1001
        const val PREFS = "fastpos_agent"

        @Volatile var running = false
        @Volatile var lastStatus = "Not started"
        @Volatile var printedCount = 0

        fun start(ctx: Context) {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean("enabled", true).apply()
            val i = Intent(ctx, PrintAgentService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(i)
            else ctx.startService(i)
        }

        fun stop(ctx: Context) {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean("enabled", false).apply()
            ctx.stopService(Intent(ctx, PrintAgentService::class.java))
        }

        /**
         * Called when the app opens. If the owner switched "Print from this
         * device" on, printing comes back by itself after a restart, an update
         * or Android closing the app -- nobody has to find the button again.
         */
        fun resumeIfEnabled(ctx: Context) {
            val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (running || !prefs.getBoolean("enabled", false)) return
            if ((prefs.getString("key", "") ?: "").isBlank()) return
            try { start(ctx) } catch (e: Exception) { Log.w(TAG, "resume failed: ${e.message}") }
        }
    }

    private var worker: Thread? = null
    @Volatile private var alive = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (alive) return START_STICKY
        try {
            ServiceCompat.startForeground(
                this, NOTIF_ID, notification("Waiting for tickets"),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0
            )
        } catch (e: Exception) {
            // Android refuses a foreground start from the background (say, a
            // sticky restart while the app is closed). Stop cleanly instead of
            // crashing; the app starts us again the moment it is opened.
            Log.w(TAG, "could not start in the foreground: ${e.message}")
            stopSelf()
            return START_NOT_STICKY
        }
        alive = true
        running = true
        worker = Thread { loop() }.also { it.isDaemon = true; it.start() }
        // START_STICKY: if Android kills us under memory pressure, come back.
        return START_STICKY
    }

    override fun onDestroy() {
        alive = false
        running = false
        lastStatus = "Stopped"
        worker?.interrupt()
        super.onDestroy()
    }

    // ---------------------------------------------------------------- the loop

    private fun loop() {
        val prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        while (alive) {
            val server = prefs.getString("server", "") ?: ""
            val key = prefs.getString("key", "") ?: ""
            if (server.isBlank() || key.isBlank()) {
                setStatus("Not set up yet")
                sleep(5000); continue
            }
            try {
                val jobs = fetchJobs(server, key)
                if (jobs.isEmpty()) {
                    setStatus("Connected - waiting for tickets")
                } else {
                    for (job in jobs) handle(server, key, job)
                }
                sleep(if (jobs.isEmpty()) 2000 else 300)
            } catch (e: Exception) {
                // Offline, server restarting, wifi dropped... back off, don't spin.
                setStatus("Can't reach FastPOS - retrying")
                Log.w(TAG, "poll failed: ${e.message}")
                sleep(5000)
            }
        }
    }

    private fun fetchJobs(server: String, key: String): List<JSONObject> {
        val url = URL("${server.trimEnd('/')}/api/agent/jobs/")
        val c = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            setRequestProperty("X-Agent-Key", key)
            connectTimeout = 8000
            readTimeout = 12000
        }
        try {
            if (c.responseCode == 401) {
                setStatus("Agent key rejected - re-enable in Settings")
                sleep(10000)
                return emptyList()
            }
            if (c.responseCode !in 200..299) return emptyList()
            val body = c.inputStream.bufferedReader().use { it.readText() }
            val arr = JSONObject(body).optJSONArray("jobs") ?: return emptyList()
            return (0 until arr.length()).map { arr.getJSONObject(it) }
        } finally {
            c.disconnect()
        }
    }

    /**
     * Send one ticket, by whichever transport this device is set up for, and
     * tell the server what happened.
     *
     * TWO WORLDS, ONE PAYLOAD. A proper network printer is a socket on the LAN.
     * The cheap 58mm printers most cafes own have no network at all and hang off
     * the tablet's USB port through an OTG cable. The bytes are identical -- the
     * server builds them and neither knows nor cares how they got to paper.
     */
    private fun handle(server: String, key: String, job: JSONObject) {
        val id = job.optInt("id")
        val ip = job.optString("ip")
        val port = job.optInt("port", 9100)
        val prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        // THREE TRANSPORTS, ONE PAYLOAD. The server builds identical ESC/POS
        // bytes either way; only the last hop differs. "auto" follows the
        // ticket -- a job with an IP is a network printer -- and falls back to
        // whatever local printer this device is set up with when it has none.
        val transport = prefs.getString("transport", "auto") ?: "auto"
        val local = if (transport == "auto") prefs.getString("local", "usb") ?: "usb"
                    else transport
        val useLan = transport == "lan" || (transport == "auto" && ip.isNotBlank())
        val name = when {
            useLan -> job.optString("printer", ip)
            local == "bt" -> "the Bluetooth printer"
            else -> "the USB printer"
        }
        var ok = false
        var err = ""
        try {
            setStatus("Printing to $name...")
            val bytes = Base64.decode(job.optString("payload"), Base64.DEFAULT)
            if (!useLan && local == "bt") {
                val dev = BtPrinter.find(this, prefs.getString("bt_mac", null))
                    ?: throw IllegalStateException(
                        "No paired Bluetooth printer. Pair it in Android's " +
                        "Bluetooth settings first."
                    )
                BtPrinter.write(
                    this, dev, bytes,
                    prefs.getInt("bt_chunk", 256),
                    prefs.getInt("bt_pause_ms", 30).toLong()
                )
            } else if (!useLan) {
                val dev = UsbPrinter.find(
                    this,
                    prefs.getInt("usb_vid", 0).takeIf { it != 0 },
                    prefs.getInt("usb_pid", 0).takeIf { it != 0 }
                ) ?: throw IllegalStateException(
                    "No USB printer found. Check the OTG cable and that the " +
                    "printer is switched on."
                )
                UsbPrinter.write(this, dev, bytes)
            } else {
                Socket().use { s ->
                    s.connect(InetSocketAddress(ip, port), 6000)
                    s.soTimeout = 6000
                    val out: OutputStream = s.getOutputStream()
                    out.write(bytes)
                    out.flush()
                    // Give the printer a moment to consume the buffer before we
                    // hang up; some cheap thermal printers drop the tail if you
                    // close on top of the last byte.
                    Thread.sleep(250)
                }
            }
            ok = true
            printedCount++
            setStatus("Printed to $name")
        } catch (e: Exception) {
            err = (e.message ?: e.javaClass.simpleName).take(180)
            setStatus("$name failed: $err")
            Log.w(TAG, "print failed (lan=$useLan local=$local ip=$ip)", e)
        }
        try { reportDone(server, key, id, ok, err) } catch (e: Exception) {
            Log.w(TAG, "could not report job $id", e)
        }
    }

    private fun reportDone(server: String, key: String, id: Int, ok: Boolean, error: String) {
        val url = URL("${server.trimEnd('/')}/api/agent/jobs/$id/done/")
        val c = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            setRequestProperty("X-Agent-Key", key)
            setRequestProperty("Content-Type", "application/json")
            connectTimeout = 8000
            readTimeout = 12000
        }
        try {
            val payload = JSONObject().put("ok", ok).put("error", error).toString()
            c.outputStream.use { it.write(payload.toByteArray()) }
            c.responseCode   // fire it
        } finally {
            c.disconnect()
        }
    }

    // ---------------------------------------------------------------- plumbing

    private fun sleep(ms: Long) {
        try { Thread.sleep(ms) } catch (e: InterruptedException) { /* shutting down */ }
    }

    private fun setStatus(s: String) {
        lastStatus = s
        notify(s)
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val ch = NotificationChannel(
            CHANNEL, "FastPOS printing", NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Keeps kitchen tickets printing while the app is open."
            setShowBadge(false)
        }
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
            .createNotificationChannel(ch)
    }

    private fun notification(text: String): Notification {
        val b = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            Notification.Builder(this, CHANNEL) else @Suppress("DEPRECATION") Notification.Builder(this)
        return b.setContentTitle("FastPOS printing")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setOngoing(true)
            .build()
    }

    private fun notify(text: String) {
        try {
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager)
                .notify(NOTIF_ID, notification(text))
        } catch (e: Exception) { /* notifications denied; the service still works */ }
    }
}
