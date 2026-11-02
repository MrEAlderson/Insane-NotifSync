package de.marcely.notifsyncer.utils

import android.content.Context
import android.net.ConnectivityManager
import android.net.wifi.WifiManager
import android.util.Log
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.Locale

object NetworkUtils {

    @Suppress("DEPRECATION")
    fun getGatewayIp(context: Context): String? {
        try {
            val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val dhcpInfo = wifiManager?.dhcpInfo
            if (dhcpInfo != null && dhcpInfo.gateway != 0) {
                val gatewayInt = dhcpInfo.gateway
                val ip = String.format(
                    Locale.US,
                    "%d.%d.%d.%d",
                    gatewayInt and 0xff,
                    gatewayInt shr 8 and 0xff,
                    gatewayInt shr 16 and 0xff,
                    gatewayInt shr 24 and 0xff
                )
                if (ip != "0.0.0.0") return ip
            }

            val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val activeNetwork = cm?.activeNetwork
            val linkProps = cm?.getLinkProperties(activeNetwork)
            linkProps?.routes?.forEach { route ->
                if (route.isDefaultRoute) {
                    val gateway = route.gateway?.hostAddress
                    if (!gateway.isNullOrEmpty() && gateway != "0.0.0.0") {
                        return gateway
                    }
                }
            }
        } catch (e: Exception) {
            Log.e("NetworkUtils", "Error getting gateway IP", e)
        }
        return null
    }

    fun getBroadcastAddresses(): List<InetAddress> {
        val broadcastList = mutableListOf<InetAddress>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            if (interfaces != null) {
                while (interfaces.hasMoreElements()) {
                    val networkInterface = interfaces.nextElement()
                    if (networkInterface.isLoopback || !networkInterface.isUp) continue
                    for (interfaceAddress in networkInterface.interfaceAddresses) {
                        val broadcast = interfaceAddress.broadcast
                        if (broadcast != null) {
                            broadcastList.add(broadcast)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.e("NetworkUtils", "Error getting broadcast addresses", e)
        }
        if (broadcastList.isEmpty()) {
            try {
                broadcastList.add(InetAddress.getByName("255.255.255.255"))
            } catch (_: Exception) {}
        }
        return broadcastList
    }

    fun getLocalIpAddresses(): List<String> {
        val ipList = mutableListOf<String>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            if (interfaces != null) {
                while (interfaces.hasMoreElements()) {
                    val networkInterface = interfaces.nextElement()
                    if (networkInterface.isLoopback || !networkInterface.isUp) continue
                    for (interfaceAddress in networkInterface.interfaceAddresses) {
                        val address = interfaceAddress.address
                        if (address != null && !address.isLoopbackAddress) {
                            val hostAddress = address.hostAddress
                            if (!hostAddress.isNullOrEmpty() && !hostAddress.contains(":")) {
                                ipList.add(hostAddress)
                            }
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.e("NetworkUtils", "Error getting local IP addresses", e)
        }
        return ipList
    }

    fun getSubnetPrefixes(context: Context): List<String> {
        val prefixes = mutableSetOf<String>()
        val gateway = getGatewayIp(context)
        if (!gateway.isNullOrEmpty()) {
            val lastDot = gateway.lastIndexOf('.')
            if (lastDot > 0) {
                prefixes.add(gateway.substring(0, lastDot))
            }
        }
        for (ip in getLocalIpAddresses()) {
            val lastDot = ip.lastIndexOf('.')
            if (lastDot > 0) {
                prefixes.add(ip.substring(0, lastDot))
            }
        }
        return prefixes.toList()
    }
}
