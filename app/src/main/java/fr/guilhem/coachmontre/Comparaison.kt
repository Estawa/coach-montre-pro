package fr.guilhem.coachmontre

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Un paramètre comparable d'une sortie.
 * mieux = true si une valeur plus haute est meilleure, false si plus basse, null si neutre.
 */
class Metrique(
    val nom: String,
    val court: String,
    val mieux: Boolean?,
    val format: (Double) -> String,
    val valeur: (Seance, Stats, Trace?) -> Double?
)

object Comparaison {

    val metriques: List<Metrique> = listOf(
        Metrique("Distance", "Distance", null, { Format.nombre(it, 2) + " km" }) { s, _, t ->
            val m = if (s.distanceM > 200) s.distanceM else t?.distanceM() ?: 0.0
            if (m > 200) m / 1000 else null
        },
        Metrique("Durée", "Durée", null, { Format.duree((it * 60).roundToInt()) }) { s, _, _ -> s.dureeS / 60.0 },
        Metrique("Allure", "Allure", false, { Format.allure(it.roundToInt()) }) { s, _, _ -> if (s.allureSkm > 0) s.allureSkm.toDouble() else null },
        Metrique("Vitesse", "Vitesse", true, { Format.nombre(it) + " km/h" }) { s, _, _ ->
            if (s.distanceM > 200 && s.dureeS > 0) s.distanceM / s.dureeS * 3.6 else null
        },
        Metrique("FC moyenne", "FC moy", null, { "${it.roundToInt()} bpm" }) { _, st, _ -> if (st.fcMoy > 0) st.fcMoy.toDouble() else null },
        Metrique("FC max", "FC max", null, { "${it.roundToInt()} bpm" }) { _, st, _ -> if (st.fcMax > 0) st.fcMax.toDouble() else null },
        Metrique("Efficacité cardio", "Efficacité", true, { Format.nombre(it) }) { s, st, _ ->
            if (s.distanceM > 1000 && st.fcMoy > 0 && s.dureeS > 0) (s.distanceM / (s.dureeS / 60.0)) / st.fcMoy * 100 else null
        },
        Metrique("Puissance moyenne", "Puissance", true, { "${it.roundToInt()} W" }) { s, _, _ -> if (s.puissanceW > 0) s.puissanceW else null },
        Metrique("Charge", "Charge", null, { "${it.roundToInt()}" }) { _, st, _ -> if (st.trimp > 0) st.trimp else null },
        Metrique("Dénivelé +", "D+", null, { "${it.roundToInt()} m" }) { _, _, t -> t?.takeIf { it.alt != null }?.denivele()?.first?.toDouble() },
        Metrique("Temps en zones faciles", "Facile", null, { "${it.roundToInt()} %" }) { _, st, _ ->
            val tot = st.zonesS.sum(); if (tot > 0) (st.zonesS[1] + st.zonesS[2]) * 100.0 / tot else null
        },
        Metrique("Calories", "kcal", null, { "${it.roundToInt()} kcal" }) { s, _, _ -> if (s.kcal > 0) s.kcal else null }
    )

    /** Axes du diagramme en étoile (plus c'est loin du centre, plus c'est « grand »). */
    val axesEtoile = listOf("Distance", "Durée", "Vitesse", "Efficacité cardio", "Dénivelé +", "Charge", "Temps en zones faciles")

    fun metrique(nom: String): Metrique = metriques.first { it.nom == nom }

    /**
     * Sens « mieux » selon le contexte. Sur le même parcours, moins de temps = mieux.
     * Sur des sorties différentes, durée et distance dépendent de l'objectif du jour : neutres.
     */
    fun sens(m: Metrique, memeParcours: Boolean): Boolean? =
        if (memeParcours && m.nom == "Durée") false else m.mieux

    /** Régression linéaire : pente par jour et valeur de départ. */
    fun tendance(xs: List<Double>, ys: List<Double>): Pair<Double, Double>? {
        if (xs.size < 3) return null
        val mx = xs.average(); val my = ys.average()
        var num = 0.0; var den = 0.0
        for (i in xs.indices) { num += (xs[i] - mx) * (ys[i] - my); den += (xs[i] - mx) * (xs[i] - mx) }
        if (den == 0.0) return null
        val pente = num / den
        return pente to (my - pente * mx)
    }
}

/** Diagramme en étoile (radar). Chaque série : valeurs entre 0 et 1 pour chaque axe. */
class Etoile(ctx: Context, val axes: List<String>, val series: List<Pair<DoubleArray, Int>>) : View(ctx) {
    private val pGrille = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Couleurs.CARTE2; strokeWidth = ctx.dpf(1f) }
    private val pTexte = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Couleurs.SOUS; textSize = ctx.dpf(11f); textAlign = Paint.Align.CENTER }
    private val pRemplir = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val pContour = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = ctx.dpf(2.5f); strokeJoin = Paint.Join.ROUND }

    init {
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ctx.dp(290))
    }

    override fun onDraw(c: Canvas) {
        val n = axes.size
        if (n < 3) return
        val cx = width / 2f; val cy = height / 2f
        val r = min(width, height) / 2f - context.dpf(38f)
        fun angle(i: Int) = -Math.PI / 2 + 2 * Math.PI * i / n
        fun px(i: Int, v: Double) = (cx + cos(angle(i)) * r * v).toFloat()
        fun py(i: Int, v: Double) = (cy + sin(angle(i)) * r * v).toFloat()

        for (niveau in 1..4) {
            val v = niveau / 4.0
            val p = Path()
            for (i in 0 until n) { if (i == 0) p.moveTo(px(i, v), py(i, v)) else p.lineTo(px(i, v), py(i, v)) }
            p.close(); c.drawPath(p, pGrille)
        }
        for (i in 0 until n) {
            c.drawLine(cx, cy, px(i, 1.0), py(i, 1.0), pGrille)
            val lx = (cx + cos(angle(i)) * (r + context.dpf(20f))).toFloat()
            val ly = (cy + sin(angle(i)) * (r + context.dpf(20f))).toFloat() + context.dpf(4f)
            c.drawText(axes[i], lx, ly, pTexte)
        }
        series.forEach { (vals, couleur) ->
            val p = Path()
            for (i in 0 until n) {
                val v = vals.getOrElse(i) { 0.0 }.coerceIn(0.0, 1.0)
                if (i == 0) p.moveTo(px(i, v), py(i, v)) else p.lineTo(px(i, v), py(i, v))
            }
            p.close()
            pRemplir.color = (couleur and 0x00FFFFFF) or 0x40000000
            c.drawPath(p, pRemplir)
            pContour.color = couleur
            c.drawPath(p, pContour)
        }
    }
}

/** Petite légende colorée. */
fun legende(ctx: Context, vararg items: Pair<String, Int>): LinearLayout {
    val l = LinearLayout(ctx)
    l.orientation = LinearLayout.VERTICAL
    items.forEach { (t, col) ->
        val r = LinearLayout(ctx)
        r.orientation = LinearLayout.HORIZONTAL
        r.gravity = android.view.Gravity.CENTER_VERTICAL
        val carre = View(ctx)
        carre.background = fond(col, ctx.dpf(3f))
        val lp = LinearLayout.LayoutParams(ctx.dp(12), ctx.dp(12)); lp.rightMargin = ctx.dp(8)
        carre.layoutParams = lp
        r.addView(carre)
        r.addView(texte(ctx, t, 13f, Couleurs.TEXTE))
        r.setPadding(0, ctx.dp(2), 0, ctx.dp(2))
        l.addView(r)
    }
    return l
}

/** Valeurs normalisées (0–1) pour l'étoile : chaque axe divisé par le maximum observé. */
fun valeursEtoile(seances: List<Seance>, z: Zones, traces: StockTraces, cibles: List<List<Seance>>): List<DoubleArray> {
    val axes = Comparaison.axesEtoile.map { Comparaison.metrique(it) }
    val stats = seances.associate { it.id to Calculs.stats(it, z) }
    val tr = seances.associate { it.id to traces.lire(it.id) }
    val maxi = axes.map { m -> seances.mapNotNull { s -> m.valeur(s, stats[s.id]!!, tr[s.id]) }.maxOrNull() ?: 0.0 }
    return cibles.map { groupe ->
        DoubleArray(axes.size) { i ->
            val v = groupe.mapNotNull { s -> axes[i].valeur(s, stats[s.id] ?: Calculs.stats(s, z), tr[s.id] ?: traces.lire(s.id)) }
            if (v.isEmpty() || maxi[i] <= 0) 0.0 else max(0.0, v.average() / maxi[i])
        }
    }
}
