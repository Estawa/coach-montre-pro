package fr.guilhem.coachmontre

import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Recherche et téléchargement des mises à jour publiées dans les Releases GitHub. */
object MiseAJour {
    private const val API = "https://api.github.com/repos/Estawa/coach-montre-pro/releases/latest"
    private const val NOM_APK = "coach-montre-pro.apk"

    class Info(val numero: Int, val nom: String, val notes: String, val urlApk: String, val taille: Long)

    /** Lit la dernière version publiée. Lève une exception s'il n'y a pas de connexion. */
    fun chercher(): Info? {
        val c = URL(API).openConnection() as HttpURLConnection
        c.connectTimeout = 8000
        c.readTimeout = 8000
        c.setRequestProperty("Accept", "application/vnd.github+json")
        c.setRequestProperty("User-Agent", "CoachMontrePro")
        try {
            if (c.responseCode != 200) throw Exception("Réponse ${c.responseCode}")
            val o = JSONObject(c.inputStream.bufferedReader().readText())
            val tag = o.optString("tag_name", "")
            val numero = tag.substringAfterLast('.').toIntOrNull() ?: return null
            val assets = o.optJSONArray("assets") ?: return null
            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                if (a.optString("name") == NOM_APK) {
                    return Info(numero, tag.removePrefix("v"), o.optString("body", ""), a.getString("browser_download_url"), a.optLong("size", 0))
                }
            }
            return null
        } finally {
            c.disconnect()
        }
    }

    /** Télécharge l'APK en indiquant l'avancement (octets reçus, total). */
    fun telecharger(info: Info, dest: File, avancement: (Long, Long) -> Unit) {
        val c = URL(info.urlApk).openConnection() as HttpURLConnection
        c.connectTimeout = 15000
        c.readTimeout = 20000
        c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", "CoachMontrePro")
        try {
            if (c.responseCode != 200) throw Exception("Réponse ${c.responseCode}")
            val total = if (c.contentLengthLong > 0) c.contentLengthLong else info.taille
            var recu = 0L
            val tmp = File(dest.parentFile, dest.name + ".part")
            c.inputStream.use { entree ->
                tmp.outputStream().use { sortie ->
                    val tampon = ByteArray(32 * 1024)
                    var dernier = 0L
                    while (true) {
                        val n = entree.read(tampon)
                        if (n < 0) break
                        sortie.write(tampon, 0, n)
                        recu += n
                        if (recu - dernier > 64 * 1024) { avancement(recu, total); dernier = recu }
                    }
                }
            }
            avancement(recu, total)
            if (total > 0 && recu < total) throw Exception("Téléchargement incomplet")
            dest.delete()
            tmp.renameTo(dest)
        } finally {
            c.disconnect()
        }
    }

    fun mo(octets: Long): String = Format.nombre(octets / 1048576.0) + " Mo"
}
