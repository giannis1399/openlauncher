package com.openlauncher.app.util

import android.os.IBinder
import android.os.Parcel
import android.util.Log

/**
 * Reads the hzbhd head-unit "share" data services (share_MCU, share_HARDWARE,
 * share_SOURCE_MANAGER …). The vendor apps publish system state there — headlight
 * input, current source, tuner frequency and RDS name — through a plain AIDL
 * interface, which we call by hand so no vendor library is needed.
 * Returns null on units without these services.
 */
object HzbhdShare {
    private const val TAG = "HzbhdShare"
    private const val DESCRIPTOR = "com.hzbhd.proxy.share.aidl.IShareDataService"
    private const val TX_GET_INT = 3
    private const val TX_GET_STRING = 8

    const val MCU = "MCU"
    const val HARDWARE = "HARDWARE"
    const val SOURCE_MANAGER = "SOURCE_MANAGER"

    const val KEY_LIGHT = "sys.Light"                              // 1 = headlights on (ILL wire)
    const val KEY_RADIO_INFO = "radio.RadioInfo"                   // JSON: band, freq, unit, psName…
    const val KEY_CURRENT_SOURCE = "sourcemanager.CurrentSource"   // JSON: id, pkgName, clsName
    const val SOURCE_FM = 18

    private val getService by lazy {
        runCatching {
            Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java)
        }.getOrNull()
    }
    private val binders = HashMap<String, IBinder>()
    private var warned = false

    private fun binder(module: String): IBinder? = synchronized(binders) {
        binders[module]?.takeIf { it.isBinderAlive }?.let { return it }
        val b = runCatching { getService?.invoke(null, "share_$module") as IBinder? }.getOrNull()
        if (b != null) binders[module] = b
        else if (!warned) { warned = true; Log.w(TAG, "share_$module not reachable") }
        b
    }

    val available: Boolean get() = binder(MCU) != null

    private fun <T> call(module: String, code: Int, key: String, read: (Parcel) -> T): T? {
        val b = binder(module) ?: return null
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(DESCRIPTOR)
            data.writeString(key)
            b.transact(code, data, reply, 0)
            reply.readException()
            read(reply)
        } catch (e: Exception) {
            Log.w(TAG, "call $module/$key failed: $e")
            synchronized(binders) { binders.remove(module) }
            null
        } finally {
            data.recycle(); reply.recycle()
        }
    }

    fun getInt(module: String, key: String): Int? = call(module, TX_GET_INT, key) { it.readInt() }
    fun getString(module: String, key: String): String? = call(module, TX_GET_STRING, key) { it.readString() }

    const val MISC = "MISC"
    const val KEY_REVERSE = "misc.Reverse"

    /** Reverse gear engaged (camera on screen)? null when unknown. */
    fun reverseOn(): Boolean? = getInt(MISC, KEY_REVERSE)?.takeIf { it >= 0 }?.let { it != 0 }

    /** Source id the unit restored as foreground (18 = FM, 1..7 = SD/USB, 22/24 = BT audio). */
    fun currentSourceId(): Int? = getString(SOURCE_MANAGER, KEY_CURRENT_SOURCE)
        ?.let { runCatching { org.json.JSONObject(it).optInt("id", -1) }.getOrNull() }

    /** Headlights on? null when the unit doesn't report it. */
    fun headlightsOn(): Boolean? = getInt(MCU, KEY_LIGHT)?.takeIf { it >= 0 }?.let { it != 0 }

    /** Current tuner state when the radio is the active source, else null. */
    data class Radio(val band: String, val freq: String, val unit: String, val psName: String, val presetIndex: Int = 0)

    fun activeRadio(): Radio? {
        val src = getString(SOURCE_MANAGER, KEY_CURRENT_SOURCE) ?: return null
        val id = runCatching { org.json.JSONObject(src).optInt("id", -1) }.getOrDefault(-1)
        if (id != SOURCE_FM) return null
        val info = getString(HARDWARE, KEY_RADIO_INFO) ?: return null
        return runCatching {
            val j = org.json.JSONObject(info)
            Radio(
                band   = j.optString("band", "FM"),
                freq   = j.optString("freq", ""),
                unit   = j.optString("unit", "MHz"),
                psName = j.optString("psName", "").trim(),
                presetIndex = j.optInt("presetIndex", 0)
            )
        }.getOrNull()
    }

    // ---- Key injection (hzbhd_KeyDispatcher) -------------------------------------
    // Same path as the steering-wheel / panel buttons: the dispatcher hands the key
    // to whichever app owns the current source (the radio for FM → seek).
    private const val KEY_DESCRIPTOR = "com.hzbhd.proxy.keydispatcher.aidl.IKeyDispatcherService"
    private const val TX_SET_KEY_EVENT = 5
    const val K_NEXT = 20        // next preset
    const val K_PREV = 21        // previous preset
    const val K_SEEK_UP = 22     // K_FASTF: tuner seeks to the next station
    const val K_SEEK_DOWN = 23   // K_FASTB
    const val K_1 = 33           // K_1..K_6 = 33..38: recall preset 1..6
    private const val ACTION_CLICK = 0

    /** Sends a hardware-style key click; true if the dispatcher accepted the call. */
    fun sendKey(key: Int): Boolean {
        val b = runCatching { getService?.invoke(null, "hzbhd_KeyDispatcher") as IBinder? }.getOrNull()
            ?: return false
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(KEY_DESCRIPTOR)
            data.writeInt(key)
            data.writeInt(ACTION_CLICK)
            data.writeInt(0)          // no beep
            data.writeInt(0)          // no Bundle
            b.transact(TX_SET_KEY_EVENT, data, reply, 0)
            reply.readException()
            true
        } catch (e: Exception) {
            Log.w(TAG, "sendKey $key failed: $e")
            false
        } finally {
            data.recycle(); reply.recycle()
        }
    }
}
