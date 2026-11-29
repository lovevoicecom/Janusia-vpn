package com.janusia.vpn

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.wireguard.android.backend.GoBackend
import com.wireguard.android.backend.Tunnel
import com.wireguard.config.Config
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

class MainActivity : Activity() {

    companion object {
        private const val REQ_VPN = 100
        private const val INK = 0xFF0F1A2E.toInt()
        private const val AMBER = 0xFFF5A524.toInt()
        private const val MIST = 0xFFF3F5F8.toInt()
        private const val TEAL = 0xFF2A9D8F.toInt()
        private const val RED = 0xFFD1495B.toInt()
        private const val MUTED = 0xFF9AA7BD.toInt()

        private var backend: GoBackend? = null
        private val tunnel = object : Tunnel {
            override fun getName(): String = "janusia"
            override fun onStateChange(newState: Tunnel.State) {}
        }
    }

    private lateinit var prefs: SharedPreferences
    private val ui = Handler(Looper.getMainLooper())

    // Main-screen views (only valid while the main screen is shown)
    private var statusView: TextView? = null
    private var trafficView: TextView? = null
    private var toggleBtn: Button? = null
    private var polling = false

    private val poll = object : Runnable {
        override fun run() {
            if (!polling) return
            refreshStatus()
            ui.postDelayed(this, 1500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("janusia", Context.MODE_PRIVATE)
        window.statusBarColor = INK
        window.navigationBarColor = INK
        if (prefs.getString("config", null) != null) showMain() else showLogin()
    }

    override fun onResume() {
        super.onResume()
        if (statusView != null) startPolling()
    }

    override fun onPause() {
        super.onPause()
        polling = false
        ui.removeCallbacks(poll)
    }

    // ------------------------------------------------------------------ UI helpers

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun pill(color: Int, radius: Int = 28): GradientDrawable =
        GradientDrawable().apply { setColor(color); cornerRadius = dp(radius).toFloat() }

    private fun label(text: String, size: Float, color: Int, bold: Boolean = false): TextView =
        TextView(this).apply {
            this.text = text
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun field(hint: String, password: Boolean): EditText =
        EditText(this).apply {
            this.hint = hint
            setHintTextColor(MUTED)
            setTextColor(Color.WHITE)
            textSize = 16f
            setSingleLine()
            inputType = if (password)
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            else
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
            background = pill(0xFF1B2A47.toInt(), 14)
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }

    private fun button(text: String, bg: Int, fg: Int): Button =
        Button(this).apply {
            this.text = text
            isAllCaps = false
            textSize = 16f
            setTextColor(fg)
            background = pill(bg, 14)
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }

    private fun screen(build: LinearLayout.() -> Unit) {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(48), dp(24), dp(32))
            build()
        }
        setContentView(ScrollView(this).apply { setBackgroundColor(INK); isFillViewport = true; addView(col) })
    }

    private fun LinearLayout.gap(h: Int) {
        addView(View(context), LinearLayout.LayoutParams(1, dp(h)))
    }

    // ------------------------------------------------------------------ Login screen

    private fun showLogin(message: String = "") {
        statusView = null
        screen {
            addView(label("Janusia VPN", 28f, Color.WHITE, true))
            gap(4)
            addView(label("Log in to add this phone as a device.", 15f, MUTED))
            gap(28)
            val email = field("Email", false)
            val pass = field("Password", true)
            val msg = label(message, 14f, AMBER)
            val login = button("Log in", AMBER, INK)
            val signup = button("Create account", 0xFF1B2A47.toInt(), Color.WHITE)
            addView(email); gap(12); addView(pass); gap(16)
            addView(login); gap(10); addView(signup); gap(16); addView(msg)

            fun busy(on: Boolean, text: String = "") {
                login.isEnabled = !on; signup.isEnabled = !on; msg.setTextColor(AMBER); msg.text = text
            }

            login.setOnClickListener {
                val e = email.text.toString().trim()
                val p = pass.text.toString()
                if (e.isEmpty() || p.isEmpty()) { msg.text = "Enter email and password."; return@setOnClickListener }
                busy(true, "Logging in...")
                thread {
                    try {
                        val (code, text) = http("POST", "${BuildConfig.SUPABASE_URL}/auth/v1/token?grant_type=password",
                            sbHeaders(), JSONObject().put("email", e).put("password", p).toString())
                        val j = JSONObject(text)
                        if (code != 200) throw Exception(j.optString("error_description", j.optString("msg", "Login failed")))
                        val access = j.getString("access_token")
                        prefs.edit().putString("access", access).putString("refresh", j.getString("refresh_token"))
                            .putString("email", e).apply()
                        ensureDevice(access)
                        ui.post { showMain() }
                    } catch (ex: Exception) {
                        ui.post { busy(false, ex.message ?: "Login failed"); msg.setTextColor(RED) }
                    }
                }
            }

            signup.setOnClickListener {
                val e = email.text.toString().trim()
                val p = pass.text.toString()
                if (e.isEmpty() || p.length < 6) { msg.text = "Enter email and a password of 6+ characters."; return@setOnClickListener }
                busy(true, "Creating account...")
                thread {
                    try {
                        val (code, text) = http("POST", "${BuildConfig.SUPABASE_URL}/auth/v1/signup",
                            sbHeaders(), JSONObject().put("email", e).put("password", p).toString())
                        if (code !in 200..299) {
                            val j = JSONObject(text)
                            throw Exception(j.optString("msg", j.optString("error_description", "Sign up failed")))
                        }
                        ui.post { busy(false, "Account created. If email confirmation is on, confirm your email first, then log in.") }
                    } catch (ex: Exception) {
                        ui.post { busy(false, ex.message ?: "Sign up failed"); msg.setTextColor(RED) }
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ Main screen

    private fun showMain() {
        val config = prefs.getString("config", null)
        if (config == null) { showLogin(); return }
        val server = Regex("Endpoint\\s*=\\s*(\\S+)").find(config)?.groupValues?.get(1) ?: "unknown"

        screen {
            addView(label("Janusia VPN", 28f, Color.WHITE, true))
            gap(4)
            addView(label(prefs.getString("email", "") ?: "", 14f, MUTED))
            gap(32)

            val status = label("Disconnected", 22f, AMBER, true).apply { gravity = Gravity.CENTER }
            val traffic = label("", 14f, MUTED).apply { gravity = Gravity.CENTER }
            val toggle = button("Connect", AMBER, INK)
            statusView = status; trafficView = traffic; toggleBtn = toggle

            addView(status); gap(6); addView(traffic); gap(28); addView(toggle); gap(28)
            addView(label("Server: $server", 13f, MUTED))
            addView(label("Device: ${Build.MODEL}", 13f, MUTED))
            gap(28)

            val remove = button("Remove this device and log out", 0xFF1B2A47.toInt(), Color.WHITE)
            addView(remove)

            toggle.setOnClickListener { toggleTunnel() }
            remove.setOnClickListener { removeDevice() }
        }
        startPolling()
    }

    private fun startPolling() {
        polling = true
        ui.removeCallbacks(poll)
        ui.post(poll)
    }

    private fun fmt(b: Long): String = when {
        b < 1024 -> "$b B"
        b < 1024 * 1024 -> "${b / 1024} KB"
        else -> String.format("%.1f MB", b / 1048576.0)
    }

    private fun refreshStatus() {
        val s = statusView ?: return
        thread {
            var state = Tunnel.State.DOWN
            var rx = 0L
            var tx = 0L
            try {
                state = backend().getState(tunnel)
                if (state == Tunnel.State.UP) {
                    val st = backend().getStatistics(tunnel)
                    rx = st.totalRx(); tx = st.totalTx()
                }
            } catch (e: Exception) { /* not up */ }
            ui.post {
                if (statusView == null) return@post
                if (state == Tunnel.State.UP) {
                    // Real check: data only flows back if the server answered the handshake.
                    if (rx > 0) { s.text = "Connected"; s.setTextColor(TEAL) }
                    else { s.text = "Connecting... waiting for server"; s.setTextColor(AMBER) }
                    trafficView?.text = "Down ${fmt(rx)}   Up ${fmt(tx)}"
                    toggleBtn?.text = "Disconnect"
                } else {
                    s.text = "Disconnected"; s.setTextColor(AMBER)
                    trafficView?.text = ""
                    toggleBtn?.text = "Connect"
                }
            }
        }
    }

    // ------------------------------------------------------------------ VPN control

    private fun backend(): GoBackend =
        backend ?: GoBackend(applicationContext).also { backend = it }

    private fun toggleTunnel() {
        thread {
            val up = try { backend().getState(tunnel) == Tunnel.State.UP } catch (e: Exception) { false }
            if (up) ui.post { setTunnel(false) } else ui.post { requestVpn() }
        }
    }

    private fun requestVpn() {
        val intent = VpnService.prepare(this)
        if (intent != null) startActivityForResult(intent, REQ_VPN) else setTunnel(true)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == REQ_VPN) {
            if (resultCode == RESULT_OK) setTunnel(true)
            else statusView?.apply { text = "VPN permission was denied"; setTextColor(RED) }
        } else {
            @Suppress("DEPRECATION")
            super.onActivityResult(requestCode, resultCode, data)
        }
    }

    private fun setTunnel(up: Boolean) {
        thread {
            try {
                val text = prefs.getString("config", null) ?: throw Exception("No device config saved.")
                val cfg = Config.parse(ByteArrayInputStream(text.toByteArray()))
                backend().setState(tunnel, if (up) Tunnel.State.UP else Tunnel.State.DOWN, cfg)
            } catch (e: Exception) {
                ui.post { statusView?.apply { this.text = "Error: ${e.message}"; setTextColor(RED) } }
            }
        }
    }

    private fun removeDevice() {
        statusView?.apply { text = "Removing device..."; setTextColor(AMBER) }
        thread {
            try {
                val cfg = prefs.getString("config", null)
                if (cfg != null) {
                    try { backend().setState(tunnel, Tunnel.State.DOWN, Config.parse(ByteArrayInputStream(cfg.toByteArray()))) } catch (e: Exception) { }
                }
                val id = prefs.getString("peer_id", null)
                if (id != null) {
                    try {
                        val token = freshToken()
                        http("DELETE", "${BuildConfig.API_URL}/api/peers/$id", mapOf("Authorization" to "Bearer $token"), null)
                    } catch (e: Exception) { /* you can also delete it from the website */ }
                }
            } finally {
                prefs.edit().clear().apply()
                ui.post { showLogin("Logged out.") }
            }
        }
    }

    // ------------------------------------------------------------------ Network

    private fun sbHeaders(): Map<String, String> =
        mapOf("apikey" to BuildConfig.SUPABASE_ANON_KEY, "Content-Type" to "application/json")

    private fun http(method: String, url: String, headers: Map<String, String>, body: String?): Pair<Int, String> {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = 15000
            c.readTimeout = 20000
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            if (body != null) {
                c.doOutput = true
                c.outputStream.use { it.write(body.toByteArray()) }
            }
            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
            return Pair(code, text)
        } finally {
            c.disconnect()
        }
    }

    private fun freshToken(): String {
        val refresh = prefs.getString("refresh", null) ?: throw Exception("Not logged in.")
        val (code, text) = http("POST", "${BuildConfig.SUPABASE_URL}/auth/v1/token?grant_type=refresh_token",
            sbHeaders(), JSONObject().put("refresh_token", refresh).toString())
        if (code != 200) throw Exception("Session expired. Log in again.")
        val j = JSONObject(text)
        prefs.edit().putString("access", j.getString("access_token")).putString("refresh", j.getString("refresh_token")).apply()
        return j.getString("access_token")
    }

    /** Creates this phone as a device on the server (once) and stores the WireGuard config. */
    private fun ensureDevice(token: String) {
        if (prefs.getString("config", null) != null) return
        val headers = mapOf("Authorization" to "Bearer $token", "Content-Type" to "application/json")
        val (code, text) = http("POST", "${BuildConfig.API_URL}/api/peers", headers,
            JSONObject().put("name", Build.MODEL).toString())
        val j = try { JSONObject(text) } catch (e: Exception) { JSONObject() }
        if (code != 201) throw Exception(j.optString("error", "Could not reach the VPN server (HTTP $code)."))
        prefs.edit().putString("config", j.getString("config")).putString("peer_id", j.getString("id")).apply()
    }
}
