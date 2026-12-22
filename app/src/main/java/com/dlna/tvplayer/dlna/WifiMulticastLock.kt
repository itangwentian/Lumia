package com.dlna.tvplayer.dlna

import android.content.Context
import android.net.wifi.WifiManager

/**
 * 只在一轮发现期间持有的 Wi-Fi 组播锁。
 */
class WifiMulticastLock(private val context: Context) : SsdpDiscovery.LockProvider {

    override fun acquire(): AutoCloseable {
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            ?: return AutoCloseable { }
        val lock = runCatching {
            wifi.createMulticastLock(MULTICAST_LOCK_TAG).apply {
                setReferenceCounted(false)
                acquire()
            }
        }.getOrNull() ?: return AutoCloseable { }
        return AutoCloseable {
            runCatching {
                if (lock.isHeld) lock.release()
            }
        }
    }

    private companion object {
        const val MULTICAST_LOCK_TAG = "dlna-discovery"
    }
}
