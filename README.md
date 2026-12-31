# Mon Solaire

Application Android (Kotlin, Jetpack Compose) qui suit une installation solaire domestique : consommation totale, production, énergie renvoyée au réseau, énergie achetée au réseau et batterie.

## Appareils

| Appareil | Rôle | Accès |
|---|---|---|
| Shelly Pro 3EM | Échanges avec le réseau, trois phases | API RPC locale, `http://<ip>/rpc/…` |
| Shelly Outdoor Plug S | Production des kits branchés dessus | API RPC locale |
| Les deux Shelly, hors de la maison | Les mêmes mesures en direct | [Cloud Control API v2](https://shelly-api-docs.shelly.cloud/cloud-control-api/communication-v2) |
| Sunology STREAM Connect (facultatif) | Détail par panneau, batterie | WebSocket local `ws://<ip>:20199/ws`, d'après [l'intégration publiée par Sunology](https://github.com/sunology-tech/sunology-ha), en lecture seule |

Consommation = production + réseau (+ décharge de la batterie). Le signe donné par la prise n'est pas utilisé.

## Historique

- Réseau : relu dans la mémoire du Pro 3EM par créneaux de 5 minutes (`EMData.GetNetEnergies`), phases additionnées. L'achat et le renvoi sont donc nets sur 5 minutes et peuvent différer légèrement du compteur Linky.
- Prix : chaque créneau de 5 minutes est compté au prix de son heure (Base, ou heures pleines et creuses avec deux plages), hors abonnement.
- Production : différence du compteur cumulé de la prise, relevé chaque minute à l'écran et environ toutes les 15 minutes en arrière-plan. Elle commence au premier relevé après l'installation.
- Tout reste dans le téléphone, dans une base SQLite.

## Onduleur Deye

Sans prise Shelly, la production peut être lue sur la page locale `status.html` d'un micro-onduleur Deye, à la maison seulement.

## Famille

Chaque maison peut créer un code. Son téléphone dépose alors un relevé chiffré (AES-256-GCM) sur ntfy.sh, au plus toutes les 5 minutes application ouverte et environ toutes les 15 minutes sinon. La journée en cours voyage avec ce relevé ; les journées passées sont renvoyées environ toutes les 5 heures, avec leur courbe pour les 7 dernières. Celui qui a le code voit la maison et son rapport en glissant dans les onglets Maison et Rapport, sans pouvoir rien commander.

## Bilan du dimanche

Une notification locale, vers midi le dimanche, résume les économies des sept derniers jours complets. Elle se coupe dans Appareils.

## Simulation du cumulus

Avec un cumulus ajouté dans Appareils, le rapport rejoue les mesures par créneaux de 5 minutes et estime le surplus qu’il aurait absorbé. Aucun appareil n’est commandé. Le résultat part aussi avec les statistiques partagées.

## Export CSV

Le bas du rapport propose d’enregistrer ou de partager la période affichée : une ligne par heure pour un jour, une ligne par jour sinon. Séparateur point-virgule et virgule décimale.

## Mises à jour

L’application lit `latest.json` sur la branche `versions` du dépôt indiqué par `updateRepo` dans `gradle.properties`. Pour publier : augmenter `versionCode` et `versionName`, construire l’APK signé, puis envoyer sur cette branche l’APK dans `versions/` et `latest.json` avec sa version, son empreinte SHA-256 et ses nouveautés. Les versions 1.2 à 1.5 lisaient les publications GitHub.

## Organisation

- `core` : communication et calculs, Kotlin pur, sans dépendance à Android.
- `app` : écrans, réglages, historique, relevés en arrière-plan.

## Construire

Android SDK 36 et JDK 17 ou plus récent.

    ./gradlew :core:test :app:testDebugUnitTest
    ./gradlew :app:assembleRelease

Pour signer, créer `keystore.properties` à la racine avec `storeFile`, `storePassword` et `keyAlias`. Android n'accepte une mise à jour que si elle est signée avec la même clé.
