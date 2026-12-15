package br.com.tfeventos.ptz.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import br.com.tfeventos.ptz.core.LinkKind
import br.com.tfeventos.ptz.core.TrackKind
import br.com.tfeventos.ptz.core.Tuning
import java.io.File
import java.io.FileOutputStream
import org.json.JSONArray
import org.json.JSONObject

/** Guarda câmeras, ajustes, predefinições e miniaturas no próprio aparelho. */
class Store(context: Context) {
    private val appContext = context.applicationContext
    private val sp = appContext.getSharedPreferences("tfptz", Context.MODE_PRIVATE)
    private val thumbDir = File(appContext.filesDir, "thumbs")

    // ------------------------------------------------------------------ câmeras

    fun loadCameras(): List<PtzCamera> {
        val raw = sp.getString(KEY_CAMERAS, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val out = ArrayList<PtzCamera>()
            for (i in 0 until arr.length()) out.add(cameraFromJson(arr.getJSONObject(i)))
            out
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun saveCameras(list: List<PtzCamera>) {
        val arr = JSONArray()
        for (c in list) arr.put(cameraToJson(c))
        sp.edit().putString(KEY_CAMERAS, arr.toString()).apply()
    }

    var selectedId: String
        get() = sp.getString(KEY_SELECTED, "") ?: ""
        set(v) {
            sp.edit().putString(KEY_SELECTED, v).apply()
        }

    private fun cameraToJson(c: PtzCamera): JSONObject = JSONObject()
        .put("id", c.id)
        .put("name", c.name)
        .put("host", c.host)
        .put("kind", c.linkKind.name)
        .put("port", c.port)
        .put("rtsp", c.rtspUrl)
        .put("rtspUser", c.rtspUser)
        .put("rtspPass", c.rtspPass)
        .put("rtpTcp", c.rtpTcp)
        .put("trackEnabled", c.trackEnabled)
        .put("trackKind", c.trackKind.name)
        .put("trackOn", c.trackOnHex)
        .put("trackOff", c.trackOffHex)

    private fun cameraFromJson(o: JSONObject): PtzCamera {
        val kind = try {
            LinkKind.valueOf(o.optString("kind", LinkKind.TCP_RAW.name))
        } catch (e: Exception) {
            LinkKind.TCP_RAW
        }
        val trackKind = try {
            TrackKind.valueOf(o.optString("trackKind", TrackKind.C.name))
        } catch (e: Exception) {
            TrackKind.C
        }
        return PtzCamera(
            id = o.optString("id", ""),
            name = o.optString("name", ""),
            host = o.optString("host", ""),
            linkKind = kind,
            port = o.optInt("port", kind.defaultPort),
            rtspUrl = o.optString("rtsp", ""),
            rtspUser = o.optString("rtspUser", ""),
            rtspPass = o.optString("rtspPass", ""),
            rtpTcp = o.optBoolean("rtpTcp", true),
            trackEnabled = o.optBoolean("trackEnabled", true),
            trackKind = trackKind,
            trackOnHex = o.optString("trackOn", ""),
            trackOffHex = o.optString("trackOff", ""),
        )
    }

    // ------------------------------------------------------------------ ajustes

    fun loadSettings(): AppSettings {
        val raw = sp.getString(KEY_SETTINGS, null) ?: return AppSettings()
        return try {
            val o = JSONObject(raw)
            val d = Tuning()
            val t = Tuning(
                panPct = o.optInt("panPct", d.panPct).coerceIn(10, 100),
                tiltPct = o.optInt("tiltPct", d.tiltPct).coerceIn(10, 100),
                zoomPct = o.optInt("zoomPct", d.zoomPct).coerceIn(10, 100),
                expo = o.optDouble("expo", d.expo.toDouble()).toFloat().coerceIn(1f, 3f),
                deadzone = o.optDouble("deadzone", d.deadzone.toDouble()).toFloat().coerceIn(0f, 0.3f),
                smooth = o.optDouble("smooth", d.smooth.toDouble()).toFloat().coerceIn(0f, 1f).let {
                    // a versão 1 tinha 0,5 ("Normal") como padrão; a partir da 2 o padrão é 0,8 ("Macio")
                    if (o.optInt("v", 1) < 2 && it == 0.5f) d.smooth else it
                },
                invertPan = o.optBoolean("invertPan", d.invertPan),
                invertTilt = o.optBoolean("invertTilt", d.invertTilt),
                lockH = o.optBoolean("lockH", d.lockH),
                lockV = o.optBoolean("lockV", d.lockV),
                axisSnap = o.optBoolean("axisSnap", d.axisSnap),
                presetSpeed = o.optInt("presetSpeed", d.presetSpeed).coerceIn(1, 24),
            )
            val a = AppSettings()
            AppSettings(
                tuning = t,
                presetMode = o.optInt("presetMode", a.presetMode),
                haptics = o.optBoolean("haptics", a.haptics),
                videoEnabled = o.optBoolean("videoEnabled", a.videoEnabled),
                lowLatency = o.optBoolean("lowLatency", a.lowLatency),
                bindWifi = o.optBoolean("bindWifi", a.bindWifi),
                immersive = o.optBoolean("immersive", a.immersive),
            )
        } catch (e: Exception) {
            AppSettings()
        }
    }

    fun saveSettings(s: AppSettings) {
        val t = s.tuning
        val o = JSONObject()
            .put("panPct", t.panPct)
            .put("tiltPct", t.tiltPct)
            .put("zoomPct", t.zoomPct)
            .put("expo", t.expo.toDouble())
            .put("deadzone", t.deadzone.toDouble())
            .put("smooth", t.smooth.toDouble())
            .put("v", SETTINGS_VERSION)
            .put("invertPan", t.invertPan)
            .put("invertTilt", t.invertTilt)
            .put("lockH", t.lockH)
            .put("lockV", t.lockV)
            .put("axisSnap", t.axisSnap)
            .put("presetSpeed", t.presetSpeed)
            .put("presetMode", s.presetMode)
            .put("haptics", s.haptics)
            .put("videoEnabled", s.videoEnabled)
            .put("lowLatency", s.lowLatency)
            .put("bindWifi", s.bindWifi)
            .put("immersive", s.immersive)
        sp.edit().putString(KEY_SETTINGS, o.toString()).apply()
    }

    // ------------------------------------------------------------------ predefinições

    fun loadPresets(camId: String): List<Preset> {
        val raw = sp.getString(KEY_PRESETS + camId, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val out = ArrayList<Preset>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                out.add(
                    Preset(
                        slot = o.optInt("slot", -1),
                        pan = o.optInt("pan", 0),
                        tilt = o.optInt("tilt", 0),
                        zoom = o.optInt("zoom", 0),
                        savedAt = o.optLong("at", 0L),
                    ),
                )
            }
            out.filter { it.slot >= 0 }.sortedBy { it.slot }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun savePresets(camId: String, list: List<Preset>) {
        val arr = JSONArray()
        for (p in list) {
            arr.put(
                JSONObject()
                    .put("slot", p.slot)
                    .put("pan", p.pan)
                    .put("tilt", p.tilt)
                    .put("zoom", p.zoom)
                    .put("at", p.savedAt),
            )
        }
        sp.edit().putString(KEY_PRESETS + camId, arr.toString()).apply()
    }

    // ------------------------------------------------------------------ miniaturas

    private fun thumbFile(camId: String, slot: Int) = File(thumbDir, "${camId}_$slot.jpg")

    fun saveThumb(camId: String, slot: Int, bmp: Bitmap) {
        try {
            thumbDir.mkdirs()
            FileOutputStream(thumbFile(camId, slot)).use { bmp.compress(Bitmap.CompressFormat.JPEG, 80, it) }
        } catch (e: Exception) {
            // sem miniatura: o botão mostra só o número
        }
    }

    fun loadThumb(camId: String, slot: Int): Bitmap? {
        val f = thumbFile(camId, slot)
        if (!f.exists()) return null
        return try {
            BitmapFactory.decodeFile(f.absolutePath)
        } catch (e: Exception) {
            null
        }
    }

    fun deleteThumb(camId: String, slot: Int) {
        try {
            thumbFile(camId, slot).delete()
        } catch (e: Exception) {
        }
    }

    /** Apaga tudo que é de uma câmera removida. */
    fun forgetCamera(camId: String) {
        sp.edit().remove(KEY_PRESETS + camId).apply()
        for (slot in 0 until AppSettings.PRESET_SLOTS) deleteThumb(camId, slot)
    }

    private companion object {
        const val KEY_CAMERAS = "cameras"
        const val KEY_SELECTED = "selected"
        const val KEY_SETTINGS = "settings"

        /** Versão do formato dos ajustes (2 = padrão de suavidade "Macio"). */
        const val SETTINGS_VERSION = 2
        const val KEY_PRESETS = "presets_"
    }
}
