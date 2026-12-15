package fr.guilhem.coachmontre

import android.app.Activity
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.ScrollView

/** Écran demandé par Health Connect : explique l'usage des données. */
class ConfidentialiteActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val sv = ScrollView(this)
        sv.setBackgroundColor(Couleurs.FOND)
        val l = LinearLayout(this)
        l.orientation = LinearLayout.VERTICAL
        l.setPadding(dp(18), dp(24), dp(18), dp(24))
        l.addView(texte(this, "Coach Montre Pro et tes données", 20f, Couleurs.TEXTE, gras = true))
        l.addView(texte(this, "\nL'appli lit (sans jamais rien écrire) tes séances, ta fréquence cardiaque, ta FC de repos, ta variabilité cardiaque, ton sommeil, tes pas, distances, calories et VO2 max enregistrés par ta montre via Zepp dans Health Connect.\n\nCes données servent uniquement à afficher ton suivi d'entraînement sur ce téléphone. Elles ne sont ni envoyées sur Internet, ni partagées. Seul un résumé des séances est gardé dans l'appli pour l'ouvrir plus vite.\n\nTu peux retirer l'accès à tout moment dans Health Connect.", 15f, Couleurs.SOUS))
        l.addView(bouton(this, "Fermer") { finish() })
        sv.addView(l)
        setContentView(sv)
    }
}
