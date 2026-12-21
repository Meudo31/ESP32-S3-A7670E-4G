# FOTA universelle : une appli pour mettre à jour tous les ESP32

Une seule appli Android, **FOTA ESP32**, pour envoyer un nouveau firmware à n'importe lequel de tes ESP32
(ESP32, S2, S3, C3, C6…), quel que soit le projet. Il suffit que chaque firmware inclue la petite
bibliothèque **FotaUniverselle** : elle ajoute le même service de mise à jour à tous les projets.

```
fota-universel/
├── bibliotheque/FotaUniverselle/   la bibliothèque à ajouter à chaque projet (PlatformIO / Arduino)
├── exemple/                        un projet d'exemple (clignotant FreeRTOS) pour 4 cartes
└── android/                        l'appli FOTA ESP32 (Kotlin / Compose)
```

L'APK et les firmwares d'exemple sont compilés par GitHub Actions (`.github/workflows/fota-universel.yml`)
et publiés dans la release **fota-test** :
`https://github.com/Meudo31/ESP32-S3-A7670E-4G/releases/download/fota-test/FotaESP32.apk`

## Ce que fait l'appli

1. **Trouve les ESP32** à proximité en Bluetooth, et ceux connectés à la box (mDNS), ou par adresse IP.
2. **Lit l'appareil** : projet, version, date de compilation, puce, place libre pour la mise à jour.
3. **Vérifie le fichier .bin avant l'envoi** :
   - c'est bien une image d'application ESP32 (octet `0xE9`, description ESP-IDF `0xABCD5432` à l'octet 32) ;
   - ce n'est pas une image complète pour l'USB (`firmware-complet-0x0.bin`, bootloader en tête) : refusée ;
   - la puce correspond (un firmware ESP32-C3 ne part pas vers un ESP32-S3) : refusé sinon ;
   - le fichier tient dans la partition de mise à jour : refusé sinon ;
   - le projet est le même (lu dans le .bin grâce à `FOTA_IDENTITE`) : sinon avertissement à confirmer ;
   - le nouveau firmware inclut la bibliothèque : sinon avertissement (plus de mise à jour par l'appli ensuite).
4. **Envoie** par le Wi-Fi de l'ESP32 (une dizaine de secondes) ou par Bluetooth (une à deux minutes par Mo).
   Si le Wi-Fi échoue, l'envoi repasse tout seul par le Bluetooth. Pour un ESP32 sur la box : en HTTP direct.
5. **Confirme** après le redémarrage que l'appareil tourne bien sur le nouveau firmware (date de compilation).

La clé OTA de chaque appareil et le dernier fichier choisi sont gardés en mémoire ; le bouton **Relire**
recharge le même fichier après une nouvelle compilation.

**Bluetooth et Wi-Fi seulement pendant l'utilisation** : dès que l'appli est fermée ou passe en arrière-plan,
elle arrête la recherche, coupe la liaison Bluetooth, quitte le Wi-Fi de l'ESP32 (qui le referme aussitôt)
et ne laisse rien tourner. Si l'appli a allumé elle-même le Bluetooth du téléphone, elle le rééteint
(Android 12 et moins ; Android 13 interdit aux applis d'éteindre le Bluetooth). Une mise à jour déjà
lancée va jusqu'au bout, puis tout se ferme. Côté ESP32, le Wi-Fi temporaire ne s'ouvre que sur demande
de l'appli et se ferme dès que le téléphone le quitte (au plus tard après 90 s sans échange) ; seule la
publicité Bluetooth reste active, sinon l'appli ne pourrait pas retrouver l'appareil.

## Ajouter la bibliothèque à un projet

1. Copier le dossier `bibliotheque/FotaUniverselle` dans le dossier `lib/` du projet
   (ou, si les deux dépôts sont côte à côte : `lib_deps = symlink://../ESP32-S3-A7670E-4G/fota-universel/bibliotheque/FotaUniverselle`).
2. Dans `platformio.ini`, prendre une table de partitions à **deux partitions de programme** assez grandes :
   ```ini
   board_build.partitions = min_spiffs.csv   ; 2 × 1,9 Mo (Bluetooth + Wi-Fi ne tiennent pas dans 1,25 Mo)
   ```
3. Dans `main.cpp` :
   ```cpp
   #include <FotaUniverselle.h>
   FOTA_IDENTITE("Detecteur", FW_VERSION);   // nom du projet + version (textes), une seule fois

   void setup() {
       FotaReglages reglages;
       reglages.cle = CLE_OTA;                  // demandée par l'appli
       reglages.avantMiseAJour = mettreEnPause; // facultatif : pause de vos tâches pendant l'envoi
       Fota::demarrer(reglages);
       ... vos tâches FreeRTOS ...
   }
   ```
4. Le **premier** firmware avec la bibliothèque se flashe par USB. Ensuite, tout passe par l'appli.

### Options

| Réglage / option | Effet |
|---|---|
| `reglages.cle` | clé demandée par l'appli (vide = aucune, déconseillé) |
| `reglages.nomVisible` | nom affiché par l'appli (par défaut le nom donné à `FOTA_IDENTITE`) |
| `reglages.pointDAcces = false` | pas de Wi-Fi temporaire : Bluetooth seulement |
| `reglages.reseauLocal = true` | votre programme connecte l'ESP32 à la box (`WiFi.begin`) : l'appli le trouve sur ce réseau |
| `reglages.bluetooth = false` | pas de service Bluetooth |
| `-D FOTA_NIMBLE` | utiliser NimBLE-Arduino 1.4 (plus léger) au lieu du Bluetooth d'origine ; ajouter `h2zero/NimBLE-Arduino @ ~1.4.2` |
| `-D FOTA_SANS_WIFI` | pas de Wi-Fi du tout (~450 Ko de flash en moins) |
| `-D FOTA_SANS_BLE` | pas de Bluetooth (automatique sur l'ESP32-S2) |
| `Fota::enCours()` | `true` pendant la réception d'un firmware |

**Projet qui a déjà son serveur Bluetooth** : appeler `Fota::demarrerAvecServeurBle(monServeur, reglages)`
avant de lancer la publicité, et ajouter `Fota::uuidDuService()` à la publicité. Le projet doit utiliser la
même pile Bluetooth que la bibliothèque (Bluedroid par défaut, NimBLE avec `-D FOTA_NIMBLE`).

**ESP32-S2** (pas de Bluetooth) : uniquement par la box, avec `reglages.reseauLocal = true`.

## Protocole (le même pour tous les projets)

Décrit dans `bibliotheque/FotaUniverselle/src/fota_protocole.h` et `android/.../ProtocoleFota.kt`.

- **Bluetooth** : service `f0710001-9dc1-4194-bad2-2b90a6f18a99`, caractéristiques INFO (JSON), ORDRE
  (`BEGIN <taille> <md5> <clé>`, `END`, `ABORT`, `WIFI <clé>`, `REDEMARRER <clé>`) et DONNEES (morceaux du
  .bin, écriture avec réponse = contrôle de flux).
- **Wi-Fi** (port 8032) : `GET /fota/info`, `GET /ping`, `POST /fota/firmware?cle=…&md5=…` (multipart).
  Sur la box, annonce mDNS `_fotaesp32._tcp`.

L'ESP32 vérifie lui aussi l'image (puce, image USB refusée, MD5) et écrit dans l'autre partition : en cas
d'échec, l'ancien firmware reste en place.

## Si le Wi-Fi ne marche pas

- **Coupe le VPN du téléphone** : il détourne les requêtes vers l'ESP32 (vu sur le module moto).
- Accepte la demande d'Android « Se connecter à FOTA-… ? ».
- Le journal de l'écran de mise à jour donne la raison exacte ; l'envoi repasse de toute façon par le Bluetooth.

## Le module moto

Le firmware du module moto a déjà sa propre mise à jour (appli MotoESP32). Il n'utilise pas encore cette
bibliothèque : l'y intégrer permettrait de le mettre à jour aussi avec FOTA ESP32.
