package com.local.rootwebdav

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.core.content.ContextCompat

class ToggleActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val serviceIntent = Intent(this, ServerService::class.java)
        if (ServerService.isRunning) {
            serviceIntent.action = ServerService.ACTION_STOP
            startService(serviceIntent)
            Toast.makeText(this, "WebDAV Server OFF", Toast.LENGTH_SHORT).show()
        } else {
            serviceIntent.action = ServerService.ACTION_START
            ContextCompat.startForegroundService(this, serviceIntent)
            Toast.makeText(this, "Wi-Fi ON + WebDAV Starting...", Toast.LENGTH_SHORT).show()
        }
        finish()
    }
}
