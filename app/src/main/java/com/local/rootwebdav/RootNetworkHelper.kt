package com.local.rootwebdav

import android.annotation.SuppressLint
import android.content.Context
import android.net.wifi.WifiManager
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pGroup
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Looper
import java.io.DataOutputStream

object RootNetworkHelper {

    const val FIXED_P2P_IP = "192.168.49.1"

    fun runRootCommands(vararg commands: String): Boolean {
        return try {
            val process = Runtime.getRuntime().exec("su")
            DataOutputStream(process.outputStream).use { os ->
                for (cmd in commands) {
                    os.writeBytes("$cmd\n")
                }
                os.writeBytes("exit\n")
                os.flush()
            }
            process.waitFor() == 0
        } catch (e: Exception) {
            false
        }
    }

    fun grantPermissionsViaRoot(packageName: String) {
        runRootCommands(
            "appops set $packageName MANAGE_EXTERNAL_STORAGE allow",
            "pm grant $packageName android.permission.ACCESS_FINE_LOCATION",
            "pm grant $packageName android.permission.NEARBY_WIFI_DEVICES",
            "pm grant $packageName android.permission.POST_NOTIFICATIONS",
            "dumpsys deviceidle whitelist +$packageName"
        )
    }

    fun ensureWifiEnabled(context: Context) {
        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        if (!wm.isWifiEnabled) {
            runRootCommands("svc wifi enable")
            var tries = 0
            while (!wm.isWifiEnabled && tries < 15) {
                Thread.sleep(250)
                tries++
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun startFixedIpRepeater(
        context: Context,
        customSsid: String,
        customPass: String,
        staticWlanIp: String,
        onReady: (ip: String, ssid: String, pass: String) -> Unit
    ) {
        ensureWifiEnabled(context)

        if (staticWlanIp.isNotBlank()) {
            runRootCommands(
                "ip addr replace $staticWlanIp/24 dev wlan0 2>/dev/null || true"
            )
        }

        val p2pManager = context.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
        val channel = p2pManager?.initialize(context, Looper.getMainLooper(), null)

        if (p2pManager == null || channel == null) {
            onReady(staticWlanIp.ifBlank { FIXED_P2P_IP }, "Wi-Fi", "")
            return
        }

        p2pManager.removeGroup(channel, object : WifiP2pManager.ActionListener {
            override fun onSuccess() = createP2pGroup(p2pManager, channel, customSsid, customPass, onReady)
            override fun onFailure(reason: Int) = createP2pGroup(p2pManager, channel, customSsid, customPass, onReady)
        })
    }

    @SuppressLint("MissingPermission")
    private fun createP2pGroup(
        p2pManager: WifiP2pManager,
        channel: WifiP2pManager.Channel,
        customSsid: String,
        customPass: String,
        onReady: (ip: String, ssid: String, pass: String) -> Unit
    ) {
        val listener = object : WifiP2pManager.ActionListener {
            override fun onSuccess() {
                p2pManager.requestGroupInfo(channel) { group: WifiP2pGroup? ->
                    val ssid = group?.networkName ?: customSsid
                    val pass = group?.passphrase ?: customPass
                    onReady(FIXED_P2P_IP, ssid, pass)
                }
            }
            override fun onFailure(reason: Int) {
                onReady(FIXED_P2P_IP, "Wi-Fi (Check IP)", "")
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val config = WifiP2pConfig.Builder()
                    .setNetworkName(customSsid)
                    .setPassphrase(customPass)
                    .build()
                p2pManager.createGroup(channel, config, listener)
            } catch (e: Exception) {
                p2pManager.createGroup(channel, listener)
            }
        } else {
            p2pManager.createGroup(channel, listener)
        }
    }

    @SuppressLint("MissingPermission")
    fun stopFixedIpRepeater(context: Context, staticWlanIp: String) {
        val p2pManager = context.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
        val channel = p2pManager?.initialize(context, Looper.getMainLooper(), null)
        if (p2pManager != null && channel != null) {
            p2pManager.removeGroup(channel, null)
        }
        if (staticWlanIp.isNotBlank()) {
            runRootCommands("ip addr del $staticWlanIp/24 dev wlan0 2>/dev/null || true")
        }
    }
}
