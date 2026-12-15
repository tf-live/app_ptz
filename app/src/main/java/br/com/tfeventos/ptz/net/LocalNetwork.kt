package br.com.tfeventos.ptz.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Build

/**
 * Faz o app usar sempre a rede Wi-Fi/cabo para falar com as câmeras.
 * Sem isso, se o Wi-Fi do evento não tem internet, o Android pode mandar o tráfego pelos dados
 * móveis e as câmeras "somem".
 *
 * Também segura o Wi-Fi do aparelho em modo de baixo atraso (WifiLock): sem isso o rádio "cochila" entre
 * um toque e outro e o primeiro movimento depois de uma pausa pode demorar.
 */
class NetworkBinder(context: Context) {
    private val appContext = context.applicationContext
    private val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private var callback: ConnectivityManager.NetworkCallback? = null
    private var bound: Network? = null
    private var wifiLock: WifiManager.WifiLock? = null

    @Suppress("DEPRECATION")
    fun start() {
        acquireWifiLock()
        if (callback != null) return
        // Liga já na rede atual (o callback só avisa um instante depois)
        try {
            for (n in cm.allNetworks) {
                val caps = cm.getNetworkCapabilities(n) ?: continue
                val lan = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                if (lan && !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                    bind(n)
                    break
                }
            }
        } catch (_: Exception) {
        }
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
            .build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                bind(network)
            }

            override fun onLost(network: Network) {
                if (bound == network) {
                    bound = null
                    try {
                        cm.bindProcessToNetwork(null)
                    } catch (_: Exception) {
                    }
                }
            }
        }
        try {
            cm.registerNetworkCallback(request, cb)
            callback = cb
        } catch (_: Exception) {
        }
    }

    fun stop() {
        releaseWifiLock()
        callback?.let {
            try {
                cm.unregisterNetworkCallback(it)
            } catch (_: Exception) {
            }
        }
        callback = null
        bound = null
        try {
            cm.bindProcessToNetwork(null)
        } catch (_: Exception) {
        }
    }

    @Suppress("DEPRECATION")
    private fun acquireWifiLock() {
        try {
            if (wifiLock?.isHeld == true) return
            val wm = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
            val mode = if (Build.VERSION.SDK_INT >= 29) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            val lock = wm.createWifiLock(mode, "TFPTZ")
            lock.setReferenceCounted(false)
            lock.acquire()
            wifiLock = lock
        } catch (_: Exception) {
            // sem permissão ou sem Wi-Fi: segue sem o bloqueio
        }
    }

    private fun releaseWifiLock() {
        try {
            val l = wifiLock
            if (l != null && l.isHeld) l.release()
        } catch (_: Exception) {
        }
        wifiLock = null
    }

    private fun bind(network: Network) {
        try {
            if (cm.bindProcessToNetwork(network)) bound = network
        } catch (_: Exception) {
        }
    }
}
