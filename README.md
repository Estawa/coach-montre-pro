# Coach Montre Pro — by C. Guilhem

Appli Android de suivi d'entraînement perso à partir de la montre **Amazfit Active 2** : Zepp envoie les données dans **Health Connect**, Coach Montre Pro les lit et les analyse (rien ne sort du téléphone).

- **Accueil** : forme du jour (FC de repos, variabilité cardiaque, sommeil, charge), charge d'entraînement (ratio 7 j / 4 semaines), aujourd'hui, 7 derniers jours, dernières séances.
- **Course** : recherche de sorties (durée, distance), comparaison de deux sorties (étoile + écarts), évolution par paramètre avec tendance, défi « battre une sortie » et classement par parcours, carte de toutes les sorties (OpenStreetMap), km par semaine, repères (plus longue distance/durée, meilleure allure), efficacité cardio, zones, sorties.
- **Muscu** : séances, minutes par semaine, FC pendant les séances, notes (exercices, séries, charges).
- **Récup** : suivi du poids (saisie, évolution, IMC, objectif, courbe), FC de repos 30 j, VFC, sommeil (stades, 14 nuits), VO2 max.
- **Détail d'une séance** : carte du parcours (départ, arrivée, dénivelé, import GPX seul ou groupé), courbe cardio colorée par zone, temps par zone, dérive cardiaque, notes.
- **Réglages** : profil, zones (Karvonen ou % FC max), période, Health Connect, diagnostic, notice.

Mise à jour automatique : à chaque ouverture, l'appli cherche une nouvelle version dans les Releases (3 essais, passée sans connexion) et propose de l'installer.

Chaque lecture affiche son avancement (« Séance 7 sur 23 : analyse du cardio… »).

## Installation
À chaque envoi sur `main`, GitHub Actions construit l'APK signé et le publie dans **Releases** (`coach-montre-pro.apk` + `notice-coach-montre-pro.pdf`). L'ouvrir depuis le téléphone et autoriser l'installation.

Prérequis : dans Zepp → Profil → Associer des comptes tiers → Health Connect → tout autoriser.

Version 1.7 — 17/12/2026. Appli montre (Zepp OS) prévue ensuite.
