package fr.guilhem.coachmontre

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/** Couleurs de l'appli (thème sombre, comme la montre). */
object Couleurs {
    val FOND = 0xFF0F1419.toInt()
    val CARTE = 0xFF1B232C.toInt()
    val CARTE2 = 0xFF26303B.toInt()
    val TEXTE = 0xFFFFFFFF.toInt()
    val SOUS = 0xFF9AA5B1.toInt()
    val ACCENT = 0xFF00C2A8.toInt()
    val VERT = 0xFF4CAF50.toInt()
    val ORANGE = 0xFFFF9800.toInt()
    val ROUGE = 0xFFF44336.toInt()
    val BLEU = 0xFF2196F3.toInt()
    val VIOLET = 0xFF9C6ADE.toInt()

    /** Couleur de chaque zone : 0 = sous la zone 1, puis zones 1 à 5. */
    val ZONES = intArrayOf(
        0xFF607D8B.toInt(), 0xFF9E9E9E.toInt(), 0xFF2196F3.toInt(),
        0xFF4CAF50.toInt(), 0xFFFF9800.toInt(), 0xFFF44336.toInt()
    )
}

fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
fun Context.dpf(v: Float): Float = v * resources.displayMetrics.density

fun fond(couleur: Int, rayon: Float): GradientDrawable {
    val g = GradientDrawable()
    g.setColor(couleur)
    g.cornerRadius = rayon
    return g
}

fun texte(
    ctx: Context, s: String, taille: Float = 15f, couleur: Int = Couleurs.TEXTE,
    gras: Boolean = false, centre: Boolean = false
): TextView {
    val t = TextView(ctx)
    t.text = s
    t.textSize = taille
    t.setTextColor(couleur)
    if (gras) t.setTypeface(t.typeface, Typeface.BOLD)
    if (centre) t.gravity = Gravity.CENTER_HORIZONTAL
    return t
}

fun titreSection(ctx: Context, s: String): TextView {
    val t = texte(ctx, s, 13f, Couleurs.SOUS, gras = true)
    t.isAllCaps = true
    t.letterSpacing = 0.08f
    t.setPadding(ctx.dp(4), ctx.dp(18), 0, ctx.dp(6))
    return t
}

fun carte(ctx: Context, couleur: Int = Couleurs.CARTE): LinearLayout {
    val l = LinearLayout(ctx)
    l.orientation = LinearLayout.VERTICAL
    l.background = fond(couleur, ctx.dpf(16f))
    l.setPadding(ctx.dp(16), ctx.dp(14), ctx.dp(16), ctx.dp(14))
    val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    lp.bottomMargin = ctx.dp(10)
    l.layoutParams = lp
    return l
}

fun bouton(ctx: Context, s: String, couleur: Int = Couleurs.ACCENT, texteCouleur: Int = 0xFF06201C.toInt(), action: () -> Unit): Button {
    val b = Button(ctx)
    b.text = s
    b.isAllCaps = false
    b.textSize = 15f
    b.setTextColor(texteCouleur)
    b.setTypeface(b.typeface, Typeface.BOLD)
    b.background = fond(couleur, ctx.dpf(14f))
    b.stateListAnimator = null
    b.setPadding(ctx.dp(12), ctx.dp(10), ctx.dp(12), ctx.dp(10))
    val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    lp.topMargin = ctx.dp(6)
    lp.bottomMargin = ctx.dp(4)
    b.layoutParams = lp
    b.setOnClickListener { action() }
    return b
}

fun boutonSecondaire(ctx: Context, s: String, action: () -> Unit): Button =
    bouton(ctx, s, Couleurs.CARTE2, Couleurs.TEXTE, action)

/** Ligne « libellé ............ valeur ». */
fun ligne(ctx: Context, libelle: String, valeur: String, couleurValeur: Int = Couleurs.TEXTE): LinearLayout {
    val l = LinearLayout(ctx)
    l.orientation = LinearLayout.HORIZONTAL
    l.setPadding(0, ctx.dp(4), 0, ctx.dp(4))
    val a = texte(ctx, libelle, 14f, Couleurs.SOUS)
    a.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    val b = texte(ctx, valeur, 15f, couleurValeur, gras = true)
    b.gravity = Gravity.END
    l.addView(a)
    l.addView(b)
    return l
}

/** Grande valeur + petite légende, pour les tuiles en grille. */
fun tuile(ctx: Context, valeur: String, legende: String, couleur: Int = Couleurs.TEXTE): LinearLayout {
    val l = LinearLayout(ctx)
    l.orientation = LinearLayout.VERTICAL
    l.gravity = Gravity.CENTER_HORIZONTAL
    l.background = fond(Couleurs.CARTE2, ctx.dpf(12f))
    l.setPadding(ctx.dp(6), ctx.dp(10), ctx.dp(6), ctx.dp(10))
    l.addView(texte(ctx, valeur, 20f, couleur, gras = true, centre = true))
    l.addView(texte(ctx, legende, 12f, Couleurs.SOUS, centre = true))
    return l
}

/** Rangée de tuiles de même largeur. */
fun rangee(ctx: Context, vararg vues: View): LinearLayout {
    val l = LinearLayout(ctx)
    l.orientation = LinearLayout.HORIZONTAL
    val lpRow = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    lpRow.topMargin = ctx.dp(6)
    l.layoutParams = lpRow
    vues.forEachIndexed { i, v ->
        val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        if (i > 0) lp.leftMargin = ctx.dp(8)
        v.layoutParams = lp
        l.addView(v)
    }
    return l
}

/** Petite pastille colorée + texte (verdicts). */
fun pastille(ctx: Context, s: String, couleur: Int): TextView {
    val t = texte(ctx, s, 14f, 0xFF0F1419.toInt(), gras = true)
    t.background = fond(couleur, ctx.dpf(20f))
    t.setPadding(ctx.dp(12), ctx.dp(5), ctx.dp(12), ctx.dp(5))
    val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    lp.topMargin = ctx.dp(4)
    lp.bottomMargin = ctx.dp(4)
    t.layoutParams = lp
    return t
}

/** Barre horizontale de répartition par zones. */
fun barreZones(ctx: Context, secondes: IntArray): LinearLayout {
    val total = secondes.sum().coerceAtLeast(1)
    val l = LinearLayout(ctx)
    l.orientation = LinearLayout.VERTICAL
    for (z in 5 downTo 1) {
        val r = LinearLayout(ctx)
        r.orientation = LinearLayout.HORIZONTAL
        r.gravity = Gravity.CENTER_VERTICAL
        r.setPadding(0, ctx.dp(3), 0, ctx.dp(3))
        val nom = texte(ctx, "Z$z", 13f, Couleurs.SOUS, gras = true)
        nom.layoutParams = LinearLayout.LayoutParams(ctx.dp(30), ViewGroup.LayoutParams.WRAP_CONTENT)
        r.addView(nom)
        val pct = secondes[z].toFloat() / total
        val conteneur = LinearLayout(ctx)
        conteneur.background = fond(Couleurs.CARTE2, ctx.dpf(6f))
        conteneur.layoutParams = LinearLayout.LayoutParams(0, ctx.dp(14), 1f)
        val barre = View(ctx)
        barre.background = fond(Couleurs.ZONES[z], ctx.dpf(6f))
        barre.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, pct.coerceAtLeast(0.001f))
        val vide = View(ctx)
        vide.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, (1f - pct).coerceAtLeast(0.001f))
        conteneur.addView(barre)
        conteneur.addView(vide)
        r.addView(conteneur)
        val v = texte(ctx, Format.duree(secondes[z]) + "  " + (pct * 100).toInt() + " %", 12f, Couleurs.TEXTE)
        v.gravity = Gravity.END
        v.layoutParams = LinearLayout.LayoutParams(ctx.dp(96), ViewGroup.LayoutParams.WRAP_CONTENT)
        r.addView(v)
        l.addView(r)
    }
    return l
}
