package fr.guilhem.coachmontre

import android.app.AlertDialog
import android.app.DatePickerDialog
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.health.connect.client.contracts.ExerciseRouteRequestContract
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import android.graphics.drawable.GradientDrawable
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.health.connect.client.records.ExerciseSessionRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.permission.HealthPermission
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Coach Montre Pro by C. Guilhem
 * Suivi d'entraînement perso à partir des données de la montre Amazfit (Zepp → Health Connect).
 */
class MainActivity : ComponentActivity() {

    companion object {
        const val VERSION = "1.7"
        val HISTORIQUE_VERSIONS = listOf(
            "1.7 — 17/12/2026 : comparaison corrigée — sur le même parcours, un temps plus court est un progrès (vert) ; sur des sorties différentes, durée et distance sont neutres car elles dépendent de l'objectif de chaque sortie.",
            "1.6 — 17/12/2026 : recherche de sorties par durée et distance ; comparaison de deux sorties (diagramme en étoile + tableau des écarts) ; évolution de chaque paramètre avec tendance ; étoile dernière sortie vs habitudes ; défi « battre une sortie » avec reconnaissance automatique du même parcours et classement du parcours ; lecture de la puissance si disponible.",
            "1.5 — 15/12/2026 : import groupé de fichiers GPX (ou d'une archive .zip, par ex. l'export Strava) rattachés automatiquement à la bonne sortie par date et heure, avec avancement et bilan ; « Autoriser l'accès au parcours » relit le tracé et explique s'il est absent.",
            "1.4 — 15/12/2026 : carte de mes sorties (tous les parcours, touche un parcours pour ses infos, plein écran) ; carte du parcours dans chaque sortie avec départ/arrivée et dénivelé ; import GPX ; lecture des parcours GPS via Health Connect.",
            "1.3 — 15/12/2026 : recherche automatique de mise à jour à chaque ouverture (3 essais, passée sans connexion), téléchargement avec avancement et installation ; bouton « Rechercher une mise à jour » dans Réglages.",
            "1.2 — 15/12/2026 : suivi du poids (saisie avec date, évolution 7 j / 30 j, IMC, objectif, courbe, historique) ; lecture du poids des balances via Health Connect ; taille et objectif dans Réglages.",
            "1.1 — 15/12/2026 : les onglets du bas et l'en-tête ne passent plus sous les touches de navigation ni sous la barre d'état ; le ratio de charge attend 3 semaines d'historique avant de juger.",
            "1.0 — 15/12/2026 : première version. Lecture Health Connect, Accueil (forme du jour, charge), Course, Muscu, Récup, Réglages, Diagnostic, notice."
        )
    }

    lateinit var sante: Sante
    lateinit var reglages: Reglages
    lateinit var cache: Cache
    lateinit var pesees: Pesees
    lateinit var traces: StockTraces
    private val cartes = ArrayList<MapView>()
    private var idParcoursDemande: String? = null
    private var idGpx: String? = null

    private val demandeParcours = registerForActivityResult(ExerciseRouteRequestContract()) { route ->
        val id = idParcoursDemande
        idParcoursDemande = null
        if (id == null) return@registerForActivityResult
        lifecycleScope.launch {
            // Selon les versions, Health Connect renvoie le parcours ou seulement l'accord : on relit dans les deux cas
            var t = route?.let { Traces.depuisRoute(it) }
            if (t == null) t = withContext(Dispatchers.IO) { sante.parcours(id).first }
            if (t != null) {
                traces.ecrire(id, t)
                Toast.makeText(this@MainActivity, "Parcours récupéré", Toast.LENGTH_SHORT).show()
            } else {
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("Parcours indisponible")
                    .setMessage("Health Connect n'a pas fourni de tracé pour cette sortie : Zepp ne l'a sans doute pas envoyé. Importe son fichier GPX (une sortie ou plusieurs d'un coup depuis l'onglet Course).")
                    .setPositiveButton("OK", null).show()
            }
            dessiner()
        }
    }

    private val choixGpxGroupe = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) importerGroupe(uris)
    }

    private val choixGpx = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val id = idGpx
        idGpx = null
        if (uri == null || id == null) return@registerForActivityResult
        try {
            val t = contentResolver.openInputStream(uri)?.use { Traces.depuisGpx(it) }
            if (t == null) Toast.makeText(this, "Aucun point GPS trouvé dans ce fichier", Toast.LENGTH_LONG).show()
            else { traces.ecrire(id, t); Toast.makeText(this, "Parcours importé (${t.taille} points)", Toast.LENGTH_SHORT).show() }
        } catch (e: Exception) {
            Toast.makeText(this, "Fichier GPX illisible", Toast.LENGTH_LONG).show()
        }
        dessiner()
    }

    private lateinit var contenu: FrameLayout
    private lateinit var titre: TextView
    private lateinit var barreOnglets: LinearLayout
    private lateinit var bandeau: TextView
    private var apkEnAttente: File? = null
    private var rechercheMajEnCours = false
    private val onglets = listOf("Accueil", "Course", "Muscu", "Récup", "Réglages")
    private var onglet = 0
    private val pile = ArrayList<Pair<String, () -> View>>()

    var donnees: Donnees? = null
    private var etatHc = HealthConnectClient.SDK_AVAILABLE
    private var autorise = false
    private var verifie = false
    private var chargement = false
    private var erreur: String? = null
    private var msgAvancement = ""
    private var etape = 0
    private var total = 0
    private var vueAvancement: TextView? = null
    private var barreAvancement: ProgressBar? = null

    private val demandeAutorisations =
        registerForActivityResult(PermissionController.createRequestPermissionResultContract()) { _ ->
            verifierEtCharger(forcer = true)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Couleurs.FOND
        window.navigationBarColor = Couleurs.CARTE
        sante = Sante(this)
        reglages = Reglages(this)
        cache = Cache(this)
        pesees = Pesees(this)
        traces = StockTraces(this)

        val racine = LinearLayout(this)
        racine.orientation = LinearLayout.VERTICAL
        racine.setBackgroundColor(Couleurs.FOND)

        // En-tête
        val entete = LinearLayout(this)
        entete.orientation = LinearLayout.HORIZONTAL
        entete.gravity = Gravity.CENTER_VERTICAL
        entete.setPadding(dp(16), dp(14), dp(8), dp(6))
        titre = texte(this, "Coach Montre Pro", 22f, Couleurs.TEXTE, gras = true)
        titre.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        entete.addView(titre)
        val actualiser = texte(this, "⟳", 26f, Couleurs.ACCENT, gras = true)
        actualiser.setPadding(dp(14), 0, dp(10), 0)
        actualiser.setOnClickListener { charger() }
        entete.addView(actualiser)
        racine.addView(entete)

        // Bandeau de mise à jour (affiché seulement pendant la recherche ou s'il y a un message)
        bandeau = texte(this, "", 13f, Couleurs.TEXTE)
        bandeau.background = fond(Couleurs.CARTE2, dpf(10f))
        bandeau.setPadding(dp(12), dp(8), dp(12), dp(8))
        val lpB = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lpB.leftMargin = dp(14); lpB.rightMargin = dp(14); lpB.bottomMargin = dp(6)
        bandeau.layoutParams = lpB
        bandeau.visibility = View.GONE
        racine.addView(bandeau)

        contenu = FrameLayout(this)
        contenu.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        racine.addView(contenu)

        barreOnglets = LinearLayout(this)
        barreOnglets.orientation = LinearLayout.HORIZONTAL
        barreOnglets.setBackgroundColor(Couleurs.CARTE)
        barreOnglets.setPadding(0, dp(4), 0, dp(4))
        racine.addView(barreOnglets)
        construireOnglets()

        setContentView(racine)

        // Android 15 affiche l'appli sous les barres système : on réserve leur place
        // pour que l'en-tête et les onglets ne passent pas sous la barre d'état ni sous les touches de navigation.
        ViewCompat.setOnApplyWindowInsetsListener(racine) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val clavier = insets.getInsets(WindowInsetsCompat.Type.ime())
            v.setPadding(b.left, b.top, b.right, maxOf(b.bottom, clavier.bottom))
            insets
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    pile.isNotEmpty() -> { pile.removeAt(pile.size - 1); dessiner() }
                    onglet != 0 -> { onglet = 0; construireOnglets(); dessiner() }
                    else -> finish()
                }
            }
        })

        dessiner()
        verifierEtCharger(forcer = false)
        rechercherMiseAJour(manuelle = false)
    }

    override fun onResume() {
        super.onResume()
        // Retour des réglages « installer des applis inconnues » : on relance l'installation
        val f = apkEnAttente
        if (f != null && peutInstaller()) { apkEnAttente = null; installer(f) }
    }

    // ---------------------------------------------------------------- Mise à jour automatique

    private fun afficherBandeau(m: String?) {
        if (m == null) bandeau.visibility = View.GONE
        else { bandeau.text = m; bandeau.visibility = View.VISIBLE }
    }

    private fun versionInstallee(): Long = try {
        val pi = packageManager.getPackageInfo(packageName, 0)
        if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else @Suppress("DEPRECATION") pi.versionCode.toLong()
    } catch (e: Exception) { 0L }

    /** Cherche une nouvelle version (3 essais). Sans connexion, la mise à jour est passée. */
    fun rechercherMiseAJour(manuelle: Boolean) {
        if (rechercheMajEnCours) return
        rechercheMajEnCours = true
        lifecycleScope.launch {
            var info: MiseAJour.Info? = null
            var reussi = false
            val essais = 3
            for (i in 1..essais) {
                afficherBandeau("🔄 Recherche de mise à jour… (essai $i sur $essais)")
                try {
                    info = withContext(Dispatchers.IO) { MiseAJour.chercher() }
                    reussi = true
                    break
                } catch (e: Exception) {
                    if (i < essais) {
                        for (s in (2 * i) downTo 1) {
                            afficherBandeau("📶 Pas de connexion (essai $i sur $essais) — nouvel essai dans $s s…")
                            delay(1000)
                        }
                    }
                }
            }
            rechercheMajEnCours = false
            val inf = info
            when {
                !reussi -> {
                    afficherBandeau("📶 Pas de connexion après $essais essais : mise à jour passée.")
                    delay(3000); afficherBandeau(null)
                }
                inf != null && inf.numero > versionInstallee() -> {
                    afficherBandeau(null)
                    proposerMiseAJour(inf)
                }
                else -> {
                    if (manuelle) {
                        afficherBandeau("✓ Coach Montre Pro est à jour (version ${MainActivity.VERSION}).")
                        delay(3000)
                    }
                    afficherBandeau(null)
                }
            }
        }
    }

    private fun proposerMiseAJour(info: MiseAJour.Info) {
        val notes = info.notes.trim()
        AlertDialog.Builder(this)
            .setTitle("Nouvelle version disponible")
            .setMessage("Coach Montre Pro ${info.nom}" + (if (info.taille > 0) " (" + MiseAJour.mo(info.taille) + ")" else "") +
                    (if (notes.isNotEmpty()) "\n\n$notes" else "") + "\n\nTes notes et tes pesées sont conservées.")
            .setPositiveButton("Mettre à jour") { _, _ -> telechargerMiseAJour(info) }
            .setNegativeButton("Plus tard", null)
            .show()
    }

    private fun telechargerMiseAJour(info: MiseAJour.Info) {
        val vue = LinearLayout(this)
        vue.orientation = LinearLayout.VERTICAL
        vue.setPadding(dp(22), dp(16), dp(22), dp(8))
        val msg = texte(this, "Connexion…", 14f, 0xFF333333.toInt())
        val barre = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        barre.isIndeterminate = true
        vue.addView(msg); vue.addView(barre)
        val dialogue = AlertDialog.Builder(this).setTitle("Téléchargement de la mise à jour").setView(vue).setCancelable(false).show()
        val dest = File(cacheDir, "coach-montre-pro-maj.apk")
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    MiseAJour.telecharger(info, dest) { recu, total ->
                        runOnUiThread {
                            if (total > 0) {
                                barre.isIndeterminate = false
                                barre.max = 1000
                                barre.progress = (recu * 1000 / total).toInt()
                                msg.text = "Téléchargement : ${MiseAJour.mo(recu)} sur ${MiseAJour.mo(total)} (${recu * 100 / total} %)"
                            } else msg.text = "Téléchargement : ${MiseAJour.mo(recu)}…"
                        }
                    }
                }
                dialogue.dismiss()
                if (peutInstaller()) installer(dest) else demanderAutorisationInstallation(dest)
            } catch (e: Exception) {
                dialogue.dismiss()
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("Téléchargement interrompu")
                    .setMessage("La connexion a été perdue. La mise à jour sera reproposée à la prochaine ouverture.")
                    .setPositiveButton("OK", null).show()
            }
        }
    }

    private fun peutInstaller(): Boolean = packageManager.canRequestPackageInstalls()

    private fun demanderAutorisationInstallation(f: File) {
        apkEnAttente = f
        AlertDialog.Builder(this)
            .setTitle("Une autorisation à donner (une seule fois)")
            .setMessage("Pour installer la mise à jour, Android demande d'autoriser Coach Montre Pro à installer des applis. Active l'option sur l'écran suivant, puis reviens : l'installation se lancera.")
            .setPositiveButton("Ouvrir le réglage") { _, _ ->
                try {
                    startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
                } catch (e: Exception) {
                    apkEnAttente = null
                    Toast.makeText(this, "Réglage introuvable", Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("Plus tard") { _, _ -> apkEnAttente = null }
            .show()
    }

    private fun installer(f: File) {
        try {
            val uri = FileProvider.getUriForFile(this, "fr.guilhem.coachmontre.fichiers", f)
            val it = Intent(Intent.ACTION_VIEW)
            it.setDataAndType(uri, "application/vnd.android.package-archive")
            it.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(it)
        } catch (e: Exception) {
            Toast.makeText(this, "Installation impossible : " + (e.message ?: ""), Toast.LENGTH_LONG).show()
        }
    }

    // ---------------------------------------------------------------- Navigation

    private fun construireOnglets() {
        barreOnglets.removeAllViews()
        val icones = listOf("⌂", "🏃", "🏋", "☾", "⚙")
        onglets.forEachIndexed { i, nom ->
            val b = LinearLayout(this)
            b.orientation = LinearLayout.VERTICAL
            b.gravity = Gravity.CENTER
            b.setPadding(0, dp(4), 0, dp(4))
            val actif = i == onglet
            val c = if (actif) Couleurs.ACCENT else Couleurs.SOUS
            b.addView(texte(this, icones[i], 18f, c, centre = true))
            b.addView(texte(this, nom, 11f, c, gras = actif, centre = true))
            b.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            b.setOnClickListener {
                pile.clear(); onglet = i; construireOnglets(); dessiner()
            }
            barreOnglets.addView(b)
        }
    }

    fun ouvrir(nom: String, ecran: () -> View) {
        pile.add(nom to ecran)
        dessiner()
    }

    fun dessiner() {
        cartes.forEach { try { it.onDetach() } catch (e: Exception) { } }
        cartes.clear()
        contenu.removeAllViews()
        vueAvancement = null; barreAvancement = null
        val v: View = if (pile.isNotEmpty()) {
            titre.text = pile.last().first
            pile.last().second()
        } else {
            titre.text = if (onglet == 0) "Coach Montre Pro" else onglets[onglet]
            when (onglet) {
                0 -> ecranAccueil()
                1 -> ecranCourse()
                2 -> ecranMuscu()
                3 -> ecranRecup()
                else -> ecranReglages()
            }
        }
        contenu.addView(v)
    }

    /** Page défilante standard. */
    private fun page(remplir: LinearLayout.() -> Unit): View {
        val sv = ScrollView(this)
        sv.isFillViewport = true
        val l = LinearLayout(this)
        l.orientation = LinearLayout.VERTICAL
        l.setPadding(dp(14), dp(4), dp(14), dp(24))
        l.remplir()
        sv.addView(l)
        return sv
    }

    private fun LinearLayout.retour() {
        if (pile.isNotEmpty()) addView(boutonSecondaire(this@MainActivity, "← Retour") { onBackPressedDispatcher.onBackPressed() })
    }

    // ---------------------------------------------------------------- Chargement

    private fun verifierEtCharger(forcer: Boolean) {
        lifecycleScope.launch {
            etatHc = sante.statut()
            if (etatHc != HealthConnectClient.SDK_AVAILABLE) {
                verifie = true; autorise = false; dessiner(); return@launch
            }
            val acc = sante.accordees()
            autorise = acc.contains(HealthPermission.getReadPermission(ExerciseSessionRecord::class)) &&
                    acc.contains(HealthPermission.getReadPermission(HeartRateRecord::class))
            verifie = true
            if (autorise && (forcer || donnees == null)) charger() else dessiner()
        }
    }

    fun charger() {
        if (chargement) return
        if (!autorise) { verifierEtCharger(forcer = false); return }
        chargement = true; erreur = null
        msgAvancement = "Préparation…"; etape = 0; total = 0
        dessiner()
        lifecycleScope.launch {
            try {
                val d = withContext(Dispatchers.IO) {
                    sante.charger(reglages.periodeJours, cache, traces) { m, e, t ->
                        runOnUiThread { majAvancement(m, e, t) }
                    }
                }
                donnees = d
            } catch (e: Exception) {
                erreur = e.message ?: e.toString()
            } finally {
                chargement = false
                dessiner()
            }
        }
    }

    private fun majAvancement(m: String, e: Int, t: Int) {
        msgAvancement = m; etape = e; total = t
        vueAvancement?.text = m
        barreAvancement?.let { b ->
            if (t > 0) { b.isIndeterminate = false; b.max = t; b.progress = e } else b.isIndeterminate = true
        }
    }

    private fun carteAvancement(): View {
        val c = carte(this, Couleurs.CARTE2)
        c.addView(texte(this, "Lecture des données de ta montre", 15f, Couleurs.TEXTE, gras = true))
        val m = texte(this, msgAvancement, 14f, Couleurs.SOUS)
        m.setPadding(0, dp(6), 0, dp(6))
        c.addView(m)
        val b = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        b.progressTintList = android.content.res.ColorStateList.valueOf(Couleurs.ACCENT)
        if (total > 0) { b.isIndeterminate = false; b.max = total; b.progress = etape } else b.isIndeterminate = true
        c.addView(b)
        vueAvancement = m; barreAvancement = b
        return c
    }

    /** Écran affiché si Health Connect manque ou n'est pas autorisé. Renvoie null si tout va bien. */
    private fun bloquage(): View? {
        if (!verifie) return page { addView(texte(this@MainActivity, "Vérification de Health Connect…", 15f, Couleurs.SOUS)) }
        if (etatHc != HealthConnectClient.SDK_AVAILABLE || !autorise) return ecranConnexion()
        val d = donnees
        if (d == null) return page {
            if (chargement) addView(carteAvancement())
            erreur?.let { addView(carteErreur(it)) }
            if (!chargement && erreur == null) addView(bouton(this@MainActivity, "Lire mes données") { charger() })
        }
        return null
    }

    private fun carteErreur(e: String): View {
        val c = carte(this)
        c.addView(texte(this, "Lecture impossible", 16f, Couleurs.ROUGE, gras = true))
        c.addView(texte(this, e, 13f, Couleurs.SOUS))
        c.addView(bouton(this, "Réessayer") { charger() })
        return c
    }

    // ---------------------------------------------------------------- Connexion à Health Connect

    private fun ecranConnexion(): View = page {
        val ctx = this@MainActivity
        val c = carte(ctx)
        c.addView(texte(ctx, "Relier ta montre à l'appli", 18f, Couleurs.TEXTE, gras = true))
        c.addView(texte(ctx, "\nCoach Montre Pro lit les données que l'appli Zepp envoie dans Health Connect (l'espace santé d'Android). Rien n'est envoyé sur Internet : tout reste sur ton téléphone.", 14f, Couleurs.SOUS))
        addView(c)

        when (etatHc) {
            HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED -> {
                val c2 = carte(ctx)
                c2.addView(texte(ctx, "Health Connect doit être installé ou mis à jour.", 15f, Couleurs.ORANGE, gras = true))
                c2.addView(bouton(ctx, "Installer / mettre à jour Health Connect") { ouvrirPlayStore() })
                c2.addView(boutonSecondaire(ctx, "C'est fait, vérifier à nouveau") { verifierEtCharger(true) })
                addView(c2)
                return@page
            }
            HealthConnectClient.SDK_UNAVAILABLE -> {
                val c2 = carte(ctx)
                c2.addView(texte(ctx, "Health Connect n'est pas disponible sur ce téléphone.", 15f, Couleurs.ROUGE, gras = true))
                c2.addView(texte(ctx, "Il faut Android 9 ou plus récent.", 14f, Couleurs.SOUS))
                addView(c2)
                return@page
            }
        }

        addView(titreSection(ctx, "Étape 1 — dans l'appli Zepp"))
        val e1 = carte(ctx)
        e1.addView(texte(ctx, "Profil → Associer des comptes tiers (ou « Comptes tiers ») → Health Connect → activer et tout autoriser, puis synchroniser la montre.", 14f))
        addView(e1)

        addView(titreSection(ctx, "Étape 2 — autoriser Coach Montre Pro"))
        val e2 = carte(ctx)
        e2.addView(texte(ctx, "Coche toutes les données proposées (séances, fréquence cardiaque, sommeil…). L'appli ne fait que lire, elle n'écrit rien.", 14f))
        e2.addView(bouton(ctx, "Autoriser la lecture des données") { demandeAutorisations.launch(sante.permissions) })
        e2.addView(boutonSecondaire(ctx, "Ouvrir les réglages de Health Connect") { ouvrirHealthConnect() })
        addView(e2)
    }

    private fun ouvrirPlayStore() {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=com.google.android.apps.healthdata")))
        } catch (e: Exception) {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=com.google.android.apps.healthdata")))
        }
    }

    private fun ouvrirHealthConnect() {
        try {
            startActivity(Intent(HealthConnectClient.ACTION_HEALTH_CONNECT_SETTINGS))
        } catch (e: Exception) {
            Toast.makeText(this, "Impossible d'ouvrir Health Connect", Toast.LENGTH_SHORT).show()
        }
    }

    // ---------------------------------------------------------------- Accueil

    private fun ecranAccueil(): View {
        bloquage()?.let { return it }
        val d = donnees!!
        val z = Zones.de(reglages, d)
        return page {
            val ctx = this@MainActivity
            if (chargement) addView(carteAvancement())
            erreur?.let { addView(carteErreur(it)) }

            // Forme du jour
            val f = Calculs.forme(d, z)
            addView(titreSection(ctx, "Forme du jour"))
            addView(carteForme(f, detaille = true))

            // Charge d'entraînement
            addView(titreSection(ctx, "Charge d'entraînement"))
            addView(carteCharge(d, z))

            // Aujourd'hui
            addView(titreSection(ctx, "Aujourd'hui"))
            val auj = d.jours.firstOrNull { it.date == LocalDate.now() }
            val repos = Calculs.parJour(d.repos)[LocalDate.now()]
            addView(
                rangee(
                    ctx,
                    tuile(ctx, auj?.pas?.toString() ?: "—", "pas"),
                    tuile(ctx, auj?.kcal?.roundToInt()?.toString() ?: "—", "kcal"),
                    tuile(ctx, repos?.roundToInt()?.toString() ?: "—", "FC repos", Couleurs.ROUGE)
                )
            )

            // Semaine
            addView(titreSection(ctx, "7 derniers jours"))
            val lim = LocalDate.now().minusDays(6)
            val sem = d.seances.filter { !it.jour.isBefore(lim) }
            val km = sem.filter { it.categorie == Cat.COURSE }.sumOf { it.distanceM } / 1000
            addView(
                rangee(
                    ctx,
                    tuile(ctx, sem.size.toString(), "séances"),
                    tuile(ctx, Format.duree(sem.sumOf { it.dureeS }), "d'effort"),
                    tuile(ctx, Format.nombre(km), "km course", Couleurs.ACCENT)
                )
            )

            // Dernières séances
            addView(titreSection(ctx, "Dernières séances"))
            if (d.seances.isEmpty()) addView(carteVide())
            d.seances.take(4).forEach { addView(carteSeance(it, z)) }
            if (d.seances.size > 4) addView(boutonSecondaire(ctx, "Toutes les séances (${d.seances.size})") {
                ouvrir("Toutes les séances") { ecranListe(d.seances, z) }
            })

            addView(texte(ctx, "\nDonnées lues à ${Format.heure(d.lueA)} sur ${reglages.periodeJours} jours. Touche ⟳ après avoir synchronisé ta montre dans Zepp.", 12f, Couleurs.SOUS, centre = true))
        }
    }

    private fun carteVide(): View {
        val c = carte(this)
        c.addView(texte(this, "Aucune séance trouvée", 15f, Couleurs.TEXTE, gras = true))
        c.addView(texte(this, "Lance une séance sur ta montre (Course, Musculation…), puis synchronise dans Zepp. Si rien n'apparaît, vérifie dans Zepp que Health Connect est bien relié (Réglages → Diagnostic pour voir ce qui arrive).", 13f, Couleurs.SOUS))
        return c
    }

    private fun carteForme(f: Calculs.Forme, detaille: Boolean): View {
        val c = carte(this)
        val l = LinearLayout(this)
        l.orientation = LinearLayout.HORIZONTAL
        l.gravity = Gravity.CENTER_VERTICAL
        val p = pastille(this, f.verdict, f.couleur)
        l.addView(p)
        val s = texte(this, "  ${f.score}/100", 16f, Couleurs.SOUS, gras = true)
        l.addView(s)
        c.addView(l)
        c.addView(texte(this, f.conseil, 15f, Couleurs.TEXTE).apply { setPadding(0, dp(6), 0, dp(4)) })
        if (detaille) f.details.forEach { c.addView(texte(this, "• $it", 13f, Couleurs.SOUS)) }
        return c
    }

    private fun carteCharge(d: Donnees, z: Zones): View {
        val c = carte(this)
        val ch = Calculs.charge(d, z)
        val (txt, col) = Calculs.interpretationCharge(ch.ratio)
        c.addView(ligne(this, "Ratio 7 j / habitude", if (ch.ratio > 0) "× " + Format.nombre(ch.ratio, 2) else "—", col))
        c.addView(pastille(this, txt, col))
        c.addView(ligne(this, "Charge des 7 derniers jours", ch.aigue.roundToInt().toString()))
        c.addView(ligne(this, "Moyenne hebdo (4 semaines)", ch.chronique.roundToInt().toString()))
        val pj = Calculs.chargeParJour(d, z)
        val jours = (13 downTo 0).map { LocalDate.now().minusDays(it.toLong()) }
        c.addView(Barres(this, jours.map { pj[it] ?: 0.0 }, jours.map { it.dayOfMonth.toString() }, Couleurs.VIOLET))
        c.addView(texte(this, "Charge = minutes × zone cardio (1 à 5) de chaque séance. Entre ×0,8 et ×1,3 : progression sûre. Au-delà de ×1,5 : risque de blessure (ischios, tendons…).", 12f, Couleurs.SOUS))
        return c
    }

    private fun carteSeance(s: Seance, z: Zones): View {
        val st = Calculs.stats(s, z)
        val c = carte(this)
        val haut = LinearLayout(this)
        haut.orientation = LinearLayout.HORIZONTAL
        val icone = when (s.categorie) { Cat.COURSE -> "🏃 "; Cat.MUSCU -> "🏋 "; else -> "• " }
        val n = texte(this, icone + s.nom, 16f, Couleurs.TEXTE, gras = true)
        n.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        haut.addView(n)
        haut.addView(texte(this, Format.jour(s.debut), 13f, Couleurs.SOUS))
        c.addView(haut)
        val morceaux = ArrayList<String>()
        morceaux.add(Format.duree(s.dureeS))
        if (s.distanceM > 200) morceaux.add(Format.km(s.distanceM))
        if (s.categorie == Cat.COURSE && s.allureSkm > 0) morceaux.add(Format.allure(s.allureSkm))
        if (st.fcMoy > 0) morceaux.add("♥ ${st.fcMoy} moy")
        if (st.trimp > 0) morceaux.add("charge ${st.trimp.roundToInt()}")
        c.addView(texte(this, morceaux.joinToString("  ·  "), 13f, Couleurs.SOUS))
        val note = reglages.note(s.id)
        if (note.isNotBlank()) c.addView(texte(this, "📝 " + note.lines().first(), 13f, Couleurs.ACCENT))
        c.setOnClickListener { ouvrir(s.nom) { ecranDetail(s) } }
        return c
    }

    private fun ecranListe(l: List<Seance>, z: Zones): View = page {
        retour()
        l.forEach { addView(carteSeance(it, z)) }
    }

    // ---------------------------------------------------------------- Course

    private fun lundi(d: LocalDate): LocalDate = d.minusDays(d.dayOfWeek.value - 1L)

    private fun ecranCourse(): View {
        bloquage()?.let { return it }
        val d = donnees!!
        val z = Zones.de(reglages, d)
        val courses = d.seances.filter { it.categorie == Cat.COURSE }
        return page {
            val ctx = this@MainActivity
            if (chargement) addView(carteAvancement())
            if (courses.isEmpty()) {
                val c = carte(ctx)
                c.addView(texte(ctx, "Pas encore de sortie course", 16f, Couleurs.TEXTE, gras = true))
                c.addView(texte(ctx, "Lance le mode « Course » (ou Trail / Tapis) sur ta montre, puis synchronise dans Zepp. Tes sorties apparaîtront ici avec distance, allure, cardio et zones.", 14f, Couleurs.SOUS))
                addView(c)
                return@page
            }

            // Cette semaine
            addView(titreSection(ctx, "Cette semaine"))
            val lun = lundi(LocalDate.now())
            val sem = courses.filter { !it.jour.isBefore(lun) }
            addView(
                rangee(
                    ctx,
                    tuile(ctx, Format.nombre(sem.sumOf { it.distanceM } / 1000), "km", Couleurs.ACCENT),
                    tuile(ctx, sem.size.toString(), "sorties"),
                    tuile(ctx, Format.duree(sem.sumOf { it.dureeS }), "de course")
                )
            )

            // km par semaine
            // Défi en cours + outils
            carteDefi(courses)?.let { addView(titreSection(ctx, "Défi en cours")); addView(it) }
            addView(bouton(ctx, "🔍 Rechercher une sortie (durée, distance)") { ouvrir("Rechercher une sortie") { ecranRecherche() } })
            addView(boutonSecondaire(ctx, "⚖ Comparer deux sorties") { ouvrir("Choisir la 1re sortie") { ecranChoix(null) } })

            // Carte des sorties
            addView(titreSection(ctx, "Carte de mes sorties"))
            addView(carteToutesSorties(courses, plein = false))

            addView(titreSection(ctx, "Kilomètres par semaine"))
            val c1 = carte(ctx)
            val semaines = (7 downTo 0).map { lun.minusWeeks(it.toLong()) }
            val kmSem = semaines.map { s -> courses.filter { lundi(it.jour) == s }.sumOf { it.distanceM } / 1000 }
            c1.addView(Barres(ctx, kmSem, semaines.map { Format.court(it) }, Couleurs.ACCENT))
            val moy4 = kmSem.takeLast(5).dropLast(1).average()
            c1.addView(texte(ctx, "Moyenne des 4 semaines précédentes : ${Format.nombre(moy4)} km. Pour une reprise, augmente d'environ 10 % par semaine au maximum.", 12f, Couleurs.SOUS))
            addView(c1)

            // Ce que je peux tenir
            addView(titreSection(ctx, "Tes repères (${reglages.periodeJours} jours)"))
            val c2 = carte(ctx)
            courses.maxByOrNull { it.distanceM }?.let { c2.addView(ligne(ctx, "Plus longue distance", Format.km(it.distanceM) + "  (" + Format.jour(it.debut) + ")")) }
            courses.maxByOrNull { it.dureeS }?.let { c2.addView(ligne(ctx, "Plus longue durée", Format.duree(it.dureeS) + "  (" + Format.jour(it.debut) + ")")) }
            courses.filter { it.distanceM >= 3000 && it.allureSkm > 0 }.minByOrNull { it.allureSkm }?.let {
                c2.addView(ligne(ctx, "Meilleure allure (≥ 3 km)", Format.allure(it.allureSkm)))
            }
            val avecFc = courses.mapNotNull { s -> val st = Calculs.stats(s, z); if (st.fcMoy > 0) s to st else null }
            if (avecFc.isNotEmpty()) {
                val z2 = avecFc.sumOf { it.second.zonesS[1] + it.second.zonesS[2] }
                val tot = avecFc.sumOf { it.second.zonesS.sum() }.coerceAtLeast(1)
                c2.addView(ligne(ctx, "Temps en zones 1-2 (facile)", "${z2 * 100 / tot} %", if (z2 * 100 / tot >= 70) Couleurs.VERT else Couleurs.ORANGE))
                c2.addView(texte(ctx, "Repère : environ 80 % du temps en endurance facile, 20 % en intensité.", 12f, Couleurs.SOUS))
            }
            addView(c2)

            // Évolution paramètre par paramètre
            if (courses.size >= 2) {
                addView(titreSection(ctx, "Évolution de mes sorties"))
                addView(carteEvolution(courses, z))
                addView(titreSection(ctx, "Dernière sortie vs tes habitudes"))
                addView(carteEtoileDerniere(courses, z))
            }

            // Efficacité
            val eff = courses.filter { it.distanceM > 1000 }.mapNotNull { s ->
                val st = Calculs.stats(s, z)
                if (st.fcMoy > 0) s to (s.distanceM / (s.dureeS / 60.0)) / st.fcMoy * 100 else null
            }.sortedBy { it.first.debut }
            if (eff.size >= 2) {
                addView(titreSection(ctx, "Efficacité cardio"))
                val c3 = carte(ctx)
                c3.addView(
                    Courbe(ctx, eff.map { it.first.debut.toDouble() }, eff.map { it.second }, Couleurs.ACCENT,
                        etiquetteX = { Format.court(java.time.Instant.ofEpochMilli(it.toLong()).atZone(java.time.ZoneId.systemDefault()).toLocalDate()) })
                )
                c3.addView(texte(ctx, "Mètres parcourus par battement de cœur (×100). Si la courbe monte, tu cours plus vite pour le même effort cardiaque : ta forme progresse.", 12f, Couleurs.SOUS))
                addView(c3)
            }

            // Zones cumulées
            if (avecFc.isNotEmpty()) {
                addView(titreSection(ctx, "Répartition des zones (toutes sorties)"))
                val cz = carte(ctx)
                val tz = IntArray(6)
                avecFc.forEach { (_, st) -> for (i in 0..5) tz[i] += st.zonesS[i] }
                cz.addView(barreZones(ctx, tz))
                addView(cz)
            }

            addView(titreSection(ctx, "Sorties"))
            courses.forEach { addView(carteSeance(it, z)) }
        }
    }

    // ---------------------------------------------------------------- Muscu

    private fun ecranMuscu(): View {
        bloquage()?.let { return it }
        val d = donnees!!
        val z = Zones.de(reglages, d)
        val muscu = d.seances.filter { it.categorie == Cat.MUSCU }
        val autres = d.seances.filter { it.categorie == Cat.AUTRE }
        return page {
            val ctx = this@MainActivity
            if (chargement) addView(carteAvancement())
            if (muscu.isEmpty()) {
                val c = carte(ctx)
                c.addView(texte(ctx, "Pas encore de séance de muscu", 16f, Couleurs.TEXTE, gras = true))
                c.addView(texte(ctx, "Sur la montre, lance « Musculation », « Renforcement », « Poids du corps » ou « HIIT ». Ici tu verras la durée, le cardio et la charge, et tu pourras noter tes exercices, séries et charges dans chaque séance.", 14f, Couleurs.SOUS))
                addView(c)
            } else {
                addView(titreSection(ctx, "Cette semaine"))
                val lun = lundi(LocalDate.now())
                val sem = muscu.filter { !it.jour.isBefore(lun) }
                addView(
                    rangee(
                        ctx,
                        tuile(ctx, sem.size.toString(), "séances", Couleurs.ACCENT),
                        tuile(ctx, Format.duree(sem.sumOf { it.dureeS }), "de muscu"),
                        tuile(ctx, sem.sumOf { Calculs.stats(it, z).trimp }.roundToInt().toString(), "charge")
                    )
                )
                addView(titreSection(ctx, "Minutes de muscu par semaine"))
                val c1 = carte(ctx)
                val semaines = (7 downTo 0).map { lun.minusWeeks(it.toLong()) }
                c1.addView(Barres(ctx, semaines.map { s -> muscu.filter { lundi(it.jour) == s }.sumOf { it.dureeS } / 60.0 }, semaines.map { Format.court(it) }, Couleurs.VIOLET))
                addView(c1)

                addView(titreSection(ctx, "Récupération entre les séries"))
                val c2 = carte(ctx)
                val dernieres = muscu.take(6).mapNotNull { s -> val st = Calculs.stats(s, z); if (st.fcMoy > 0) s to st else null }
                if (dernieres.isEmpty()) c2.addView(texte(ctx, "Pas de cardio enregistré pendant tes séances.", 13f, Couleurs.SOUS))
                dernieres.forEach { (s, st) -> c2.addView(ligne(ctx, Format.jour(s.debut), "moy ${st.fcMoy} · max ${st.fcMax} bpm")) }
                c2.addView(texte(ctx, "Une FC moyenne qui baisse à séance égale montre que tu récupères mieux entre les séries.", 12f, Couleurs.SOUS))
                addView(c2)

                addView(titreSection(ctx, "Séances"))
                muscu.forEach { addView(carteSeance(it, z)) }
            }
            if (autres.isNotEmpty()) {
                addView(titreSection(ctx, "Autres activités"))
                autres.take(10).forEach { addView(carteSeance(it, z)) }
            }
        }
    }

    // ---------------------------------------------------------------- Récupération

    private fun ecranRecup(): View {
        bloquage()?.let { return it }
        val d = donnees!!
        val z = Zones.de(reglages, d)
        return page {
            val ctx = this@MainActivity
            if (chargement) addView(carteAvancement())
            addView(titreSection(ctx, "Forme du jour"))
            addView(carteForme(Calculs.forme(d, z), detaille = true))

            // Poids
            addView(titreSection(ctx, "Poids"))
            addView(carteResumePoids(d))

            // FC de repos
            addView(titreSection(ctx, "FC de repos (30 jours)"))
            val c1 = carte(ctx)
            val rj = Calculs.parJour(d.repos).toSortedMap().filterKeys { it.isAfter(LocalDate.now().minusDays(31)) }
            if (rj.isEmpty()) c1.addView(texte(ctx, "Pas de FC de repos reçue. Vérifie que la mesure cardio 24 h/24 est activée sur la montre et que Zepp envoie « Fréquence cardiaque au repos » à Health Connect.", 13f, Couleurs.SOUS))
            else {
                val ref = Calculs.fcReposReference(d)
                c1.addView(ligne(ctx, "Dernière valeur", "${rj.values.last().roundToInt()} bpm", Couleurs.ROUGE))
                c1.addView(ligne(ctx, "Référence (médiane 14 j)", if (ref > 0) "$ref bpm" else "—"))
                c1.addView(Courbe(ctx, rj.keys.map { it.toEpochDay().toDouble() }, rj.values.toList(), Couleurs.ROUGE,
                    etiquetteX = { Format.court(LocalDate.ofEpochDay(it.toLong())) }, ligneRef = if (ref > 0) ref.toDouble() else null))
                c1.addView(texte(ctx, "Une FC de repos qui monte de 5 bpm ou plus au-dessus de ta référence signale souvent fatigue, manque de sommeil ou maladie qui arrive.", 12f, Couleurs.SOUS))
            }
            addView(c1)

            // VFC
            val vj = Calculs.parJour(d.vfc).toSortedMap().filterKeys { it.isAfter(LocalDate.now().minusDays(31)) }
            addView(titreSection(ctx, "Variabilité cardiaque (VFC)"))
            val c2 = carte(ctx)
            if (vj.isEmpty()) c2.addView(texte(ctx, "Pas de VFC reçue de Zepp pour l'instant (selon les versions, Zepp ne l'envoie pas toujours à Health Connect).", 13f, Couleurs.SOUS))
            else {
                c2.addView(ligne(ctx, "Dernière valeur", "${vj.values.last().roundToInt()} ms", Couleurs.BLEU))
                c2.addView(Courbe(ctx, vj.keys.map { it.toEpochDay().toDouble() }, vj.values.toList(), Couleurs.BLEU,
                    etiquetteX = { Format.court(LocalDate.ofEpochDay(it.toLong())) }))
                c2.addView(texte(ctx, "Plus la VFC est haute par rapport à ton habitude, mieux tu es récupéré.", 12f, Couleurs.SOUS))
            }
            addView(c2)

            // Sommeil
            addView(titreSection(ctx, "Sommeil"))
            val c3 = carte(ctx)
            val derniere = d.nuits.lastOrNull()
            if (derniere == null) c3.addView(texte(ctx, "Pas de nuit reçue. Porte la montre la nuit et vérifie que Zepp envoie le sommeil à Health Connect.", 13f, Couleurs.SOUS))
            else {
                c3.addView(texte(ctx, "Nuit du " + Format.jour(derniere.debut).lowercase() + " : " + Format.heure(derniere.debut) + " → " + Format.heure(derniere.fin), 14f, Couleurs.TEXTE, gras = true))
                c3.addView(ligne(ctx, "Temps de sommeil", Format.duree(derniere.sommeilS), Couleurs.ACCENT))
                if (derniere.profondS + derniere.paradoxalS + derniere.legerS > 0) {
                    val tot = derniere.sommeilS.coerceAtLeast(1)
                    c3.addView(ligne(ctx, "Profond", Format.duree(derniere.profondS) + "  (" + derniere.profondS * 100 / tot + " %)"))
                    c3.addView(ligne(ctx, "Paradoxal (REM)", Format.duree(derniere.paradoxalS) + "  (" + derniere.paradoxalS * 100 / tot + " %)"))
                    c3.addView(ligne(ctx, "Léger", Format.duree(derniere.legerS)))
                }
                if (derniere.eveilS > 0) c3.addView(ligne(ctx, "Éveils", Format.duree(derniere.eveilS)))
                val nuits = d.nuits.takeLast(14)
                val b = Barres(ctx, nuits.map { it.sommeilS / 3600.0 }, nuits.map { it.jour.dayOfMonth.toString() }, Couleurs.ACCENT)
                b.couleurs = nuits.map { if (it.sommeilS < 6 * 3600) Couleurs.ORANGE else Couleurs.ACCENT }
                c3.addView(texte(ctx, "\nHeures de sommeil (14 dernières nuits)", 13f, Couleurs.SOUS))
                c3.addView(b)
                val moy7 = d.nuits.takeLast(7).map { it.sommeilS }.average()
                c3.addView(ligne(ctx, "Moyenne 7 nuits", Format.duree(moy7.roundToInt())))
            }
            addView(c3)

            d.vo2.lastOrNull()?.let {
                addView(titreSection(ctx, "VO2 max"))
                val c4 = carte(ctx)
                c4.addView(ligne(ctx, "Dernière estimation", Format.nombre(it.valeur) + " ml/kg/min", Couleurs.ACCENT))
                c4.addView(ligne(ctx, "VMA approximative", Format.nombre(it.valeur / 3.5) + " km/h"))
                addView(c4)
            }
        }
    }

    // ---------------------------------------------------------------- Poids

    /** Toutes les pesées : saisies dans l'appli + balance / Zepp via Health Connect. */
    private fun toutesPesees(d: Donnees?): List<Pair<Mesure, Boolean>> =
        (pesees.liste().map { it to true } + (d?.poidsHc ?: emptyList()).map { it to false }).sortedBy { it.first.temps }

    private fun ecartPoids(l: List<Pair<Mesure, Boolean>>, jours: Int): Double? {
        val dernier = l.lastOrNull()?.first ?: return null
        val ref = l.lastOrNull { it.first.temps <= dernier.temps - jours * 86400000L }?.first ?: return null
        return dernier.valeur - ref.valeur
    }

    private fun kgSigne(v: Double): String = (if (v > 0) "+" else if (v < 0) "−" else "") + Format.nombre(kotlin.math.abs(v)) + " kg"

    private fun carteResumePoids(d: Donnees?): View {
        val c = carte(this)
        val l = toutesPesees(d)
        val dernier = l.lastOrNull()?.first
        if (dernier == null) {
            c.addView(texte(this, "Aucune pesée pour l'instant. Note ton poids pour suivre son évolution.", 14f, Couleurs.SOUS))
        } else {
            c.addView(ligne(this, "Dernier poids (" + Format.jour(dernier.temps) + ")", Format.nombre(dernier.valeur) + " kg", Couleurs.ACCENT))
            ecartPoids(l, 7)?.let { c.addView(ligne(this, "Sur 7 jours", kgSigne(it))) }
            ecartPoids(l, 30)?.let { c.addView(ligne(this, "Sur 30 jours", kgSigne(it))) }
        }
        c.addView(bouton(this, "Noter mon poids / voir le suivi") { ouvrir("Suivi du poids") { ecranPoids() } })
        return c
    }

    private fun ecranPoids(): View = page {
        val ctx = this@MainActivity
        val d = donnees
        retour()

        // Saisie
        addView(titreSection(ctx, "Nouvelle pesée"))
        val cs = carte(ctx)
        var date = LocalDate.now()
        val ligneSaisie = LinearLayout(ctx)
        ligneSaisie.orientation = LinearLayout.HORIZONTAL
        ligneSaisie.gravity = Gravity.CENTER_VERTICAL
        val champ = EditText(ctx)
        champ.hint = "ex. 74,5"
        champ.setHintTextColor(Couleurs.SOUS)
        champ.setTextColor(Couleurs.TEXTE)
        champ.textSize = 22f
        champ.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        champ.keyListener = android.text.method.DigitsKeyListener.getInstance("0123456789.,")
        champ.background = fond(Couleurs.CARTE2, dpf(10f))
        champ.setPadding(dp(12), dp(10), dp(12), dp(10))
        champ.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        ligneSaisie.addView(champ)
        ligneSaisie.addView(texte(ctx, "  kg", 18f, Couleurs.SOUS))
        cs.addView(ligneSaisie)
        val dateTxt = texte(ctx, "📅 Aujourd'hui (toucher pour changer)", 14f, Couleurs.ACCENT)
        dateTxt.setPadding(0, dp(10), 0, dp(4))
        dateTxt.setOnClickListener {
            DatePickerDialog(ctx, { _, a, m, j ->
                date = LocalDate.of(a, m + 1, j)
                dateTxt.text = "📅 " + (if (date == LocalDate.now()) "Aujourd'hui" else Format.dateCourte(date)) + " (toucher pour changer)"
            }, date.year, date.monthValue - 1, date.dayOfMonth).show()
        }
        cs.addView(dateTxt)
        cs.addView(bouton(ctx, "Enregistrer") {
            val kg = champ.text.toString().replace(',', '.').trim().toDoubleOrNull()
            if (kg == null || kg < 30 || kg > 250) {
                Toast.makeText(ctx, "Indique un poids entre 30 et 250 kg", Toast.LENGTH_SHORT).show()
            } else {
                val heure = if (date == LocalDate.now()) LocalTime.now() else LocalTime.of(8, 0)
                pesees.ajouter(date.atTime(heure).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(), kg)
                Toast.makeText(ctx, "Poids enregistré : " + Format.nombre(kg) + " kg", Toast.LENGTH_SHORT).show()
                dessiner()
            }
        })
        cs.addView(texte(ctx, "Conseil : pèse-toi le matin au réveil, à jeun, toujours dans les mêmes conditions. Une seule pesée par jour est gardée (la dernière).", 12f, Couleurs.SOUS))
        addView(cs)

        val l = toutesPesees(d)
        if (l.isEmpty()) return@page

        // Bilan
        addView(titreSection(ctx, "Évolution"))
        val cb = carte(ctx)
        val dernier = l.last().first
        cb.addView(ligne(ctx, "Dernier poids", Format.nombre(dernier.valeur) + " kg", Couleurs.ACCENT))
        ecartPoids(l, 7)?.let { cb.addView(ligne(ctx, "Sur 7 jours", kgSigne(it))) }
        ecartPoids(l, 30)?.let { cb.addView(ligne(ctx, "Sur 30 jours", kgSigne(it))) }
        if (l.size >= 2) cb.addView(ligne(ctx, "Depuis le " + Format.jour(l.first().first.temps).lowercase(), kgSigne(dernier.valeur - l.first().first.valeur)))
        cb.addView(ligne(ctx, "Plus bas / plus haut", Format.nombre(l.minOf { it.first.valeur }) + " / " + Format.nombre(l.maxOf { it.first.valeur }) + " kg"))
        if (l.size >= 7) {
            val moy7 = l.takeLast(7).map { it.first.valeur }.average()
            cb.addView(ligne(ctx, "Moyenne des 7 dernières pesées", Format.nombre(moy7) + " kg"))
        }
        if (reglages.tailleCm > 0) {
            val m = reglages.tailleCm / 100.0
            val imc = dernier.valeur / (m * m)
            val (txt, col) = when {
                imc < 18.5 -> "insuffisance pondérale" to Couleurs.ORANGE
                imc < 25 -> "corpulence normale" to Couleurs.VERT
                imc < 30 -> "surpoids" to Couleurs.ORANGE
                else -> "obésité" to Couleurs.ROUGE
            }
            cb.addView(ligne(ctx, "IMC", Format.nombre(imc) + " ($txt)", col))
        }
        if (reglages.objectifPoids > 0) {
            val reste = reglages.objectifPoids - dernier.valeur
            cb.addView(ligne(ctx, "Objectif " + Format.nombre(reglages.objectifPoids) + " kg", if (kotlin.math.abs(reste) < 0.25) "atteint ✓" else "encore " + kgSigne(reste),
                if (kotlin.math.abs(reste) < 0.25) Couleurs.VERT else Couleurs.TEXTE))
        }
        val recents = l.filter { it.first.temps >= System.currentTimeMillis() - 365L * 86400000 }
        if (recents.size >= 2) {
            cb.addView(Courbe(ctx, recents.map { it.first.jour.toEpochDay().toDouble() }, recents.map { it.first.valeur }, Couleurs.ACCENT,
                etiquetteX = { Format.court(LocalDate.ofEpochDay(it.toLong())) }, hauteurDp = 190,
                ligneRef = if (reglages.objectifPoids > 0) reglages.objectifPoids else null))
            if (reglages.objectifPoids > 0) cb.addView(texte(ctx, "Pointillés : ton objectif.", 12f, Couleurs.SOUS))
        }
        if (reglages.tailleCm == 0) cb.addView(texte(ctx, "Indique ta taille dans Réglages pour voir ton IMC, et un objectif de poids si tu en as un.", 12f, Couleurs.SOUS))
        addView(cb)

        // Historique
        addView(titreSection(ctx, "Historique"))
        val ch = carte(ctx)
        l.reversed().take(30).forEach { (m, manuel) ->
            val r = LinearLayout(ctx)
            r.orientation = LinearLayout.HORIZONTAL
            r.gravity = Gravity.CENTER_VERTICAL
            r.setPadding(0, dp(6), 0, dp(6))
            val a = texte(ctx, Format.jour(m.temps) + (if (manuel) "" else "  · balance"), 14f, Couleurs.SOUS)
            a.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            r.addView(a)
            r.addView(texte(ctx, Format.nombre(m.valeur) + " kg", 15f, Couleurs.TEXTE, gras = true))
            if (manuel) {
                val x = texte(ctx, "  ✕", 16f, Couleurs.ROUGE, gras = true)
                x.setPadding(dp(14), 0, dp(4), 0)
                x.setOnClickListener {
                    AlertDialog.Builder(ctx)
                        .setTitle("Supprimer cette pesée ?")
                        .setMessage(Format.jour(m.temps) + " : " + Format.nombre(m.valeur) + " kg")
                        .setPositiveButton("Supprimer") { _, _ -> pesees.supprimer(m.temps); dessiner() }
                        .setNegativeButton("Annuler", null)
                        .show()
                }
                r.addView(x)
            }
            ch.addView(r)
        }
        addView(ch)
    }

    // ---------------------------------------------------------------- Cartes des parcours

    private val palette = intArrayOf(
        0xFF00C2A8.toInt(), 0xFFFF9800.toInt(), 0xFF2196F3.toInt(), 0xFFE91E63.toInt(),
        0xFF8BC34A.toInt(), 0xFF9C6ADE.toInt(), 0xFFFFEB3B.toInt(), 0xFF00BCD4.toInt()
    )

    private fun point(couleur: Int): GradientDrawable {
        val g = GradientDrawable()
        g.shape = GradientDrawable.OVAL
        g.setColor(couleur)
        g.setStroke(dp(2), 0xFFFFFFFF.toInt())
        g.setSize(dp(14), dp(14))
        return g
    }

    private fun repere(m: MapView, lat: Double, lon: Double, couleur: Int, titre: String) {
        val mk = Marker(m)
        mk.position = GeoPoint(lat, lon)
        mk.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
        mk.icon = point(couleur)
        mk.title = titre
        m.overlays.add(mk)
    }

    /** Carte d'une seule sortie, avec départ (vert) et arrivée (rouge). */
    private fun carteParcours(s: Seance, d: Donnees?): View {
        val c = carte(this)
        val t = traces.lire(s.id)
        if (t == null) {
            if (d?.parcoursAAutoriser?.contains(s.id) == true) {
                c.addView(texte(this, "Health Connect demande ton accord pour montrer le parcours de cette sortie.", 14f, Couleurs.SOUS))
                c.addView(bouton(this, "Autoriser l'accès au parcours") {
                    idParcoursDemande = s.id
                    try { demandeParcours.launch(s.id) } catch (e: Exception) { Toast.makeText(this, "Demande impossible", Toast.LENGTH_SHORT).show() }
                })
            } else {
                c.addView(texte(this, "Pas de parcours GPS reçu pour cette sortie. Vérifie dans Réglages que la lecture des parcours est autorisée, ou importe le fichier GPX de la sortie (export depuis Zepp, Strava…).", 13f, Couleurs.SOUS))
            }
            c.addView(boutonSecondaire(this, "Importer un fichier GPX") { idGpx = s.id; choixGpx.launch(arrayOf("*/*")) })
            return c
        }
        val m = Carte.creer(this, dansDefilement = true)
        m.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(320))
        Carte.ligne(m, t, Couleurs.ACCENT, dpf(5f))
        repere(m, t.lat[0], t.lon[0], Couleurs.VERT, "Départ")
        repere(m, t.lat[t.taille - 1], t.lon[t.taille - 1], Couleurs.ROUGE, "Arrivée")
        Carte.cadrer(m, Carte.points(t))
        cartes.add(m)
        c.addView(m)
        val (plus, moins) = t.denivele()
        c.addView(
            rangee(
                this,
                tuile(this, Format.nombre(t.distanceM() / 1000, 2), "km (GPS)", Couleurs.ACCENT),
                tuile(this, if (t.alt != null) "+$plus m" else "—", "dénivelé +", Couleurs.ORANGE),
                tuile(this, if (t.alt != null) "−$moins m" else "—", "dénivelé −", Couleurs.BLEU)
            )
        )
        c.addView(texte(this, "Point vert : départ · point rouge : arrivée. Pince pour zoomer.", 12f, Couleurs.SOUS))
        c.addView(boutonSecondaire(this, "Remplacer par un fichier GPX") { idGpx = s.id; choixGpx.launch(arrayOf("*/*")) })
        return c
    }

    /** Import de plusieurs GPX (ou d'une archive .zip) : chaque fichier est rattaché à la sortie de même date et heure. */
    private fun importerGroupe(uris: List<Uri>) {
        val d = donnees
        if (d == null) { Toast.makeText(this, "Lis d'abord tes données (⟳)", Toast.LENGTH_SHORT).show(); return }
        val vue = LinearLayout(this)
        vue.orientation = LinearLayout.VERTICAL
        vue.setPadding(dp(22), dp(16), dp(22), dp(8))
        val msg = texte(this, "Préparation…", 14f, 0xFF333333.toInt())
        val barre = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        barre.max = uris.size
        vue.addView(msg); vue.addView(barre)
        val dialogue = AlertDialog.Builder(this).setTitle("Import des parcours GPX").setView(vue).setCancelable(false).show()
        lifecycleScope.launch {
            val bilan = withContext(Dispatchers.IO) {
                val res = ArrayList<String>()
                var importes = 0; var deja = 0; var orphelins = 0; var illisibles = 0
                fun traiter(nom: String, flux: java.io.InputStream, rang: String) {
                    runOnUiThread { msg.text = "$rang : lecture de $nom…" }
                    val (t, t0) = try { Traces.lireGpx(flux) } catch (e: Exception) { null to null }
                    if (t == null) { illisibles++; res.add("✗ $nom : aucun point GPS"); return }
                    val s = t0?.let { h ->
                        d.seances.filter { h in (it.debut - 15 * 60000)..(it.fin + 15 * 60000) }.minByOrNull { kotlin.math.abs(it.debut - h) }
                            ?: d.seances.filter { kotlin.math.abs(it.debut - h) < 2 * 3600000L }.minByOrNull { kotlin.math.abs(it.debut - h) }
                    }
                    when {
                        s == null -> { orphelins++; res.add("? $nom : aucune sortie à cette date" + (t0?.let { " (" + Format.jourHeure(it) + ")" } ?: " (fichier sans heure)")) }
                        traces.existe(s.id) -> { deja++; res.add("= " + Format.jour(s.debut) + " : parcours déjà présent") }
                        else -> {
                            traces.ecrire(s.id, t); importes++
                            runOnUiThread { msg.text = "$rang : sortie du " + Format.jour(s.debut).lowercase() + " trouvée ✓" }
                            res.add("✓ " + Format.jour(s.debut) + " : " + s.nom)
                        }
                    }
                }
                uris.forEachIndexed { i, uri ->
                    val rang = "Fichier ${i + 1} sur ${uris.size}"
                    val nom = nomFichier(uri)
                    try {
                        contentResolver.openInputStream(uri)?.use { brut ->
                            when {
                                nom.lowercase().endsWith(".zip") -> {
                                    val z = java.util.zip.ZipInputStream(brut)
                                    var e = z.nextEntry
                                    var n = 0
                                    while (e != null) {
                                        val en = e.name.lowercase()
                                        if (!e.isDirectory && (en.endsWith(".gpx") || en.endsWith(".gpx.gz"))) {
                                            n++
                                            val contenuEntree = z.readBytes()
                                            val f = if (en.endsWith(".gz")) java.util.zip.GZIPInputStream(contenuEntree.inputStream()) else contenuEntree.inputStream()
                                            traiter(e.name.substringAfterLast('/'), f, "$rang (archive, GPX n° $n)")
                                        }
                                        e = z.nextEntry
                                    }
                                    if (n == 0) res.add("✗ $nom : aucun fichier GPX dans l'archive")
                                }
                                nom.lowercase().endsWith(".gz") -> traiter(nom, java.util.zip.GZIPInputStream(brut), rang)
                                else -> traiter(nom, brut, rang)
                            }
                        }
                    } catch (ex: Exception) { illisibles++; res.add("✗ $nom : fichier illisible") }
                    runOnUiThread { barre.progress = i + 1 }
                }
                "Importés : $importes · déjà présents : $deja · sans sortie : $orphelins · illisibles : $illisibles\n\n" + res.joinToString("\n")
            }
            dialogue.dismiss()
            AlertDialog.Builder(this@MainActivity).setTitle("Import terminé").setMessage(bilan).setPositiveButton("OK", null).show()
            dessiner()
        }
    }

    private fun nomFichier(uri: Uri): String {
        try {
            contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) return c.getString(0) ?: "fichier"
            }
        } catch (e: Exception) { }
        return uri.lastPathSegment ?: "fichier"
    }

    private fun boutonImportGroupe(): View = boutonSecondaire(this, "Importer plusieurs GPX (ou une archive .zip)") {
        choixGpxGroupe.launch(arrayOf("*/*"))
    }

    /** Toutes les sorties sur une même carte ; toucher un parcours affiche ses infos. */
    private fun carteToutesSorties(courses: List<Seance>, plein: Boolean): View {
        val avec = courses.mapNotNull { s -> traces.lire(s.id)?.let { s to it } }
        val c = carte(this)
        if (avec.isEmpty()) {
            c.addView(texte(this, "Aucun parcours GPS pour l'instant. Autorise la lecture des parcours, puis touche ⟳ après ta prochaine sortie synchronisée dans Zepp. Tu peux aussi importer un GPX depuis le détail d'une sortie.", 13f, Couleurs.SOUS))
            c.addView(bouton(this, "Autoriser la lecture des parcours") { demandeAutorisations.launch(setOf(sante.permissionParcours)) })
            c.addView(boutonImportGroupe())
            return c
        }
        val m = Carte.creer(this, dansDefilement = !plein)
        val info = texte(this, "Touche un parcours pour voir la sortie.", 14f, Couleurs.TEXTE)
        var choisie: Seance? = null
        val voir = bouton(this, "Voir cette sortie") { choisie?.let { s -> ouvrir(s.nom) { ecranDetail(s) } } }
        voir.visibility = View.GONE
        val lignes = ArrayList<Pair<Polyline, Int>>()
        avec.reversed().forEachIndexed { i, (s, t) ->
            val couleur = palette[i % palette.size]
            val p = Carte.ligne(m, t, couleur, dpf(4f))
            lignes.add(p to couleur)
            p.setOnClickListener { poly, carteVue, _ ->
                lignes.forEach { (l, col) -> l.outlinePaint.color = col; l.outlinePaint.strokeWidth = dpf(4f) }
                poly.outlinePaint.color = 0xFFFFFFFF.toInt()
                poly.outlinePaint.strokeWidth = dpf(7f)
                carteVue.overlays.remove(poly); carteVue.overlays.add(poly)
                carteVue.invalidate()
                choisie = s
                val km = if (s.distanceM > 200) s.distanceM else t.distanceM()
                info.text = Format.jourHeure(s.debut) + "\n" + Format.km(km) + " · " + Format.duree(s.dureeS) +
                        (if (s.allureSkm > 0) " · " + Format.allure(s.allureSkm) else "")
                voir.visibility = View.VISIBLE
                true
            }
        }
        Carte.cadrer(m, avec.flatMap { Carte.points(it.second) })
        cartes.add(m)
        if (plein) {
            val cadre = LinearLayout(this)
            cadre.orientation = LinearLayout.VERTICAL
            cadre.setPadding(dp(14), 0, dp(14), dp(10))
            cadre.addView(boutonSecondaire(this, "← Retour") { onBackPressedDispatcher.onBackPressed() })
            m.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            cadre.addView(m)
            val bas = carte(this)
            bas.addView(texte(this, "${avec.size} parcours sur ${courses.size} sorties", 12f, Couleurs.SOUS))
            bas.addView(info); bas.addView(voir)
            cadre.addView(bas)
            return cadre
        }
        m.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(320))
        c.addView(m)
        c.addView(texte(this, "${avec.size} parcours sur ${courses.size} sorties · chaque couleur est une sortie", 12f, Couleurs.SOUS))
        c.addView(info)
        c.addView(voir)
        c.addView(boutonSecondaire(this, "Ouvrir la carte en plein écran") {
            ouvrir("Carte de mes sorties") { carteToutesSorties(courses, plein = true) }
        })
        if (avec.size < courses.size) {
            c.addView(texte(this, "${courses.size - avec.size} sortie(s) sans parcours : importe leurs fichiers GPX d'un coup, l'appli les rattache par date et heure.", 12f, Couleurs.SOUS))
            c.addView(boutonImportGroupe())
        }
        return c
    }

    // ---------------------------------------------------------------- Détail d'une séance

    private fun ecranDetail(s: Seance): View {
        val d = donnees
        val z = Zones.de(reglages, d)
        val st = Calculs.stats(s, z)
        return page {
            val ctx = this@MainActivity
            retour()
            addView(texte(ctx, Format.jourHeure(s.debut), 15f, Couleurs.SOUS))
            addView(
                rangee(
                    ctx,
                    tuile(ctx, Format.chrono(s.dureeS), "durée"),
                    tuile(ctx, if (s.distanceM > 200) Format.nombre(s.distanceM / 1000, 2) else "—", "km", Couleurs.ACCENT),
                    tuile(ctx, if (s.categorie == Cat.COURSE && s.allureSkm > 0) Format.allure(s.allureSkm).replace("/km", "") else s.kcal.roundToInt().toString(),
                        if (s.categorie == Cat.COURSE && s.allureSkm > 0) "allure /km" else "kcal")
                )
            )
            addView(
                rangee(
                    ctx,
                    tuile(ctx, if (st.fcMoy > 0) st.fcMoy.toString() else "—", "FC moy", Couleurs.ROUGE),
                    tuile(ctx, if (st.fcMax > 0) st.fcMax.toString() else "—", "FC max", Couleurs.ROUGE),
                    tuile(ctx, st.trimp.roundToInt().toString(), "charge", Couleurs.VIOLET)
                )
            )

            if (s.fc.size >= 2) {
                addView(titreSection(ctx, "Cardio pendant la séance"))
                val c = carte(ctx)
                c.addView(Courbe(ctx, s.t.map { it / 60.0 }, s.fc.map { it.toDouble() }, Couleurs.ROUGE, zones = z,
                    etiquetteX = { "${it.roundToInt()} min" }, hauteurDp = 200))
                addView(c)

                addView(titreSection(ctx, "Temps par zone"))
                val cz = carte(ctx)
                cz.addView(barreZones(ctx, st.zonesS))
                val dominante = (1..5).maxByOrNull { st.zonesS[it] } ?: 0
                cz.addView(texte(ctx, "\n" + lectureSeance(dominante, s), 13f, Couleurs.TEXTE))
                addView(cz)

                // Dérive cardiaque (course de plus de 20 min)
                if (s.categorie == Cat.COURSE && s.dureeS > 1200) {
                    val milieu = s.dureeS / 2
                    val a = s.fc.indices.filter { s.t[it] in 300 until milieu }.map { s.fc[it] }
                    val b = s.fc.indices.filter { s.t[it] >= milieu }.map { s.fc[it] }
                    if (a.isNotEmpty() && b.isNotEmpty()) {
                        val derive = (b.average() - a.average()) / a.average()
                        val cd = carte(ctx)
                        cd.addView(ligne(ctx, "Dérive cardiaque (2e moitié)", Format.pct(derive), if (derive > 0.05) Couleurs.ORANGE else Couleurs.VERT))
                        cd.addView(texte(ctx, if (derive > 0.05) "Ton cœur a nettement accéléré en 2e moitié à allure proche : fatigue, chaleur ou hydratation à surveiller. Sur une sortie d'endurance, c'est le signe que la durée était à ta limite du moment."
                        else "Cardio stable du début à la fin : cette durée est bien tenue, tu peux l'allonger progressivement.", 12f, Couleurs.SOUS))
                        addView(cd)
                    }
                }
            } else {
                val c = carte(ctx)
                c.addView(texte(ctx, "Pas de cardio enregistré pour cette séance.", 13f, Couleurs.SOUS))
                addView(c)
            }

            // Comparaison, défi, même parcours
            if (s.categorie == Cat.COURSE) {
                addView(titreSection(ctx, "Comparer et se défier"))
                val cc = carte(ctx)
                val courses = donnees?.seances?.filter { it.categorie == Cat.COURSE } ?: emptyList()
                val memes = courses.filter { memeParcours(s, it) }.sortedBy { it.dureeS }
                if (memes.size >= 2) {
                    val rang = memes.indexOfFirst { it.id == s.id } + 1
                    cc.addView(ligne(ctx, "Classement sur ce parcours", "$rang${if (rang == 1) "er" else "e"} sur ${memes.size}", if (rang == 1) Couleurs.VERT else Couleurs.TEXTE))
                    memes.forEachIndexed { i, m ->
                        val l = ligne(ctx, "${i + 1}. " + Format.jour(m.debut) + (if (m.id == s.id) "  ← celle-ci" else ""), Format.chrono(m.dureeS) + "  " + Format.allure(m.allureSkm),
                            if (m.id == s.id) Couleurs.ACCENT else Couleurs.TEXTE)
                        if (m.id != s.id) l.setOnClickListener { ouvrir("Comparaison") { ecranComparer(s, m) } }
                        cc.addView(l)
                    }
                    cc.addView(texte(ctx, "Touche une autre sortie du classement pour la comparer à celle-ci.", 12f, Couleurs.SOUS))
                } else cc.addView(texte(ctx, "Pas encore d'autre sortie sur ce même parcours.", 13f, Couleurs.SOUS))
                cc.addView(bouton(ctx, "⚖ Comparer avec une autre sortie") { ouvrir("Choisir la sortie à comparer") { ecranChoix(s) } })
                val estDefi = reglages.defiId == s.id
                cc.addView(boutonSecondaire(ctx, if (estDefi) "🏁 Défi en cours sur cette sortie (arrêter)" else "🏁 Me lancer un défi : battre cette sortie") {
                    if (estDefi) { reglages.defiId = ""; Toast.makeText(ctx, "Défi arrêté", Toast.LENGTH_SHORT).show() }
                    else {
                        reglages.defiId = s.id; reglages.defiDepuis = System.currentTimeMillis()
                        Toast.makeText(ctx, "Défi lancé : battre " + Format.chrono(s.dureeS), Toast.LENGTH_LONG).show()
                    }
                    dessiner()
                })
                addView(cc)
            }

            // Parcours GPS
            if (s.categorie == Cat.COURSE || traces.existe(s.id)) {
                addView(titreSection(ctx, "Parcours"))
                addView(carteParcours(s, d))
            }

            // Notes
            addView(titreSection(ctx, "Mes notes"))
            val cn = carte(ctx)
            val saisie = EditText(ctx)
            saisie.setText(reglages.note(s.id))
            saisie.hint = if (s.categorie == Cat.MUSCU) "Ex. : Squat 4×10 à 60 kg, Tractions 4×6…" else "Ressenti, parcours, douleur, météo…"
            saisie.setHintTextColor(Couleurs.SOUS)
            saisie.setTextColor(Couleurs.TEXTE)
            saisie.textSize = 15f
            saisie.minLines = 3
            saisie.gravity = Gravity.TOP
            saisie.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            saisie.background = fond(Couleurs.CARTE2, dpf(10f))
            saisie.setPadding(dp(10), dp(10), dp(10), dp(10))
            cn.addView(saisie)
            cn.addView(bouton(ctx, "Enregistrer la note") {
                reglages.setNote(s.id, saisie.text.toString().trim())
                Toast.makeText(ctx, "Note enregistrée", Toast.LENGTH_SHORT).show()
            })
            addView(cn)

            addView(texte(ctx, "\nType : ${Types.nom(s.type)} · source : ${s.origine}", 11f, Couleurs.SOUS))
        }
    }

    private fun lectureSeance(dominante: Int, s: Seance): String = when (dominante) {
        1 -> "Séance surtout en zone 1 : récupération active."
        2 -> if (s.categorie == Cat.COURSE) "Séance surtout en zone 2 : endurance fondamentale, idéale pour construire ton fond (et ménager une blessure)." else "Séance surtout en zone 2 : effort modéré et régulier."
        3 -> "Séance surtout en zone 3 : tempo. Exigeant sans être maximal ; à ne pas faire tous les jours."
        4 -> "Séance surtout en zone 4 : seuil. Effort dur, prévois une journée facile ensuite."
        5 -> "Séance surtout en zone 5 : très intense (VMA). Récupération indispensable derrière."
        else -> "Cardio surtout sous la zone 1."
    }

    // ---------------------------------------------------------------- Réglages

    // ---------------------------------------------------------------- Recherche, comparaison, défi

    private var rechDureeMin = 35
    private var rechDureeMax = 50
    private var rechDistMin = 0
    private var rechDistMax = 0
    private var rechTri = 0
    private var metriqueEvolution = "Vitesse"

    private fun distanceSortie(s: Seance, t: Trace?): Double = if (s.distanceM > 200) s.distanceM else t?.distanceM() ?: 0.0

    /** Deux sorties sur le même parcours : même départ et même arrivée (à 300 m), distance à 10 % près. */
    private fun memeParcours(a: Seance, b: Seance): Boolean {
        if (a.id == b.id) return true
        val ta = traces.lire(a.id); val tb = traces.lire(b.id)
        val da = distanceSortie(a, ta); val db = distanceSortie(b, tb)
        if (da <= 0 || db <= 0) return false
        val ratio = db / da
        return if (ta != null && tb != null) {
            ratio in 0.9..1.1 &&
                    Traces.distance(ta.lat[0], ta.lon[0], tb.lat[0], tb.lon[0]) < 300 &&
                    Traces.distance(ta.lat[ta.taille - 1], ta.lon[ta.taille - 1], tb.lat[tb.taille - 1], tb.lon[tb.taille - 1]) < 300
        } else ratio in 0.95..1.05
    }

    private fun ecartTemps(sec: Int): String = (if (sec < 0) "−" else "+") + Format.chrono(kotlin.math.abs(sec))

    /** Carte du défi : sortie à battre, tentatives depuis le lancement. */
    private fun carteDefi(courses: List<Seance>): View? {
        val ref = courses.firstOrNull { it.id == reglages.defiId } ?: return null
        val c = carte(this)
        c.addView(texte(this, "🏁 Battre ta sortie du " + Format.jour(ref.debut).lowercase(), 16f, Couleurs.TEXTE, gras = true))
        c.addView(ligne(this, "Temps à battre", Format.chrono(ref.dureeS), Couleurs.ACCENT))
        if (ref.distanceM > 200) c.addView(ligne(this, "Distance", Format.km(ref.distanceM)))
        if (ref.allureSkm > 0) c.addView(ligne(this, "Allure à tenir (au moins)", Format.allure(ref.allureSkm - 1)))
        val essais = courses.filter { it.debut > reglages.defiDepuis && it.id != ref.id && memeParcours(ref, it) }.sortedBy { it.debut }
        if (essais.isEmpty()) {
            c.addView(texte(this, "Pas encore de tentative. Refais ce parcours : la sortie sera reconnue toute seule (même départ, même arrivée, même distance) et comparée ici.", 13f, Couleurs.SOUS))
        } else {
            c.addView(texte(this, "\nTentatives", 13f, Couleurs.SOUS, gras = true))
            essais.forEach { e ->
                val d = e.dureeS - ref.dureeS
                val l = ligne(this, (if (d < 0) "✓ " else "✗ ") + Format.jour(e.debut), Format.chrono(e.dureeS) + "  (" + ecartTemps(d) + ")", if (d < 0) Couleurs.VERT else Couleurs.ROUGE)
                l.setOnClickListener { ouvrir("Comparaison") { ecranComparer(ref, e) } }
                c.addView(l)
            }
            val meilleur = essais.minByOrNull { it.dureeS }!!
            if (meilleur.dureeS < ref.dureeS) c.addView(pastille(this, "Défi réussi ! " + ecartTemps(meilleur.dureeS - ref.dureeS), Couleurs.VERT))
            else c.addView(pastille(this, "Encore " + Format.chrono(meilleur.dureeS - ref.dureeS) + " à gagner", Couleurs.ORANGE))
        }
        c.addView(boutonSecondaire(this, "Voir la sortie de référence") { ouvrir(ref.nom) { ecranDetail(ref) } })
        c.addView(boutonSecondaire(this, "Arrêter le défi") { reglages.defiId = ""; dessiner() })
        return c
    }

    /** Petite carte cliquable de sortie (pour les listes de choix). */
    private fun carteChoix(s: Seance, etiquette: String?, action: () -> Unit): View {
        val c = carte(this)
        val h = LinearLayout(this); h.orientation = LinearLayout.HORIZONTAL
        val n = texte(this, Format.jour(s.debut) + " · " + Format.heure(s.debut), 15f, Couleurs.TEXTE, gras = true)
        n.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        h.addView(n)
        etiquette?.let { h.addView(texte(this, it, 12f, Couleurs.ACCENT, gras = true)) }
        c.addView(h)
        val p = ArrayList<String>()
        p.add(Format.chrono(s.dureeS))
        if (s.distanceM > 200) p.add(Format.km(s.distanceM))
        if (s.allureSkm > 0) p.add(Format.allure(s.allureSkm))
        c.addView(texte(this, p.joinToString("  ·  "), 13f, Couleurs.SOUS))
        c.setOnClickListener { action() }
        return c
    }

    private fun ecranRecherche(): View {
        val d = donnees
        val courses = d?.seances?.filter { it.categorie == Cat.COURSE } ?: emptyList()
        val resultats = LinearLayout(this); resultats.orientation = LinearLayout.VERTICAL
        fun maj() {
            resultats.removeAllViews()
            var l = courses.filter { s ->
                val min = s.dureeS / 60.0
                val km = s.distanceM / 1000
                min >= rechDureeMin && (rechDureeMax == 0 || min <= rechDureeMax) &&
                        km >= rechDistMin / 2.0 && (rechDistMax == 0 || km <= rechDistMax / 2.0)
            }
            l = when (rechTri) {
                1 -> l.sortedBy { if (it.allureSkm > 0) it.allureSkm else Int.MAX_VALUE }
                2 -> l.sortedBy { it.dureeS }
                else -> l.sortedByDescending { it.debut }
            }
            resultats.addView(texte(this, if (l.isEmpty()) "\nAucune sortie ne correspond. Élargis les critères." else "\n${l.size} sortie(s) trouvée(s) :", 14f, Couleurs.TEXTE, gras = true))
            l.forEach { s ->
                resultats.addView(carteChoix(s, if (reglages.defiId == s.id) "🏁 défi" else null) { ouvrir(s.nom) { ecranDetail(s) } })
            }
            if (l.isNotEmpty()) resultats.addView(texte(this, "Touche une sortie : son détail permet de la comparer ou de te lancer le défi de la battre.", 12f, Couleurs.SOUS))
        }
        return page {
            val ctx = this@MainActivity
            retour()
            val c = carte(ctx)
            c.addView(reglageNombre("Durée minimum", { rechDureeMin }, 0, 600, 5, { "$it min" }) { rechDureeMin = it; maj() })
            c.addView(reglageNombre("Durée maximum", { rechDureeMax }, 0, 600, 5, { if (it == 0) "sans limite" else "$it min" }) { rechDureeMax = it; maj() })
            c.addView(reglageNombre("Distance minimum", { rechDistMin }, 0, 200, 1, { Format.nombre(it / 2.0) + " km" }) { rechDistMin = it; maj() })
            c.addView(reglageNombre("Distance maximum", { rechDistMax }, 0, 200, 1, { if (it == 0) "sans limite" else Format.nombre(it / 2.0) + " km" }) { rechDistMax = it; maj() })
            val tri = LinearLayout(ctx); tri.orientation = LinearLayout.HORIZONTAL
            val noms = listOf("Plus récentes", "Plus rapides", "Plus courtes")
            val boutons = ArrayList<TextView>()
            noms.forEachIndexed { i, n ->
                val b = texte(ctx, n, 13f, Couleurs.TEXTE, gras = true, centre = true)
                b.setPadding(0, dp(9), 0, dp(9))
                val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f); if (i > 0) lp.leftMargin = dp(6)
                b.layoutParams = lp
                boutons.add(b)
                b.setOnClickListener {
                    rechTri = i
                    boutons.forEachIndexed { j, bb ->
                        bb.background = fond(if (j == rechTri) Couleurs.ACCENT else Couleurs.CARTE2, dpf(10f))
                        bb.setTextColor(if (j == rechTri) 0xFF06201C.toInt() else Couleurs.TEXTE)
                    }
                    maj()
                }
                b.background = fond(if (i == rechTri) Couleurs.ACCENT else Couleurs.CARTE2, dpf(10f))
                b.setTextColor(if (i == rechTri) 0xFF06201C.toInt() else Couleurs.TEXTE)
                tri.addView(b)
            }
            c.addView(texte(ctx, "\nTrier par", 13f, Couleurs.SOUS))
            c.addView(tri)
            addView(c)
            addView(resultats)
            maj()
        }
    }

    /** Liste des sorties pour choisir avec quoi comparer (ref = null : choix de la 1re sortie). */
    private fun ecranChoix(ref: Seance?): View = page {
        val ctx = this@MainActivity
        retour()
        val courses = donnees?.seances?.filter { it.categorie == Cat.COURSE } ?: emptyList()
        if (ref == null) {
            addView(texte(ctx, "Choisis la première sortie :", 15f, Couleurs.TEXTE, gras = true))
            courses.forEach { s -> addView(carteChoix(s, null) { ouvrir("Choisir la 2e sortie") { ecranChoix(s) } }) }
            return@page
        }
        addView(texte(ctx, "Comparer la sortie du " + Format.jour(ref.debut).lowercase() + " avec :", 15f, Couleurs.TEXTE, gras = true))
        val autres = courses.filter { it.id != ref.id }
        val memes = autres.filter { memeParcours(ref, it) }
        if (memes.isNotEmpty()) {
            addView(titreSection(ctx, "Même parcours"))
            memes.forEach { s -> addView(carteChoix(s, "même parcours") { ouvrir("Comparaison") { ecranComparer(ref, s) } }) }
            addView(titreSection(ctx, "Autres sorties"))
        }
        autres.filter { it !in memes }.forEach { s -> addView(carteChoix(s, null) { ouvrir("Comparaison") { ecranComparer(ref, s) } }) }
    }

    /** Comparaison détaillée de deux sorties : étoile + tableau des écarts. */
    private fun ecranComparer(a0: Seance, b0: Seance): View {
        // A = la plus ancienne, B = la plus récente
        val a = if (a0.debut <= b0.debut) a0 else b0
        val b = if (a0.debut <= b0.debut) b0 else a0
        val z = Zones.de(reglages, donnees)
        val sa = Calculs.stats(a, z); val sb = Calculs.stats(b, z)
        val ta = traces.lire(a.id); val tb = traces.lire(b.id)
        val courses = donnees?.seances?.filter { it.categorie == Cat.COURSE } ?: listOf(a, b)
        return page {
            val ctx = this@MainActivity
            retour()
            val c = carte(ctx)
            c.addView(legende(ctx, "A : " + Format.jourHeure(a.debut) to Couleurs.BLEU, "B : " + Format.jourHeure(b.debut) to Couleurs.ACCENT))
            val v = valeursEtoile(courses, z, traces, listOf(listOf(a), listOf(b)))
            c.addView(Etoile(ctx, Comparaison.axesEtoile.map { Comparaison.metrique(it).court }, listOf(v[0] to Couleurs.BLEU, v[1] to Couleurs.ACCENT)))
            c.addView(texte(ctx, "Chaque branche est comparée à ta meilleure valeur sur la période (bord = ton maximum).", 12f, Couleurs.SOUS))
            addView(c)

            if (memeParcours(a, b)) {
                val d = b.dureeS - a.dureeS
                val cv = carte(ctx)
                cv.addView(texte(ctx, "Même parcours", 15f, Couleurs.TEXTE, gras = true))
                cv.addView(pastille(ctx, if (d < 0) "B est plus rapide de " + Format.chrono(-d) else if (d > 0) "B est plus lente de " + Format.chrono(d) else "Même temps", if (d <= 0) Couleurs.VERT else Couleurs.ORANGE))
                addView(cv)
            }

            addView(titreSection(ctx, "Paramètre par paramètre"))
            val ct = carte(ctx)
            val entete = LinearLayout(ctx); entete.orientation = LinearLayout.HORIZONTAL
            listOf("" to 1.4f, "A" to 1f, "B" to 1f, "Écart" to 0.9f).forEach { (t, w) ->
                val tv = texte(ctx, t, 12f, Couleurs.SOUS, gras = true); tv.gravity = if (t.isEmpty()) Gravity.START else Gravity.END
                tv.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, w); entete.addView(tv)
            }
            ct.addView(entete)
            var mieux = 0; var moins = 0
            val meme = memeParcours(a, b)
            Comparaison.metriques.forEach { m ->
                val sens = Comparaison.sens(m, meme)
                val va = m.valeur(a, sa, ta); val vb = m.valeur(b, sb, tb)
                if (va == null && vb == null) return@forEach
                val r = LinearLayout(ctx); r.orientation = LinearLayout.HORIZONTAL
                r.setPadding(0, dp(5), 0, dp(5))
                var ecart = "—"; var col = Couleurs.SOUS
                if (va != null && vb != null && va != 0.0) {
                    val pct = (vb - va) / va
                    ecart = Format.pct(pct)
                    if (sens != null && kotlin.math.abs(pct) >= 0.01) {
                        val bon = if (sens) pct > 0 else pct < 0
                        col = if (bon) Couleurs.VERT else Couleurs.ROUGE
                        if (bon) mieux++ else moins++
                    }
                }
                listOf(Triple(m.nom, 1.4f, Couleurs.SOUS), Triple(va?.let(m.format) ?: "—", 1f, Couleurs.BLEU), Triple(vb?.let(m.format) ?: "—", 1f, Couleurs.ACCENT), Triple(ecart, 0.9f, col)).forEachIndexed { i, (t, w, cl) ->
                    val tv = texte(ctx, t, 13f, cl, gras = i > 0); tv.gravity = if (i == 0) Gravity.START else Gravity.END
                    tv.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, w); r.addView(tv)
                }
                ct.addView(r)
            }
            ct.addView(texte(ctx, "\nB fait mieux que A sur $mieux paramètre(s), moins bien sur $moins. Vert = progrès, rouge = recul. " +
                    (if (meme) "Même parcours : un temps plus court est un progrès. Distance, FC, charge, dénivelé et calories restent neutres (blancs)."
                    else "Sorties différentes : la durée et la distance dépendent de l'objectif de chaque sortie, elles restent neutres (blanches), comme la FC, la charge, le dénivelé et les calories."), 12f, Couleurs.SOUS))
            addView(ct)

            if (a.fc.size >= 2 && b.fc.size >= 2) {
                addView(titreSection(ctx, "Cardio des deux sorties"))
                val cc = carte(ctx)
                cc.addView(texte(ctx, "A", 13f, Couleurs.BLEU, gras = true))
                cc.addView(Courbe(ctx, a.t.map { it / 60.0 }, a.fc.map { it.toDouble() }, Couleurs.BLEU, zones = z, etiquetteX = { "${it.roundToInt()} min" }, hauteurDp = 150))
                cc.addView(texte(ctx, "B", 13f, Couleurs.ACCENT, gras = true))
                cc.addView(Courbe(ctx, b.t.map { it / 60.0 }, b.fc.map { it.toDouble() }, Couleurs.ACCENT, zones = z, etiquetteX = { "${it.roundToInt()} min" }, hauteurDp = 150))
                addView(cc)
            }
            addView(boutonSecondaire(ctx, "Ouvrir A") { ouvrir(a.nom) { ecranDetail(a) } })
            addView(boutonSecondaire(ctx, "Ouvrir B") { ouvrir(b.nom) { ecranDetail(b) } })
        }
    }

    /** Courbe d'un paramètre au fil des sorties, avec la tendance. */
    private fun carteEvolution(courses: List<Seance>, z: Zones): View {
        val c = carte(this)
        val zone = LinearLayout(this); zone.orientation = LinearLayout.VERTICAL
        val dispo = Comparaison.metriques.filter { it.nom != "Allure" }.filter { m ->
            courses.count { s -> m.valeur(s, Calculs.stats(s, z), traces.lire(s.id)) != null } >= 2
        }
        if (dispo.none { it.nom == metriqueEvolution }) metriqueEvolution = dispo.firstOrNull()?.nom ?: "Durée"
        val defil = android.widget.HorizontalScrollView(this)
        defil.isHorizontalScrollBarEnabled = false
        val puces = LinearLayout(this); puces.orientation = LinearLayout.HORIZONTAL
        val vuesPuces = ArrayList<Pair<TextView, String>>()
        fun dessinerCourbe() {
            vuesPuces.forEach { (v, n) ->
                val actif = n == metriqueEvolution
                v.background = fond(if (actif) Couleurs.ACCENT else Couleurs.CARTE2, dpf(16f))
                v.setTextColor(if (actif) 0xFF06201C.toInt() else Couleurs.TEXTE)
            }
            zone.removeAllViews()
            val m = Comparaison.metrique(metriqueEvolution)
            val pts = courses.sortedBy { it.debut }.mapNotNull { s -> m.valeur(s, Calculs.stats(s, z), traces.lire(s.id))?.let { s to it } }
            if (pts.size < 2) { zone.addView(texte(this, "Pas assez de sorties avec ce paramètre.", 13f, Couleurs.SOUS)); return }
            val xs = pts.map { it.first.jour.toEpochDay().toDouble() }
            val ys = pts.map { it.second }
            val tend = Comparaison.tendance(xs, ys)
            zone.addView(Courbe(this, xs, ys, Couleurs.ACCENT, etiquetteX = { Format.court(LocalDate.ofEpochDay(it.toLong())) }, hauteurDp = 190, tendance = tend))
            zone.addView(ligne(this, "Dernière sortie", m.format(ys.last())))
            zone.addView(ligne(this, "Moyenne", m.format(ys.average())))
            when (m.mieux) {
                true -> zone.addView(ligne(this, "Meilleure", m.format(ys.maxOrNull()!!)))
                false -> zone.addView(ligne(this, "Meilleure", m.format(ys.minOrNull()!!)))
                null -> {
                    zone.addView(ligne(this, "Plus haute", m.format(ys.maxOrNull()!!)))
                    zone.addView(ligne(this, "Plus basse", m.format(ys.minOrNull()!!)))
                }
            }
            if (tend != null) {
                val debut = tend.second + tend.first * xs.first()
                val fin = tend.second + tend.first * xs.last()
                if (debut != 0.0) {
                    val ev = (fin - debut) / kotlin.math.abs(debut)
                    val (txt, col) = when {
                        kotlin.math.abs(ev) < 0.02 -> "Stable sur la période" to Couleurs.SOUS
                        m.mieux == null -> ("Tendance : " + Format.pct(ev) + " sur la période") to Couleurs.BLEU
                        (ev > 0) == m.mieux -> ("En progrès : " + Format.pct(ev) + " sur la période ✓") to Couleurs.VERT
                        else -> ("En recul : " + Format.pct(ev) + " sur la période") to Couleurs.ORANGE
                    }
                    zone.addView(pastille(this, txt, col))
                }
            }
            zone.addView(texte(this, "Pointillés blancs : la tendance (droite qui résume l'évolution). ${pts.size} sorties.", 12f, Couleurs.SOUS))
        }
        dispo.forEach { m ->
            val p = texte(this, m.court, 13f, Couleurs.TEXTE, gras = true)
            p.setPadding(dp(14), dp(7), dp(14), dp(7))
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT); lp.rightMargin = dp(6)
            p.layoutParams = lp
            p.setOnClickListener { metriqueEvolution = m.nom; dessinerCourbe() }
            vuesPuces.add(p to m.nom)
            puces.addView(p)
        }
        defil.addView(puces)
        c.addView(defil)
        c.addView(zone)
        dessinerCourbe()
        return c
    }

    /** Étoile : dernière sortie comparée à la moyenne des 5 précédentes. */
    private fun carteEtoileDerniere(courses: List<Seance>, z: Zones): View {
        val c = carte(this)
        val tri = courses.sortedByDescending { it.debut }
        val derniere = tri.first()
        val precedentes = tri.drop(1).take(5)
        val v = valeursEtoile(courses, z, traces, listOf(precedentes, listOf(derniere)))
        c.addView(legende(this, "Moyenne des ${precedentes.size} sorties précédentes" to Couleurs.BLEU, "Dernière sortie (" + Format.jour(derniere.debut) + ")" to Couleurs.ACCENT))
        c.addView(Etoile(this, Comparaison.axesEtoile.map { Comparaison.metrique(it).court }, listOf(v[0] to Couleurs.BLEU, v[1] to Couleurs.ACCENT)))
        c.addView(texte(this, "Plus la forme verte dépasse la bleue, plus ta dernière sortie est au-dessus de tes habitudes sur ce paramètre. Bord = ta meilleure valeur.", 12f, Couleurs.SOUS))
        c.addView(boutonSecondaire(this, "Comparer en détail avec la précédente") { if (tri.size >= 2) ouvrir("Comparaison") { ecranComparer(tri[1], derniere) } })
        return c
    }

    private fun reglageNombre(libelle: String, valeur: () -> Int, min: Int, max: Int, pas: Int, format: (Int) -> String, changer: (Int) -> Unit): View {
        val c = LinearLayout(this)
        c.orientation = LinearLayout.HORIZONTAL
        c.gravity = Gravity.CENTER_VERTICAL
        c.setPadding(0, dp(4), 0, dp(4))
        val l = texte(this, libelle, 14f, Couleurs.SOUS)
        l.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        c.addView(l)
        val v = texte(this, format(valeur()), 15f, Couleurs.TEXTE, gras = true)
        v.gravity = Gravity.CENTER
        fun petit(s: String, delta: Int): TextView {
            val b = texte(this, s, 20f, Couleurs.ACCENT, gras = true, centre = true)
            b.background = fond(Couleurs.CARTE2, dpf(10f))
            b.layoutParams = LinearLayout.LayoutParams(dp(42), dp(38))
            b.gravity = Gravity.CENTER
            b.setOnClickListener {
                val n = (valeur() + delta).coerceIn(min, max)
                changer(n); v.text = format(n)
            }
            return b
        }
        c.addView(petit("−", -pas))
        v.layoutParams = LinearLayout.LayoutParams(dp(96), ViewGroup.LayoutParams.WRAP_CONTENT)
        c.addView(v)
        c.addView(petit("+", pas))
        return c
    }

    private fun ecranReglages(): View = page {
        val ctx = this@MainActivity
        val d = donnees

        addView(titreSection(ctx, "Profil"))
        val c1 = carte(ctx)
        c1.addView(reglageNombre("Année de naissance", { reglages.anneeNaissance }, 1930, 2015, 1, { it.toString() }) { reglages.anneeNaissance = it })
        c1.addView(reglageNombre("FC max (0 = estimée)", { reglages.fcMaxPerso }, 0, 230, 1,
            { if (it == 0) "auto ${reglages.fcMaxEstimee}" else "$it" }) { reglages.fcMaxPerso = it })
        val maxObs = d?.seances?.maxOfOrNull { s -> s.fc.maxOrNull() ?: 0 } ?: 0
        if (maxObs > 0) {
            c1.addView(texte(ctx, "FC la plus haute vue dans tes séances : $maxObs bpm.", 12f, Couleurs.SOUS))
            c1.addView(boutonSecondaire(ctx, "Utiliser $maxObs comme FC max") { reglages.fcMaxPerso = maxObs; dessiner() })
        }
        c1.addView(reglageNombre("Taille (pour l'IMC)", { reglages.tailleCm }, 0, 230, 1,
            { if (it == 0) "—" else "$it cm" }) { reglages.tailleCm = it })
        c1.addView(reglageNombre("Objectif de poids", { (reglages.objectifPoids * 2).roundToInt() }, 0, 400, 1,
            { if (it == 0) "aucun" else Format.nombre(it / 2.0) + " kg" }) { reglages.objectifPoids = it / 2.0 })
        c1.addView(reglageNombre("FC repos (0 = auto)", { reglages.fcReposPerso }, 0, 110, 1,
            { if (it == 0) "auto" else "$it" }) { reglages.fcReposPerso = it })
        addView(c1)

        addView(titreSection(ctx, "Zones cardio"))
        val c2 = carte(ctx)
        val z = Zones.de(reglages, d)
        c2.addView(ligne(ctx, "Méthode", if (reglages.methodeReserve) "Réserve (Karvonen)" else "% de la FC max"))
        c2.addView(boutonSecondaire(ctx, "Changer de méthode") { reglages.methodeReserve = !reglages.methodeReserve; dessiner() })
        c2.addView(ligne(ctx, "FC max / repos utilisées", "${z.fcMax} / ${z.fcRepos} bpm"))
        for (i in 5 downTo 1) c2.addView(ligne(ctx, z.libelle(i), z.plage(i) + " bpm", Couleurs.ZONES[i]))
        c2.addView(texte(ctx, "La méthode « réserve » tient compte de ta FC de repos : elle est plus juste pour un sportif entraîné. Si tes zones de la montre (Zepp) sont différentes, saisis ta FC max et ta FC repos comme dans Zepp.", 12f, Couleurs.SOUS))
        addView(c2)

        addView(titreSection(ctx, "Période analysée"))
        val c3 = carte(ctx)
        val l = LinearLayout(ctx); l.orientation = LinearLayout.HORIZONTAL
        listOf(30, 90, 180, 365).forEachIndexed { i, j ->
            val actif = reglages.periodeJours == j
            val b = texte(ctx, "$j j", 14f, if (actif) 0xFF06201C.toInt() else Couleurs.TEXTE, gras = true, centre = true)
            b.background = fond(if (actif) Couleurs.ACCENT else Couleurs.CARTE2, dpf(10f))
            b.setPadding(0, dp(10), 0, dp(10))
            val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            if (i > 0) lp.leftMargin = dp(6)
            b.layoutParams = lp
            b.setOnClickListener { reglages.periodeJours = j; charger() }
            l.addView(b)
        }
        c3.addView(l)
        c3.addView(texte(ctx, "\nPar défaut, Health Connect ne donne que les 30 jours précédant la première autorisation. Pour remonter plus loin, autorise l'historique complet ci-dessous.", 12f, Couleurs.SOUS))
        addView(c3)

        addView(titreSection(ctx, "Health Connect"))
        val c4 = carte(ctx)
        c4.addView(ligne(ctx, "État", when {
            etatHc != HealthConnectClient.SDK_AVAILABLE -> "non disponible"
            autorise -> "relié ✓"
            else -> "non autorisé"
        }, if (autorise) Couleurs.VERT else Couleurs.ORANGE))
        c4.addView(bouton(ctx, "Autorisations de lecture") { demandeAutorisations.launch(sante.permissions) })
        c4.addView(boutonSecondaire(ctx, "Autoriser l'historique complet (+ de 30 jours)") { demandeAutorisations.launch(setOf(sante.permissionHistorique)) })
        c4.addView(boutonSecondaire(ctx, "Ouvrir Health Connect") { ouvrirHealthConnect() })
        c4.addView(boutonSecondaire(ctx, "Diagnostic : quelles données arrivent ?") { ouvrir("Diagnostic") { ecranDiagnostic() } })
        c4.addView(boutonSecondaire(ctx, "Tout relire depuis le début") { cache.vider(); donnees = null; charger() })
        addView(c4)

        addView(titreSection(ctx, "Aide"))
        val c5 = carte(ctx)
        c5.addView(bouton(ctx, "Lire la notice") { ouvrir("Notice") { ecranNotice() } })
        c5.addView(boutonSecondaire(ctx, "Ouvrir la notice PDF") { ouvrirNoticePdf() })
        addView(c5)

        addView(titreSection(ctx, "À propos"))
        val c6 = carte(ctx)
        c6.addView(texte(ctx, "Coach Montre Pro by C. Guilhem — version $VERSION (n° ${versionInstallee()})", 14f, Couleurs.TEXTE, gras = true))
        c6.addView(bouton(ctx, "Rechercher une mise à jour") { rechercherMiseAJour(manuelle = true) })
        c6.addView(texte(ctx, "La recherche se fait aussi automatiquement à chaque ouverture (3 essais ; sans connexion, elle est passée).", 12f, Couleurs.SOUS))
        HISTORIQUE_VERSIONS.forEach { c6.addView(texte(ctx, it, 12f, Couleurs.SOUS)) }
        addView(c6)
    }

    // ---------------------------------------------------------------- Diagnostic

    private fun ecranDiagnostic(): View {
        val racine = LinearLayout(this)
        racine.orientation = LinearLayout.VERTICAL
        val v = page {
            retour()
            addView(texte(this@MainActivity, "Nombre d'enregistrements reçus dans Health Connect sur les 30 derniers jours, par type :", 14f, Couleurs.SOUS))
            addView(racine)
        }
        val msg = texte(this, "Démarrage…", 14f, Couleurs.TEXTE)
        val barre = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        barre.isIndeterminate = true
        racine.addView(msg); racine.addView(barre)
        lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) { sante.diagnostic(30) { m -> runOnUiThread { msg.text = m } } }
            racine.removeAllViews()
            val c = carte(this@MainActivity)
            res.forEach { (nom, n) ->
                c.addView(ligne(this@MainActivity, nom, when {
                    n < 0 -> "non autorisé"
                    n == 0 -> "aucune donnée"
                    else -> "$n"
                }, when {
                    n < 0 -> Couleurs.ORANGE
                    n == 0 -> Couleurs.SOUS
                    else -> Couleurs.VERT
                }))
            }
            racine.addView(c)
            racine.addView(texte(this@MainActivity, "« aucune donnée » : Zepp n'envoie pas encore ce type. Dans Zepp → Profil → Comptes tiers → Health Connect, vérifie que tout est coché, puis synchronise la montre.", 12f, Couleurs.SOUS))
        }
        return v
    }

    // ---------------------------------------------------------------- Notice

    private fun ecranNotice(): View = page {
        val ctx = this@MainActivity
        retour()
        Notice.sections.forEach { (t, corps) ->
            addView(titreSection(ctx, t))
            val c = carte(ctx)
            c.addView(texte(ctx, corps, 14f, Couleurs.TEXTE).apply { setLineSpacing(0f, 1.15f) })
            addView(c)
        }
        addView(boutonSecondaire(ctx, "Ouvrir la notice PDF") { ouvrirNoticePdf() })
    }

    private fun ouvrirNoticePdf() {
        try {
            val f = File(cacheDir, "notice-coach-montre-pro.pdf")
            assets.open("notice-coach-montre-pro.pdf").use { i -> f.outputStream().use { o -> i.copyTo(o) } }
            val uri = FileProvider.getUriForFile(this, "fr.guilhem.coachmontre.fichiers", f)
            val it = Intent(Intent.ACTION_VIEW)
            it.setDataAndType(uri, "application/pdf")
            it.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(Intent.createChooser(it, "Ouvrir la notice"))
        } catch (e: Exception) {
            Toast.makeText(this, "Aucune appli pour ouvrir un PDF", Toast.LENGTH_LONG).show()
        }
    }
}
