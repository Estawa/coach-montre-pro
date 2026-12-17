package fr.guilhem.coachmontre

import android.content.Context
import android.content.SharedPreferences
import androidx.health.connect.client.records.ExerciseSessionRecord
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

enum class Cat { COURSE, MUSCU, AUTRE }

/** Une séance lue dans Health Connect, avec sa courbe cardio (secondes depuis le début, bpm). */
class Seance(
    val id: String,
    val lastMod: Long,
    val type: Int,
    val titre: String,
    val debut: Long,
    val fin: Long,
    val distanceM: Double,
    val kcal: Double,
    val pas: Long,
    val t: IntArray,
    val fc: IntArray,
    val origine: String,
    /** Puissance moyenne en watts ; -1 = pas de donnée, -2 = pas encore lue (anciennes versions). */
    val puissanceW: Double = -1.0
) {
    val dureeS: Int get() = ((fin - debut) / 1000).toInt().coerceAtLeast(0)
    val categorie: Cat get() = Types.categorie(type)
    val nom: String get() = if (titre.isNotBlank()) titre else Types.nom(type)
    val jour: LocalDate get() = Instant.ofEpochMilli(debut).atZone(ZoneId.systemDefault()).toLocalDate()

    /** Allure en secondes par km (0 si pas de distance). */
    val allureSkm: Int get() = if (distanceM > 200) (dureeS / (distanceM / 1000.0)).roundToInt() else 0

    fun versJson(): JSONObject {
        val o = JSONObject()
        o.put("id", id); o.put("lm", lastMod); o.put("ty", type); o.put("ti", titre)
        o.put("d", debut); o.put("f", fin); o.put("dist", distanceM); o.put("kc", kcal); o.put("pas", pas)
        o.put("or", origine); o.put("pw", puissanceW)
        val a = JSONArray(); t.forEach { a.put(it) }; o.put("t", a)
        val b = JSONArray(); fc.forEach { b.put(it) }; o.put("fc", b)
        return o
    }

    companion object {
        fun depuisJson(o: JSONObject): Seance {
            val a = o.getJSONArray("t"); val b = o.getJSONArray("fc")
            return Seance(
                o.getString("id"), o.getLong("lm"), o.getInt("ty"), o.optString("ti", ""),
                o.getLong("d"), o.getLong("f"), o.optDouble("dist", 0.0), o.optDouble("kc", 0.0),
                o.optLong("pas", 0), IntArray(a.length()) { a.getInt(it) }, IntArray(b.length()) { b.getInt(it) },
                o.optString("or", ""), o.optDouble("pw", -2.0)
            )
        }
    }
}

class Nuit(val debut: Long, val fin: Long, val profondS: Int, val legerS: Int, val paradoxalS: Int, val eveilS: Int) {
    /** Temps de sommeil réel (sans les éveils). */
    val sommeilS: Int
        get() {
            val stades = profondS + legerS + paradoxalS
            val total = ((fin - debut) / 1000).toInt()
            return if (stades > 0) stades else (total - eveilS).coerceAtLeast(0)
        }
    val jour: LocalDate get() = Instant.ofEpochMilli(fin).atZone(ZoneId.systemDefault()).toLocalDate()
}

class Mesure(val temps: Long, val valeur: Double) {
    val jour: LocalDate get() = Instant.ofEpochMilli(temps).atZone(ZoneId.systemDefault()).toLocalDate()
}

class Jour(val date: LocalDate, val pas: Long, val kcal: Double)

/** Tout ce qui a été lu dans Health Connect. */
class Donnees(
    val seances: List<Seance>,
    val repos: List<Mesure>,
    val vfc: List<Mesure>,
    val nuits: List<Nuit>,
    val jours: List<Jour>,
    val vo2: List<Mesure>,
    val lueA: Long,
    val poidsHc: List<Mesure> = emptyList(),
    val parcoursAAutoriser: Set<String> = emptySet()
)

object Types {
    fun categorie(type: Int): Cat = when (type) {
        ExerciseSessionRecord.EXERCISE_TYPE_RUNNING,
        ExerciseSessionRecord.EXERCISE_TYPE_RUNNING_TREADMILL -> Cat.COURSE
        ExerciseSessionRecord.EXERCISE_TYPE_STRENGTH_TRAINING,
        ExerciseSessionRecord.EXERCISE_TYPE_WEIGHTLIFTING,
        ExerciseSessionRecord.EXERCISE_TYPE_CALISTHENICS,
        ExerciseSessionRecord.EXERCISE_TYPE_HIGH_INTENSITY_INTERVAL_TRAINING -> Cat.MUSCU
        else -> Cat.AUTRE
    }

    fun nom(type: Int): String = when (type) {
        ExerciseSessionRecord.EXERCISE_TYPE_RUNNING -> "Course"
        ExerciseSessionRecord.EXERCISE_TYPE_RUNNING_TREADMILL -> "Course sur tapis"
        ExerciseSessionRecord.EXERCISE_TYPE_STRENGTH_TRAINING -> "Renforcement"
        ExerciseSessionRecord.EXERCISE_TYPE_WEIGHTLIFTING -> "Musculation"
        ExerciseSessionRecord.EXERCISE_TYPE_CALISTHENICS -> "Poids du corps"
        ExerciseSessionRecord.EXERCISE_TYPE_HIGH_INTENSITY_INTERVAL_TRAINING -> "HIIT"
        ExerciseSessionRecord.EXERCISE_TYPE_WALKING -> "Marche"
        ExerciseSessionRecord.EXERCISE_TYPE_HIKING -> "Randonnée"
        ExerciseSessionRecord.EXERCISE_TYPE_BIKING -> "Vélo"
        ExerciseSessionRecord.EXERCISE_TYPE_BIKING_STATIONARY -> "Vélo d'appartement"
        ExerciseSessionRecord.EXERCISE_TYPE_SWIMMING_POOL -> "Natation"
        ExerciseSessionRecord.EXERCISE_TYPE_SWIMMING_OPEN_WATER -> "Nage en eau libre"
        ExerciseSessionRecord.EXERCISE_TYPE_MARTIAL_ARTS -> "Arts martiaux"
        ExerciseSessionRecord.EXERCISE_TYPE_YOGA -> "Yoga"
        ExerciseSessionRecord.EXERCISE_TYPE_STRETCHING -> "Étirements"
        ExerciseSessionRecord.EXERCISE_TYPE_ELLIPTICAL -> "Elliptique"
        ExerciseSessionRecord.EXERCISE_TYPE_ROWING_MACHINE -> "Rameur"
        else -> "Activité"
    }
}

object Format {
    private val fr = Locale.FRANCE
    private val fJour = DateTimeFormatter.ofPattern("EEE d MMM", fr)
    private val fJourHeure = DateTimeFormatter.ofPattern("EEE d MMM 'à' HH'h'mm", fr)
    private val fHeure = DateTimeFormatter.ofPattern("HH'h'mm", fr)
    private val fCourt = DateTimeFormatter.ofPattern("dd/MM", fr)

    fun duree(s: Int): String {
        if (s <= 0) return "0 min"
        val h = s / 3600; val m = (s % 3600) / 60
        return if (h > 0) "${h} h ${"%02d".format(m)}" else if (m > 0) "$m min" else "$s s"
    }

    fun chrono(s: Int): String {
        val h = s / 3600; val m = (s % 3600) / 60; val sec = s % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
    }

    fun km(m: Double): String = if (m <= 0) "—" else String.format(fr, "%.2f km", m / 1000.0)
    fun allure(skm: Int): String = if (skm <= 0) "—" else "%d'%02d\"/km".format(skm / 60, skm % 60)
    fun jour(ms: Long): String = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(fJour).replaceFirstChar { it.uppercase() }
    fun jourHeure(ms: Long): String = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(fJourHeure).replaceFirstChar { it.uppercase() }
    fun heure(ms: Long): String = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(fHeure)
    fun court(d: LocalDate): String = d.format(fCourt)
    fun dateCourte(d: LocalDate): String = d.format(fJour).replaceFirstChar { it.uppercase() }
    fun nombre(v: Double, dec: Int = 1): String = String.format(fr, "%.${dec}f", v)
    fun pct(v: Double): String = (if (v >= 0) "+" else "") + (v * 100).roundToInt() + " %"
}

/** Réglages de l'utilisateur. */
class Reglages(ctx: Context) {
    val p: SharedPreferences = ctx.getSharedPreferences("reglages", Context.MODE_PRIVATE)
    var anneeNaissance: Int
        get() = p.getInt("annee", 1976)
        set(v) = p.edit().putInt("annee", v).apply()
    var fcMaxPerso: Int
        get() = p.getInt("fcmax", 0)
        set(v) = p.edit().putInt("fcmax", v).apply()
    var fcReposPerso: Int
        get() = p.getInt("fcrepos", 0)
        set(v) = p.edit().putInt("fcrepos", v).apply()
    var methodeReserve: Boolean
        get() = p.getBoolean("reserve", true)
        set(v) = p.edit().putBoolean("reserve", v).apply()
    var tailleCm: Int
        get() = p.getInt("taille", 0)
        set(v) = p.edit().putInt("taille", v).apply()
    var objectifPoids: Double
        get() = p.getFloat("objpoids", 0f).toDouble()
        set(v) = p.edit().putFloat("objpoids", v.toFloat()).apply()
    /** Défi en cours : sortie à battre et date de lancement du défi. */
    var defiId: String
        get() = p.getString("defi", "") ?: ""
        set(v) = p.edit().putString("defi", v).apply()
    var defiDepuis: Long
        get() = p.getLong("defidepuis", 0L)
        set(v) = p.edit().putLong("defidepuis", v).apply()
    var periodeJours: Int
        get() = p.getInt("periode", 90)
        set(v) = p.edit().putInt("periode", v).apply()

    fun note(id: String): String = p.getString("note_$id", "") ?: ""
    fun setNote(id: String, s: String) = p.edit().putString("note_$id", s).apply()

    val age: Int get() = LocalDate.now().year - anneeNaissance

    /** FC max estimée (formule de Tanaka) si l'utilisateur n'en a pas saisi. */
    val fcMaxEstimee: Int get() = (208 - 0.7 * age).roundToInt()
}

/** Zones cardio. bornes[i] = FC basse de la zone i+1. */
class Zones(val fcMax: Int, val fcRepos: Int, val reserve: Boolean) {
    val pcts = doubleArrayOf(0.5, 0.6, 0.7, 0.8, 0.9)
    val bornes: IntArray = IntArray(5) { i ->
        if (reserve) (fcRepos + (fcMax - fcRepos) * pcts[i]).roundToInt() else (fcMax * pcts[i]).roundToInt()
    }

    fun zone(fc: Int): Int {
        var z = 0
        for (i in 0 until 5) if (fc >= bornes[i]) z = i + 1
        return z
    }

    fun libelle(z: Int): String = when (z) {
        1 -> "Z1 Récupération"; 2 -> "Z2 Endurance"; 3 -> "Z3 Tempo"; 4 -> "Z4 Seuil"; 5 -> "Z5 VMA"
        else -> "Sous Z1"
    }

    fun plage(z: Int): String = if (z in 1..4) "${bornes[z - 1]}–${bornes[z] - 1}" else if (z == 5) "${bornes[4]}–$fcMax" else "< ${bornes[0]}"

    companion object {
        fun de(r: Reglages, d: Donnees?): Zones {
            val max = if (r.fcMaxPerso > 0) r.fcMaxPerso else r.fcMaxEstimee
            val repos = if (r.fcReposPerso > 0) r.fcReposPerso else (d?.let { Calculs.fcReposReference(it) } ?: 0).let { if (it > 0) it else 60 }
            return Zones(max, repos, r.methodeReserve)
        }
    }
}

class Stats(val fcMoy: Int, val fcMax: Int, val fcMin: Int, val zonesS: IntArray, val trimp: Double)

object Calculs {
    /** Temps passé dans chaque zone, FC moyenne et charge TRIMP (méthode d'Edwards). */
    fun stats(s: Seance, z: Zones): Stats {
        val zs = IntArray(6)
        if (s.fc.isEmpty()) return Stats(0, 0, 0, zs, 0.0)
        var somme = 0.0; var duree = 0.0; var mx = 0; var mn = 999; var trimp = 0.0
        for (i in s.fc.indices) {
            val f = s.fc[i]
            mx = max(mx, f); if (f < mn) mn = f
            val dt = if (i + 1 < s.t.size) (s.t[i + 1] - s.t[i]).coerceIn(0, 30) else 5
            if (dt == 0) continue
            val zn = z.zone(f)
            zs[zn] += dt
            somme += f * dt.toDouble(); duree += dt
            trimp += dt / 60.0 * zn
        }
        val moy = if (duree > 0) (somme / duree).roundToInt() else s.fc.average().roundToInt()
        return Stats(moy, mx, if (mn == 999) 0 else mn, zs, trimp)
    }

    /** FC de repos de référence : médiane des 14 derniers jours. */
    fun fcReposReference(d: Donnees): Int {
        val lim = System.currentTimeMillis() - 14L * 86400000
        val v = d.repos.filter { it.temps >= lim }.map { it.valeur }.sorted()
        return if (v.isEmpty()) 0 else v[v.size / 2].roundToInt()
    }

    fun mediane(v: List<Double>): Double {
        if (v.isEmpty()) return 0.0
        val s = v.sorted(); return s[s.size / 2]
    }

    /** Une valeur par jour (moyenne des mesures du jour). */
    fun parJour(m: List<Mesure>): Map<LocalDate, Double> =
        m.groupBy { it.jour }.mapValues { e -> e.value.map { it.valeur }.average() }

    /** Charge (TRIMP) par jour. */
    fun chargeParJour(d: Donnees, z: Zones): Map<LocalDate, Double> {
        val m = HashMap<LocalDate, Double>()
        d.seances.forEach { s -> m[s.jour] = (m[s.jour] ?: 0.0) + stats(s, z).trimp }
        return m
    }

    class Charge(val aigue: Double, val chronique: Double, val historiqueSuffisant: Boolean) {
        /** Ratio charge aiguë / chronique (7 j / moyenne hebdo sur 28 j). 0 si pas assez d'historique. */
        val ratio: Double get() = if (chronique > 0 && historiqueSuffisant) aigue / chronique else 0.0
    }

    fun charge(d: Donnees, z: Zones): Charge {
        val pj = chargeParJour(d, z)
        val auj = LocalDate.now()
        var a = 0.0; var c = 0.0
        for (i in 0 until 28) {
            val v = pj[auj.minusDays(i.toLong())] ?: 0.0
            if (i < 7) a += v
            c += v
        }
        // Il faut des séances sur au moins 3 semaines pour que la comparaison ait un sens
        val premiere = d.seances.minOfOrNull { it.jour }
        val assez = premiere != null && !premiere.isAfter(auj.minusDays(20))
        return Charge(a, c / 4.0, assez)
    }

    class Forme(val score: Int, val verdict: String, val conseil: String, val couleur: Int, val details: List<String>)

    /** Bilan de forme du jour : FC repos, VFC, sommeil, charge. */
    fun forme(d: Donnees, z: Zones): Forme {
        var score = 100
        val det = ArrayList<String>()
        val auj = LocalDate.now()

        val reposJ = parJour(d.repos)
        val reposAuj = reposJ[auj] ?: reposJ[auj.minusDays(1)]
        val baseRepos = mediane(reposJ.filterKeys { it.isBefore(auj) && it.isAfter(auj.minusDays(15)) }.values.toList())
        if (reposAuj != null && baseRepos > 0) {
            val ecart = reposAuj - baseRepos
            when {
                ecart >= 7 -> { score -= 35; det.add("FC de repos nettement haute (+${ecart.roundToInt()} bpm) : fatigue, stress ou début de maladie possibles.") }
                ecart >= 4 -> { score -= 20; det.add("FC de repos un peu haute (+${ecart.roundToInt()} bpm).") }
                ecart <= -3 -> det.add("FC de repos basse (${ecart.roundToInt()} bpm) : bonne récupération.")
                else -> det.add("FC de repos normale (${reposAuj.roundToInt()} bpm).")
            }
        } else if (reposAuj != null) det.add("FC de repos : ${reposAuj.roundToInt()} bpm (pas encore assez d'historique pour comparer).")

        val vfcJ = parJour(d.vfc)
        val vfcAuj = vfcJ[auj] ?: vfcJ[auj.minusDays(1)]
        val baseVfc = mediane(vfcJ.filterKeys { it.isBefore(auj) && it.isAfter(auj.minusDays(15)) }.values.toList())
        if (vfcAuj != null && baseVfc > 0) {
            val r = vfcAuj / baseVfc
            when {
                r < 0.80 -> { score -= 25; det.add("Variabilité cardiaque basse (${Format.pct(r - 1)}) : organisme sous tension.") }
                r < 0.90 -> { score -= 10; det.add("Variabilité cardiaque un peu basse (${Format.pct(r - 1)}).") }
                else -> det.add("Variabilité cardiaque normale.")
            }
        }

        val nuit = d.nuits.filter { it.jour == auj }.maxByOrNull { it.sommeilS }
        if (nuit != null) {
            val h = nuit.sommeilS / 3600.0
            when {
                h < 5.5 -> { score -= 25; det.add("Nuit courte (${Format.duree(nuit.sommeilS)}).") }
                h < 6.5 -> { score -= 12; det.add("Nuit un peu courte (${Format.duree(nuit.sommeilS)}).") }
                else -> det.add("Bonne durée de sommeil (${Format.duree(nuit.sommeilS)}).")
            }
        } else det.add("Pas de nuit enregistrée cette nuit.")

        val ch = charge(d, z)
        if (ch.ratio > 0) {
            when {
                ch.ratio > 1.5 -> { score -= 20; det.add("Charge de la semaine très au-dessus de ton habitude (×${Format.nombre(ch.ratio)}).") }
                ch.ratio > 1.3 -> { score -= 10; det.add("Charge de la semaine en forte hausse (×${Format.nombre(ch.ratio)}).") }
            }
        }
        val hier = d.seances.filter { it.jour == auj.minusDays(1) }.sumOf { stats(it, z).trimp }
        if (hier > 150) { score -= 10; det.add("Grosse séance hier.") }

        score = score.coerceIn(0, 100)
        return when {
            score >= 75 -> Forme(score, "Feu vert", "Tu peux faire une séance de qualité (fractionné, seuil, muscu lourde).", Couleurs.VERT, det)
            score >= 50 -> Forme(score, "Séance modérée", "Privilégie l'endurance tranquille (zone 2) ou une muscu légère.", Couleurs.ORANGE, det)
            else -> Forme(score, "Récupération", "Repos, marche ou récupération active très douce aujourd'hui.", Couleurs.ROUGE, det)
        }
    }

    fun interpretationCharge(r: Double): Pair<String, Int> = when {
        r <= 0.0 -> "Pas encore assez d'historique (3 semaines de séances nécessaires)" to Couleurs.SOUS
        r < 0.8 -> "Charge basse : reprise ou semaine légère" to Couleurs.BLEU
        r <= 1.3 -> "Zone idéale : progression sans excès" to Couleurs.VERT
        r <= 1.5 -> "Attention : hausse rapide de la charge" to Couleurs.ORANGE
        else -> "Risque de blessure élevé : lève le pied" to Couleurs.ROUGE
    }
}

/** Cache local des séances déjà analysées (évite de relire le cardio à chaque ouverture). */
class Cache(ctx: Context) {
    private val f = File(ctx.filesDir, "seances.json")

    fun lire(): MutableMap<String, Seance> {
        val m = HashMap<String, Seance>()
        try {
            if (f.exists()) {
                val a = JSONArray(f.readText())
                for (i in 0 until a.length()) {
                    val s = Seance.depuisJson(a.getJSONObject(i)); m[s.id] = s
                }
            }
        } catch (e: Exception) { }
        return m
    }

    fun ecrire(l: Collection<Seance>) {
        try {
            val a = JSONArray(); l.forEach { a.put(it.versJson()) }
            f.writeText(a.toString())
        } catch (e: Exception) { }
    }

    fun vider() { f.delete() }
}


/** Pesées saisies à la main dans l'appli (gardées sur le téléphone). */
class Pesees(ctx: Context) {
    private val p: SharedPreferences = ctx.getSharedPreferences("poids", Context.MODE_PRIVATE)

    fun liste(): List<Mesure> {
        val l = ArrayList<Mesure>()
        try {
            val a = JSONArray(p.getString("liste", "[]"))
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i); l.add(Mesure(o.getLong("t"), o.getDouble("kg")))
            }
        } catch (e: Exception) { }
        return l.sortedBy { it.temps }
    }

    private fun ecrire(l: List<Mesure>) {
        val a = JSONArray()
        l.sortedBy { it.temps }.forEach { m -> val o = JSONObject(); o.put("t", m.temps); o.put("kg", m.valeur); a.put(o) }
        p.edit().putString("liste", a.toString()).apply()
    }

    /** Ajoute une pesée ; une seule pesée par jour (la nouvelle remplace celle du même jour). */
    fun ajouter(temps: Long, kg: Double) {
        val j = Instant.ofEpochMilli(temps).atZone(ZoneId.systemDefault()).toLocalDate()
        ecrire(liste().filter { it.jour != j } + Mesure(temps, kg))
    }

    fun supprimer(temps: Long) = ecrire(liste().filter { it.temps != temps })
}
