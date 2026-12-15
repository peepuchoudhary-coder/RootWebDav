package com.local.rootwebdav

import android.app.*
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.os.IBinder
import java.io.File

class ServerService : Service() {

    companion object {
        const val CHANNEL_ID = "webdav_channel"
        const val ACTION_START = "START"
        const val ACTION_STOP = "STOP"
        @Volatile var isRunning = false
        @Volatile var currentStatus = "Stopped"
        @Volatile var currentUrl = ""
    }

    private var webDavServer: WebDavServer? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopServerAndSelf()
            return START_NOT_STICKY
        }

        if (!isRunning) {
            startServer()
        }
        return START_STICKY
    }

    private fun startServer() {
        createNotificationChannel()
        startForeground(101, buildNotification("Starting Wi-Fi & Fixed IP..."))

        val prefs = getSharedPreferences("cfg", Context.MODE_PRIVATE)
        val folderPath = prefs.getString("folder", "/storage/emulated/0") ?: "/storage/emulated/0"
        val port = prefs.getInt("port", 8080)
        val useHttps = prefs.getBoolean("https", false)
        val p2pSsid = prefs.getString("ssid", "DIRECT-RW-WebDAV") ?: "DIRECT-RW-WebDAV"
        val p2pPass = prefs.getString("pass", "12345678") ?: "12345678"
        val staticWlanIp = prefs.getString("static_ip", "192.168.43.250") ?: "192.168.43.250"

        Thread {
            RootNetworkHelper.grantPermissionsViaRoot(packageName)
            RootNetworkHelper.startFixedIpRepeater(this, p2pSsid, p2pPass, staticWlanIp) { ip, ssid, pass ->
                try {
                    webDavServer = WebDavServer(this, File(folderPath), port, useHttps).apply { start() }
                    val proto = if (useHttps) "https" else "http"
                    currentUrl = "$proto://$ip:$port"
                    currentStatus = "ON • $currentUrl\nWi-Fi Direct: $ssid | Pass: $pass"
                    isRunning = true

                    val nm = getSystemService(NotificationManager::class.java)
                    nm.notify(101, buildNotification("$currentUrl ($ssid)"))
                    sendBroadcast(Intent("com.local.rootwebdav.STATUS_CHANGED"))
                } catch (e: Exception) {
                    currentStatus = "Error: ${e.message}"
                    stopServerAndSelf()
                }
            }
        }.start()
    }

    private fun stopServerAndSelf() {
        val prefs = getSharedPreferences("cfg", Context.MODE_PRIVATE)
        val staticWlanIp = prefs.getString("static_ip", "192.168.43.250") ?: "192.168.43.250"
        webDavServer?.stop()
        webDavServer = null
        RootNetworkHelper.stopFixedIpRepeater(this, staticWlanIp)
        isRunning = false
        currentStatus = "Stopped"
        currentUrl = ""
        sendBroadcast(Intent("com.local.rootwebdav.STATUS_CHANGED"))
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun buildNotification(text: String): Notification {
        val stopIntent = Intent(this, ServerService::class.java).apply { action = ACTION_STOP }
        val stopPending = PendingIntent.getService(
            this, 1, stopIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val openIntent = PendingIntent.getActivity(
            this, 2, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )

        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("WebDAV Server Active")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_share)
            .setContentIntent(openIntent)
            .addAction(Notification.Action.Builder(null as Icon?, "STOP", stopPending).build())
            .setOngoing(true)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(CHANNEL_ID, "WebDAV Server", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
