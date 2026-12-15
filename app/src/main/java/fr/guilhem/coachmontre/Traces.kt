package fr.guilhem.coachmontre

import android.content.Context
import android.util.Xml
import androidx.health.connect.client.records.ExerciseRoute
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.InputStream
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Parcours GPS d'une sortie (points espacés d'environ 8 m). */
class Trace(val lat: DoubleArray, val lon: DoubleArray, val alt: DoubleArray?) {
    val taille: Int get() = lat.size

    /** Dénivelé positif et négatif (m), lissé pour ignorer le bruit de l'altimètre. */
    fun denivele(): Pair<Int, Int> {
        val a = alt ?: return 0 to 0
        if (a.size < 2) return 0 to 0
        var plus = 0.0; var moins = 0.0
        var ref = a[0]
        for (i in 1 until a.size) {
            val d = a[i] - ref
            if (d >= 3) { plus += d; ref = a[i] } else if (d <= -3) { moins -= d; ref = a[i] }
        }
        return plus.toInt() to moins.toInt()
    }

    fun distanceM(): Double {
        var d = 0.0
        for (i in 1 until taille) d += Traces.distance(lat[i - 1], lon[i - 1], lat[i], lon[i])
        return d
    }

    fun versJson(): JSONObject {
        val o = JSONObject()
        val a = JSONArray(); val b = JSONArray(); val c = JSONArray()
        for (i in 0 until taille) {
            a.put(Math.round(lat[i] * 1e6) / 1e6); b.put(Math.round(lon[i] * 1e6) / 1e6)
            alt?.let { c.put(Math.round(it[i] * 10) / 10.0) }
        }
        o.put("lat", a); o.put("lon", b); if (alt != null) o.put("alt", c)
        return o
    }

    companion object {
        fun depuisJson(o: JSONObject): Trace {
            val a = o.getJSONArray("lat"); val b = o.getJSONArray("lon"); val c = o.optJSONArray("alt")
            return Trace(
                DoubleArray(a.length()) { a.getDouble(it) },
                DoubleArray(b.length()) { b.getDouble(it) },
                c?.let { arr -> DoubleArray(arr.length()) { arr.getDouble(it) } }
            )
        }
    }
}

object Traces {
    /** Distance en mètres entre deux points GPS. */
    fun distance(la1: Double, lo1: Double, la2: Double, lo2: Double): Double {
        val r = 6371000.0
        val p1 = Math.toRadians(la1); val p2 = Math.toRadians(la2)
        val dp = Math.toRadians(la2 - la1); val dl = Math.toRadians(lo2 - lo1)
        val h = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
        return 2 * r * atan2(sqrt(h), sqrt(1 - h))
    }

    /** Garde un point tous les ~8 m pour alléger la trace. */
    fun reduire(points: List<Triple<Double, Double, Double?>>): Trace? {
        if (points.size < 2) return null
        val la = ArrayList<Double>(); val lo = ArrayList<Double>(); val al = ArrayList<Double>()
        var avecAlt = points.all { it.third != null }
        for ((i, p) in points.withIndex()) {
            val garder = la.isEmpty() || i == points.size - 1 || distance(la.last(), lo.last(), p.first, p.second) >= 8.0
            if (garder) { la.add(p.first); lo.add(p.second); al.add(p.third ?: 0.0) }
        }
        if (la.size < 2) avecAlt = false
        return Trace(la.toDoubleArray(), lo.toDoubleArray(), if (avecAlt) al.toDoubleArray() else null)
    }

    fun depuisRoute(r: ExerciseRoute): Trace? =
        reduire(r.route.sortedBy { it.time }.map { Triple(it.latitude, it.longitude, it.altitude?.inMeters) })

    /** Lit un fichier GPX (export Zepp, Strava…). */
    fun depuisGpx(entree: InputStream): Trace? = lireGpx(entree).first

    private fun heure(s: String): Long? = try {
        java.time.Instant.parse(s).toEpochMilli()
    } catch (e: Exception) {
        try { java.time.OffsetDateTime.parse(s).toInstant().toEpochMilli() } catch (e2: Exception) {
            try { java.time.LocalDateTime.parse(s).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli() } catch (e3: Exception) { null }
        }
    }

    /** Lit un GPX : la trace + l'heure du premier point (pour retrouver la sortie correspondante). */
    fun lireGpx(entree: InputStream): Pair<Trace?, Long?> {
        var debut: Long? = null
        var dansTime = false
        val pts = ArrayList<Triple<Double, Double, Double?>>()
        val p = Xml.newPullParser()
        p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        p.setInput(entree, null)
        var lat = 0.0; var lon = 0.0; var ele: Double? = null; var dansPoint = false; var dansEle = false
        var ev = p.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            when (ev) {
                XmlPullParser.START_TAG -> {
                    val n = p.name.substringAfter(':')
                    if (n == "trkpt" || n == "rtept") {
                        lat = p.getAttributeValue(null, "lat")?.toDoubleOrNull() ?: 0.0
                        lon = p.getAttributeValue(null, "lon")?.toDoubleOrNull() ?: 0.0
                        ele = null; dansPoint = true
                    } else if (n == "ele" && dansPoint) dansEle = true
                    else if (n == "time" && dansPoint && debut == null) dansTime = true
                }
                XmlPullParser.TEXT -> {
                    if (dansEle) ele = p.text.trim().toDoubleOrNull()
                    if (dansTime) { debut = heure(p.text.trim()); dansTime = false }
                }
                XmlPullParser.END_TAG -> {
                    val n = p.name.substringAfter(':')
                    if (n == "ele") dansEle = false
                    if (n == "time") dansTime = false
                    if ((n == "trkpt" || n == "rtept") && dansPoint) {
                        if (lat != 0.0 || lon != 0.0) pts.add(Triple(lat, lon, ele))
                        dansPoint = false
                    }
                }
            }
            ev = p.next()
        }
        return reduire(pts) to debut
    }
}

/** Parcours gardés sur le téléphone (un fichier par sortie). */
class StockTraces(ctx: Context) {
    private val dossier = File(ctx.filesDir, "traces").apply { mkdirs() }
    private fun f(id: String) = File(dossier, id.replace(Regex("[^A-Za-z0-9_-]"), "_") + ".json")

    fun existe(id: String): Boolean = f(id).exists()

    fun lire(id: String): Trace? = try {
        val fi = f(id); if (fi.exists()) Trace.depuisJson(JSONObject(fi.readText())) else null
    } catch (e: Exception) { null }

    fun ecrire(id: String, t: Trace) {
        try { f(id).writeText(t.versJson().toString()) } catch (e: Exception) { }
    }

    fun supprimer(id: String) { f(id).delete() }
    fun vider() { dossier.listFiles()?.forEach { it.delete() } }
}
