package fr.guilhem.coachmontre

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Histogramme simple : une barre par valeur, étiquettes en dessous. */
class Barres(ctx: Context, val valeurs: List<Double>, val etiquettes: List<String>, val couleur: Int, val unite: String = "") : View(ctx) {
    private val pBarre = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pTexte = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Couleurs.SOUS; textSize = ctx.dpf(10f); textAlign = Paint.Align.CENTER }
    private val pValeur = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Couleurs.TEXTE; textSize = ctx.dpf(10f); textAlign = Paint.Align.CENTER }
    var couleurs: List<Int>? = null

    init {
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ctx.dp(150))
    }

    override fun onDraw(c: Canvas) {
        if (valeurs.isEmpty()) return
        val w = width.toFloat(); val h = height.toFloat()
        val bas = h - context.dpf(18f); val haut = context.dpf(16f)
        val vmax = max(valeurs.maxOrNull() ?: 0.0, 0.0001)
        val n = valeurs.size
        val pas = w / n
        val larg = pas * 0.62f
        valeurs.forEachIndexed { i, v ->
            val x = pas * i + (pas - larg) / 2
            val hb = ((v / vmax) * (bas - haut)).toFloat()
            pBarre.color = couleurs?.getOrNull(i) ?: couleur
            if (v > 0) c.drawRoundRect(RectF(x, bas - max(hb, context.dpf(2f)), x + larg, bas), context.dpf(4f), context.dpf(4f), pBarre)
            if (v > 0 && n <= 14) {
                val txt = if (v >= 10) v.roundToInt().toString() else Format.nombre(v)
                c.drawText(txt, x + larg / 2, bas - hb - context.dpf(4f), pValeur)
            }
            val et = etiquettes.getOrNull(i) ?: ""
            if (n <= 14 || i % 2 == 0) c.drawText(et, x + larg / 2, h - context.dpf(4f), pTexte)
        }
    }
}

/**
 * Courbe : points (x, y). Si zones est fourni, la courbe est colorée selon la zone cardio
 * et les seuils de zones sont tracés en pointillés.
 */
class Courbe(
    ctx: Context, val xs: List<Double>, val ys: List<Double>, val couleur: Int,
    val zones: Zones? = null, val etiquetteX: (Double) -> String = { "" }, val hauteurDp: Int = 170,
    val ligneRef: Double? = null,
    val tendance: Pair<Double, Double>? = null
) : View(ctx) {
    private val pLigne = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = ctx.dpf(2.2f); strokeJoin = Paint.Join.ROUND }
    private val pPoint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pGrille = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Couleurs.CARTE2; strokeWidth = ctx.dpf(1f) }
    private val pTexte = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Couleurs.SOUS; textSize = ctx.dpf(10f) }

    init {
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ctx.dp(hauteurDp))
    }

    override fun onDraw(c: Canvas) {
        if (xs.size < 2) {
            if (xs.size == 1) {
                pPoint.color = couleur
                c.drawCircle(width / 2f, height / 2f, context.dpf(5f), pPoint)
            }
            return
        }
        val gauche = context.dpf(30f); val droite = width - context.dpf(6f)
        val haut = context.dpf(8f); val bas = height - context.dpf(18f)
        var ymin = ys.minOrNull() ?: 0.0; var ymax = ys.maxOrNull() ?: 1.0
        ligneRef?.let { ymin = min(ymin, it); ymax = max(ymax, it) }
        val marge = max((ymax - ymin) * 0.1, 2.0)
        ymin -= marge; ymax += marge
        val xmin = xs.first(); val xmax = max(xs.last(), xmin + 1)
        fun px(x: Double) = (gauche + (x - xmin) / (xmax - xmin) * (droite - gauche)).toFloat()
        fun py(y: Double) = (bas - (y - ymin) / (ymax - ymin) * (bas - haut)).toFloat()

        // Grille + graduations
        for (k in 0..3) {
            val v = ymin + (ymax - ymin) * k / 3
            val y = py(v)
            c.drawLine(gauche, y, droite, y, pGrille)
            c.drawText(v.roundToInt().toString(), 0f, y + context.dpf(3f), pTexte)
        }
        zones?.let { z ->
            pGrille.pathEffect = android.graphics.DashPathEffect(floatArrayOf(8f, 8f), 0f)
            z.bornes.forEachIndexed { i, b ->
                if (b > ymin && b < ymax) {
                    pGrille.color = Couleurs.ZONES[i + 1]
                    c.drawLine(gauche, py(b.toDouble()), droite, py(b.toDouble()), pGrille)
                }
            }
            pGrille.pathEffect = null; pGrille.color = Couleurs.CARTE2
        }
        tendance?.let { (pente, base) ->
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Couleurs.TEXTE; strokeWidth = context.dpf(1.5f); pathEffect = android.graphics.DashPathEffect(floatArrayOf(12f, 8f), 0f) }
            c.drawLine(px(xmin), py(base + pente * xmin), px(xmax), py(base + pente * xmax), p)
        }
        ligneRef?.let {
            pGrille.color = Couleurs.SOUS
            pGrille.pathEffect = android.graphics.DashPathEffect(floatArrayOf(10f, 6f), 0f)
            c.drawLine(gauche, py(it), droite, py(it), pGrille)
            pGrille.pathEffect = null; pGrille.color = Couleurs.CARTE2
        }

        // Courbe
        if (zones == null) {
            pLigne.color = couleur
            val chemin = Path()
            xs.indices.forEach { i -> if (i == 0) chemin.moveTo(px(xs[i]), py(ys[i])) else chemin.lineTo(px(xs[i]), py(ys[i])) }
            c.drawPath(chemin, pLigne)
            if (xs.size <= 40) {
                pPoint.color = couleur
                xs.indices.forEach { i -> c.drawCircle(px(xs[i]), py(ys[i]), context.dpf(2.5f), pPoint) }
            }
        } else {
            for (i in 1 until xs.size) {
                pLigne.color = Couleurs.ZONES[zones.zone(ys[i].roundToInt())]
                c.drawLine(px(xs[i - 1]), py(ys[i - 1]), px(xs[i]), py(ys[i]), pLigne)
            }
        }

        // Étiquettes de l'axe X (début, milieu, fin)
        pTexte.textAlign = Paint.Align.LEFT
        c.drawText(etiquetteX(xmin), gauche, height - context.dpf(4f), pTexte)
        pTexte.textAlign = Paint.Align.CENTER
        c.drawText(etiquetteX((xmin + xmax) / 2), (gauche + droite) / 2, height - context.dpf(4f), pTexte)
        pTexte.textAlign = Paint.Align.RIGHT
        c.drawText(etiquetteX(xmax), droite, height - context.dpf(4f), pTexte)
        pTexte.textAlign = Paint.Align.LEFT
    }
}
