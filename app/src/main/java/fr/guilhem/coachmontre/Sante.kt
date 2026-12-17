package fr.guilhem.coachmontre

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.ActiveCaloriesBurnedRecord
import androidx.health.connect.client.records.DistanceRecord
import androidx.health.connect.client.records.ExerciseRouteResult
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.HeartRateVariabilityRmssdRecord
import androidx.health.connect.client.records.PowerRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.RestingHeartRateRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.records.TotalCaloriesBurnedRecord
import androidx.health.connect.client.records.Vo2MaxRecord
import androidx.health.connect.client.records.WeightRecord
import androidx.health.connect.client.request.AggregateGroupByPeriodRequest
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import java.time.Instant
import java.time.LocalDate
import java.time.Period
import kotlin.reflect.KClass

/** Accès en lecture à Health Connect (où Zepp écrit les données de la montre). */
class Sante(private val ctx: Context) {

    val client: HealthConnectClient by lazy { HealthConnectClient.getOrCreate(ctx) }

    fun statut(): Int = HealthConnectClient.getSdkStatus(ctx)

    val types: List<Pair<String, KClass<out Record>>> = listOf(
        "Séances" to ExerciseSessionRecord::class,
        "Fréquence cardiaque" to HeartRateRecord::class,
        "FC de repos" to RestingHeartRateRecord::class,
        "Variabilité cardiaque" to HeartRateVariabilityRmssdRecord::class,
        "Sommeil" to SleepSessionRecord::class,
        "Pas" to StepsRecord::class,
        "Distance" to DistanceRecord::class,
        "Calories totales" to TotalCaloriesBurnedRecord::class,
        "Calories actives" to ActiveCaloriesBurnedRecord::class,
        "VO2 max" to Vo2MaxRecord::class,
        "Poids" to WeightRecord::class,
        "Puissance" to PowerRecord::class
    )

    val permissionParcours: String = "android.permission.health.READ_EXERCISE_ROUTES"
    val permissions: Set<String> = types.map { HealthPermission.getReadPermission(it.second) }.toSet() + permissionParcours
    val permissionHistorique: String = "android.permission.health.READ_HEALTH_DATA_HISTORY"

    suspend fun accordees(): Set<String> = try {
        client.permissionController.getGrantedPermissions()
    } catch (e: Exception) { emptySet() }

    /** Lit toutes les pages d'un type de données. */
    private suspend fun <T : Record> lireTout(kc: KClass<T>, debut: Instant, fin: Instant, surPage: (Int) -> Unit = {}): List<T> {
        val sortie = ArrayList<T>()
        var jeton: String? = null
        var page = 0
        do {
            val rep = client.readRecords(
                ReadRecordsRequest(recordType = kc, timeRangeFilter = TimeRangeFilter.between(debut, fin), pageSize = 1000, pageToken = jeton)
            )
            sortie.addAll(rep.records)
            jeton = rep.pageToken
            page++
            surPage(page)
        } while (jeton != null)
        return sortie
    }

    private suspend fun <T : Record> lireSur(kc: KClass<T>, debut: Instant, fin: Instant, surPage: (Int) -> Unit = {}): List<T> =
        try { lireTout(kc, debut, fin, surPage) } catch (e: Exception) { emptyList() }

    /** Compte les enregistrements de chaque type sur N jours (écran Diagnostic). */
    suspend fun diagnostic(jours: Int, avancement: (String) -> Unit): List<Pair<String, Int>> {
        val fin = Instant.now(); val debut = fin.minusSeconds(jours * 86400L)
        val res = ArrayList<Pair<String, Int>>()
        types.forEachIndexed { i, (nom, kc) ->
            avancement("Type ${i + 1} sur ${types.size} : $nom…")
            @Suppress("UNCHECKED_CAST")
            val k = kc as KClass<Record>
            val n = try { lireTout(k, debut, fin).size } catch (e: Exception) { -1 }
            res.add(nom to n)
        }
        return res
    }

    /**
     * Charge toutes les données utiles sur la période.
     * avancement(message, étape, total) est appelé à chaque étape pour afficher où on en est.
     */
    /** Parcours GPS d'une séance. second = true si Health Connect demande un accord pour cette séance. */
    suspend fun parcours(id: String): Pair<Trace?, Boolean> = try {
        val r = client.readRecord(ExerciseSessionRecord::class, id).record.exerciseRouteResult
        when (r) {
            is ExerciseRouteResult.Data -> Traces.depuisRoute(r.exerciseRoute) to false
            is ExerciseRouteResult.ConsentRequired -> null to true
            else -> null to false
        }
    } catch (e: Exception) { null to false }

    suspend fun charger(jours: Int, cache: Cache, traces: StockTraces, avancement: (String, Int, Int) -> Unit): Donnees {
        val fin = Instant.now()
        val debut = fin.minusSeconds(jours * 86400L)
        val ancien = cache.lire()

        avancement("Lecture des séances…", 0, 0)
        val sessions = lireSur(ExerciseSessionRecord::class, debut, fin) { p -> avancement("Lecture des séances : page $p…", 0, 0) }
            .sortedByDescending { it.startTime }

        val seances = ArrayList<Seance>()
        sessions.forEachIndexed { i, s ->
            val id = s.metadata.id
            val lm = s.metadata.lastModifiedTime.toEpochMilli()
            val dejaVu = ancien[id]
            if (dejaVu != null && dejaVu.lastMod == lm && dejaVu.puissanceW > -2.0) {
                avancement("Séance ${i + 1} sur ${sessions.size} : déjà analysée", i + 1, sessions.size)
                seances.add(dejaVu)
            } else {
                avancement("Séance ${i + 1} sur ${sessions.size} : analyse du cardio…", i + 1, sessions.size)
                seances.add(analyser(s))
            }
        }
        cache.ecrire(seances)

        // Parcours GPS des sorties course (seulement ceux pas encore gardés)
        val aLire = seances.filter { it.categorie == Cat.COURSE && !traces.existe(it.id) }
        val aConsentir = HashSet<String>()
        aLire.forEachIndexed { i, s ->
            avancement("Parcours ${i + 1} sur ${aLire.size} : lecture du GPS…", i + 1, aLire.size)
            val (t, consentement) = parcours(s.id)
            if (t != null) traces.ecrire(s.id, t)
            if (consentement) aConsentir.add(s.id)
        }

        avancement("FC de repos…", 0, 0)
        val repos = lireSur(RestingHeartRateRecord::class, debut, fin).map { Mesure(it.time.toEpochMilli(), it.beatsPerMinute.toDouble()) }

        avancement("Variabilité cardiaque…", 0, 0)
        val vfc = lireSur(HeartRateVariabilityRmssdRecord::class, debut, fin).map { Mesure(it.time.toEpochMilli(), it.heartRateVariabilityMillis) }

        avancement("Sommeil…", 0, 0)
        val nuits = lireSur(SleepSessionRecord::class, debut, fin).map { n ->
            var prof = 0; var leger = 0; var para = 0; var eveil = 0
            n.stages.forEach { st ->
                val d = ((st.endTime.toEpochMilli() - st.startTime.toEpochMilli()) / 1000).toInt()
                when (st.stage) {
                    SleepSessionRecord.STAGE_TYPE_DEEP -> prof += d
                    SleepSessionRecord.STAGE_TYPE_LIGHT, SleepSessionRecord.STAGE_TYPE_SLEEPING -> leger += d
                    SleepSessionRecord.STAGE_TYPE_REM -> para += d
                    SleepSessionRecord.STAGE_TYPE_AWAKE, SleepSessionRecord.STAGE_TYPE_AWAKE_IN_BED,
                    SleepSessionRecord.STAGE_TYPE_OUT_OF_BED -> eveil += d
                    else -> {}
                }
            }
            Nuit(n.startTime.toEpochMilli(), n.endTime.toEpochMilli(), prof, leger, para, eveil)
        }.sortedBy { it.fin }

        avancement("Pas et calories par jour…", 0, 0)
        val joursListe = ArrayList<Jour>()
        try {
            val deb = LocalDate.now().minusDays(13).atStartOfDay()
            val fn = LocalDate.now().plusDays(1).atStartOfDay()
            val groupes = client.aggregateGroupByPeriod(
                AggregateGroupByPeriodRequest(
                    metrics = setOf(StepsRecord.COUNT_TOTAL, TotalCaloriesBurnedRecord.ENERGY_TOTAL),
                    timeRangeFilter = TimeRangeFilter.between(deb, fn),
                    timeRangeSlicer = Period.ofDays(1)
                )
            )
            groupes.forEach { g ->
                joursListe.add(
                    Jour(
                        g.startTime.toLocalDate(),
                        g.result[StepsRecord.COUNT_TOTAL] ?: 0L,
                        g.result[TotalCaloriesBurnedRecord.ENERGY_TOTAL]?.inKilocalories ?: 0.0
                    )
                )
            }
        } catch (e: Exception) { }

        avancement("VO2 max…", 0, 0)
        val vo2 = lireSur(Vo2MaxRecord::class, debut, fin).map { Mesure(it.time.toEpochMilli(), it.vo2MillilitersPerMinuteKilogram) }

        avancement("Poids…", 0, 0)
        val poids = lireSur(WeightRecord::class, fin.minusSeconds(730 * 86400L), fin).map { Mesure(it.time.toEpochMilli(), it.weight.inKilograms) }

        avancement("Terminé", 1, 1)
        return Donnees(seances, repos.sortedBy { it.temps }, vfc.sortedBy { it.temps }, nuits, joursListe, vo2.sortedBy { it.temps }, System.currentTimeMillis(), poids.sortedBy { it.temps }, aConsentir)
    }

    /** Lit le cardio et les totaux d'une séance, puis réduit la courbe à un point toutes les 5 s. */
    private suspend fun analyser(s: ExerciseSessionRecord): Seance {
        val debut = s.startTime
        val fin = s.endTime
        val echantillons = lireSur(HeartRateRecord::class, debut, fin)
            .flatMap { it.samples }
            .filter { !it.time.isBefore(debut) && !it.time.isAfter(fin) && it.beatsPerMinute in 30L..240L }
            .sortedBy { it.time }

        val t = ArrayList<Int>(); val fc = ArrayList<Int>()
        var dernierSeau = -1
        for (e in echantillons) {
            val sec = ((e.time.toEpochMilli() - debut.toEpochMilli()) / 1000).toInt()
            val seau = sec / 5
            if (seau != dernierSeau) {
                t.add(sec); fc.add(e.beatsPerMinute.toInt()); dernierSeau = seau
            }
        }

        var dist = 0.0; var kcal = 0.0; var pas = 0L
        try {
            val r = client.aggregate(
                AggregateRequest(
                    metrics = setOf(DistanceRecord.DISTANCE_TOTAL, TotalCaloriesBurnedRecord.ENERGY_TOTAL, StepsRecord.COUNT_TOTAL),
                    timeRangeFilter = TimeRangeFilter.between(debut, fin)
                )
            )
            dist = r[DistanceRecord.DISTANCE_TOTAL]?.inMeters ?: 0.0
            kcal = r[TotalCaloriesBurnedRecord.ENERGY_TOTAL]?.inKilocalories ?: 0.0
            pas = r[StepsRecord.COUNT_TOTAL] ?: 0L
        } catch (e: Exception) { }
        var puissance = -1.0
        try {
            val r = client.aggregate(AggregateRequest(metrics = setOf(PowerRecord.POWER_AVG), timeRangeFilter = TimeRangeFilter.between(debut, fin)))
            puissance = r[PowerRecord.POWER_AVG]?.inWatts ?: -1.0
        } catch (e: Exception) { }

        return Seance(
            s.metadata.id, s.metadata.lastModifiedTime.toEpochMilli(), s.exerciseType, s.title ?: "",
            debut.toEpochMilli(), fin.toEpochMilli(), dist, kcal, pas,
            t.toIntArray(), fc.toIntArray(), s.metadata.dataOrigin.packageName, puissance
        )
    }
}
