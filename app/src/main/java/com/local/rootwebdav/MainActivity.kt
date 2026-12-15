package com.local.rootwebdav

import android.content.*
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Color
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var statusText: TextView
    private lateinit var toggleBtn: Button

    private val statusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) = updateUi()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("cfg", Context.MODE_PRIVATE)

        val rootLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#121212"))
            setPadding(48, 64, 48, 48)
        }

        val title = TextView(this).apply {
            text = "Root WebDAV Server (Fixed IP)"
            textSize = 20f
            setTextColor(Color.WHITE)
        }

        statusText = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.parseColor("#81D4FA"))
            setPadding(0, 24, 0, 32)
        }

        val folderInput = EditText(this).apply {
            hint = "Shared Folder Path"
            setText(prefs.getString("folder", "/storage/emulated/0"))
            setTextColor(Color.WHITE)
        }

        val portInput = EditText(this).apply {
            hint = "Port (e.g. 8080)"
            setText(prefs.getInt("port", 8080).toString())
            setTextColor(Color.WHITE)
        }

        val staticIpInput = EditText(this).apply {
            hint = "Static wlan0 Alias IP (Optional)"
            setText(prefs.getString("static_ip", "192.168.43.250"))
            setTextColor(Color.WHITE)
        }

        val httpsSwitch = Switch(this).apply {
            text = "Enable HTTPS (TLS)"
            isChecked = prefs.getBoolean("https", false)
            setTextColor(Color.WHITE)
            setPadding(0, 20, 0, 20)
        }

        toggleBtn = Button(this).apply {
            setOnClickListener {
                prefs.edit()
                    .putString("folder", folderInput.text.toString().trim())
                    .putInt("port", portInput.text.toString().toIntOrNull() ?: 8080)
                    .putString("static_ip", staticIpInput.text.toString().trim())
                    .putBoolean("https", httpsSwitch.isChecked)
                    .apply()

                val intent = Intent(this@MainActivity, ServerService::class.java)
                if (ServerService.isRunning) {
                    intent.action = ServerService.ACTION_STOP
                    startService(intent)
                } else {
                    intent.action = ServerService.ACTION_START
                    ContextCompat.startForegroundService(this@MainActivity, intent)
                }
            }
        }

        val shortcutBtn = Button(this).apply {
            text = "+ Add 1-Tap Home Shortcut"
            setOnClickListener { pinOneTapShortcut() }
        }

        rootLayout.addView(title)
        rootLayout.addView(statusText)
        rootLayout.addView(folderInput)
        rootLayout.addView(portInput)
        rootLayout.addView(staticIpInput)
        rootLayout.addView(httpsSwitch)
        rootLayout.addView(toggleBtn)
        rootLayout.addView(shortcutBtn)

        setContentView(ScrollView(this).apply { addView(rootLayout) })
        updateUi()
    }

    private fun pinOneTapShortcut() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val sm = getSystemService(ShortcutManager::class.java)
            if (sm != null && sm.isRequestPinShortcutSupported) {
                val toggleIntent = Intent(this, ToggleActivity::class.java).apply {
                    action = "com.local.rootwebdav.ACTION_TOGGLE"
                }
                val shortcut = ShortcutInfo.Builder(this, "toggle_webdav_1tap")
                    .setShortLabel("WebDAV Toggle")
                    .setLongLabel("Wi-Fi + WebDAV Server")
                    .setIcon(Icon.createWithResource(this, android.R.drawable.ic_menu_share))
                    .setIntent(toggleIntent)
                    .build()
                sm.requestPinShortcut(shortcut, null)
            }
        }
    }

    private fun updateUi() {
        statusText.text = ServerService.currentStatus
        toggleBtn.text = if (ServerService.isRunning) "STOP SERVER" else "START SERVER (ROOT)"
    }

    override fun onResume() {
        super.onResume()
        ContextCompat.registerReceiver(
            this, statusReceiver, IntentFilter("com.local.rootwebdav.STATUS_CHANGED"),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        updateUi()
    }

    override fun onPause() {
        super.onPause()
        unregisterReceiver(statusReceiver)
    }
}
