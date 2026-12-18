package in.janusia.vpn

import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {
    private var connected = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val statusText = TextView(this).apply {
            text = "Janusia VPN\nStatus: Disconnected"
            textSize = 22f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }

        val toggleBtn = Button(this).apply {
            text = "Connect"
            setOnClickListener {
                connected = !connected
                statusText.text = if (connected) {
                    "Janusia VPN\nStatus: Connected (Ready)"
                } else {
                    "Janusia VPN\nStatus: Disconnected"
                }
                text = if (connected) "Disconnect" else "Connect"
            }
        }

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#070B14"))
            setPadding(48, 48, 48, 48)
            addView(statusText)
            addView(toggleBtn)
        }

        setContentView(layout)
    }
}
ok
