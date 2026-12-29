# Moto ESP32 : boîtier connecté pour Indian Scout Bobber 2025

Boîtier télématique pour moto, construit sur la carte **Waveshare ESP32-S3 A7670E 4G**, et son **application Android**.
Il suit la moto en 4G et en GPS, prévient par SMS, téléphone avec le micro et le haut-parleur de la carte,
prend des photos, enregistre tout sur la carte SD, écoute le bus CAN de la moto, et envoie tout chez Google
quand la moto rentre à la maison. Depuis le firmware 0.8.0, il se pilote depuis une **page web** servie par le module
lui-même, sur son propre Wi-Fi (connexion directe téléphone ↔ module, sans box ni Internet) : plus besoin d'application.

> 🚧 **Projet en cours.** Firmware **0.8.1** (page web), ancienne application **0.7.7**. Le firmware compile et la plupart des fonctions
> tournent sur la carte, mais certaines restent à valider sur la moto (voir [À vérifier sur la carte](#à-vérifier-sur-la-carte)).

## Sommaire

- [Téléchargements](#téléchargements)
- [Ce que fait le module (ESP32)](#ce-que-fait-le-module-esp32)
- [La page web du module](#la-page-web-du-module)
- [Ce que fait l'application Android](#ce-que-fait-lapplication-android)
- [Matériel et brochage](#matériel-et-brochage)
- [Installer le firmware](#installer-le-firmware)
- [Premier démarrage](#premier-démarrage)
- [Commandes par SMS](#commandes-par-sms)
- [Fichiers sur la carte SD](#fichiers-sur-la-carte-sd)
- [Architecture du firmware](#architecture-du-firmware)
- [Compiler soi-même](#compiler-soi-même)
- [À vérifier sur la carte](#à-vérifier-sur-la-carte)
- [Documentation](#documentation)

---

## Téléchargements

Les deux liens ci-dessous sont toujours ceux de la **dernière compilation** faite par GitHub (quelle que soit la branche).

| Fichier | Lien direct | Usage |
|---|---|---|
| Application Android | [MotoESP32.apk](https://github.com/Meudo31/ESP32-S3-A7670E-4G/releases/download/appli-test/MotoESP32.apk) | À installer sur le téléphone (Android 8.0 minimum) |
| Firmware pour mise à jour | [firmware.bin](https://github.com/Meudo31/ESP32-S3-A7670E-4G/releases/download/firmware-test/firmware.bin) | À envoyer **par l'application** (Wi-Fi ou Bluetooth), ou par USB à l'adresse `0x10000` |
| Firmware complet | [firmware-complet-0x0.bin](https://github.com/Meudo31/ESP32-S3-A7670E-4G/releases/download/firmware-test/firmware-complet-0x0.bin) | À écrire par USB **à l'adresse `0x0`** avec un outil web (ESPHome Web, Spacehuhn…) |
| Appli FOTA ESP32 | [FotaESP32.apk](https://github.com/Meudo31/ESP32-S3-A7670E-4G/releases/download/fota-test/FotaESP32.apk) | Mise à jour du firmware de **tous** les ESP32, dont ce module (voir plus bas) |
| Morceaux séparés | [bootloader.bin](https://github.com/Meudo31/ESP32-S3-A7670E-4G/releases/download/firmware-test/bootloader.bin), [partitions.bin](https://github.com/Meudo31/ESP32-S3-A7670E-4G/releases/download/firmware-test/partitions.bin), [boot_app0.bin](https://github.com/Meudo31/ESP32-S3-A7670E-4G/releases/download/firmware-test/boot_app0.bin) | Pour esptool (`0x0`, `0x8000`, `0xe000`) |

> ℹ️ Depuis la 0.8.0, l'application n'est plus nécessaire : tout se fait dans la page web du module (voir plus bas).
> Le Bluetooth est coupé par défaut (`LIAISON_BLUETOOTH` dans `include/configuration.h`).
>
> ℹ️ Le firmware publié est compilé avec le code PIN Bluetooth d'exemple **123456** (celui de `include/secrets.example.h`).
> Pour un autre code, compiler soi-même avec son propre `include/secrets.h`.

---

## Ce que fait le module (ESP32)

### 📍 GPS et suivi
- Position par le GNSS du modem A7670E (GPS, GLONASS, Galileo, BeiDou) : latitude, longitude, vitesse, altitude, cap,
  satellites par constellation, précision.
- **Trace GPS** enregistrée sur la carte SD, un fichier par jour (`/gps/jj-mm-aaaa.csv`).
- Heure du module prise au GPS, puis au réseau 4G, puis au téléphone (fuseau France, heure d'été automatique).

### 📶 4G, SMS et alertes
- Réseau 4G : opérateur, technologie, force du signal, cellule, état et numéros de la carte SIM.
- **SMS** : envoi (accents compris, découpage des longs messages) et réception, liste et suppression des SMS de la SIM.
- **Alertes SMS automatiques** vers un numéro choisi dans l'appli :
  - à l'allumage (charge de la batterie, réseau) ;
  - quand le GPS trouve sa position (avec un lien Google Maps) ;
  - à chaque **déplacement de plus de 5 km** (distance, vitesse, lien Google Maps).
  Chaque type d'alerte se coupe séparément dans l'appli, et tout se coupe ou se remet par SMS (voir [Commandes par SMS](#commandes-par-sms)).

### 📞 Appels avec le micro de la carte
- Appels sortants et entrants : composer, décrocher, raccrocher, touches DTMF.
- Le **micro MEMS de la carte** (composant « 6186 » près de l'USB, relié au modem) sert de micro : sensibilité réglable de 0 à 8,
  micro coupé ou non, test du micro.
- **Décrochage automatique** (après environ 2 sonneries) des appels venant du numéro des alertes : on entend ce qui se passe autour de la moto.
- SMS **« Appelle »** depuis le numéro des alertes : le module rappelle ce numéro.

### 🔊 Haut-parleur
- Haut-parleur branché sur les pastilles SPK du modem : sonnerie, son à l'arrivée d'un SMS, voix de l'appelant,
  nom de l'animation annoncé à chaque changement (voix de synthèse du modem), volume réglable.
- Sons personnalisés facultatifs : `/sons/sms.wav` et `/sons/sonnerie.wav` (WAV mono 8 kHz) sur la carte SD, puis « Installer les sons » dans l'appli.

### 📷 Caméra
- Photo demandée par l'appli, enregistrée sur la carte SD dans un dossier par jour
  (`/photos/jj-mm-aaaa/jj-mm-aaaa_hh-mm-ss_ESP32-A7670.jpg`).
- **Tous les réglages du capteur** (OV2640 / OV5640) depuis l'appli : taille, qualité, luminosité, contraste, saturation, netteté,
  balance des blancs, exposition, gain, effets, miroir, retournement, corrections de pixels, mire de test… et retour aux réglages par défaut.
- **Économie d'énergie** (firmware 0.8.3) : la caméra n'est réveillée que le temps de chaque photo (environ une demi-seconde de plus).
  Le reste du temps, le capteur est en veille et son horloge coupée. Pour la couper complètement : interrupteur DIP **CAM** sur OFF.

### 🏍️ Bus CAN de la moto (désactivé pour l'instant)
- Écoute **seule** (le module n'envoie jamais rien sur le bus) avec le contrôleur TWAI intégré de l'ESP32-S3 et un transceiver 3,3 V SN65HVD230.
- Recherche automatique de la vitesse du bus, décodage **SAE J1939** (bus Indian / Polaris) et des réponses OBD-II.
- Enregistrement des **trames brutes** sur la carte SD (`/can/jj-mm-aaaa/*.csv`, lisibles avec un tableur ou SavvyCAN).
- ⚠️ **Désactivé dans le firmware actuel** : le transceiver n'est pas encore câblé. Pour le réactiver, voir `BROCHE_CAN_TX` / `BROCHE_CAN_RX`
  dans [`include/configuration.h`](include/configuration.h) (TX = GPIO 3, RX = GPIO 1). Détails dans [`docs/canbus_indian.md`](docs/canbus_indian.md).

### 💡 Bande NeoPixel et bouton
- Bande de **14 LED WS2812B** sur le GPIO 2, **13 animations** : Rainbow, Breathing, Sweep, Comet, Campfire, Beacon, Stars, Chaser,
  Confetti, Ocean wave, Blue chaser, **Module status**, All LEDs off. Luminosité réglable.
- **Module status** : une LED par module (carte SD, modem 4G, réseau 4G, GPS, batterie, caméra, appli connectée), fixe si le module
  fonctionne, bref éclair sinon.
- **Bouton** (GPIO 21) : appui court = animation suivante, appui long = allumer / éteindre la bande.

### 🔋 Batterie et alimentation
- Jauge MAX17048 : charge (%), tension, en charge ou non, autonomie estimée, source d'alimentation (moto 12 V, USB ou batterie, déduite de la charge).

### 🧭 Inclinaison et accélérations (MPU6050, firmware 0.9.0)
- Gyroscope + accéléromètre 6 axes **MPU6050** sur le bus I2C de la jauge : VCC → 3,3 V, GND, SDA → GPIO 15 (broche 15 du connecteur), SCL → GPIO 16 (broche 17), AD0 à GND (adresse 0x68 ; 0x69 aussi essayée).
- Angle d'inclinaison gauche / droite (gyroscope recalé par la vitesse GPS en virage), tangage, accélération / freinage en g, maximums, chocs.
- Étalonnage en 2 étapes (moto droite, puis sur la béquille latérale) : le capteur peut être monté dans n'importe quel sens.
- **Moto couchée** plus de 5 s à l'arrêt → SMS au numéro des alertes avec la position (alerte « chute », coupable).
- Enregistrement facultatif sur la SD (10 mesures/s). Onglet « Inclinaison » de la page web, écran « Inclinaison et accélérations » de l'appli.
- Commandes : `MOUVEMENT_ZERO droite|bequille`, `MOUVEMENT_EFFACER`, `MOUVEMENT_ENREGISTRER 0|1`, `ALERTES_TYPE chute|0/1`.

### 💾 Carte SD et journal
- **Journal** du module : port série, carte SD (un fichier par jour, `/journaux/jj-mm-aaaa.log`) et en direct dans l'appli.
- **Explorateur de fichiers** pour l'appli : parcourir, renommer, déplacer, supprimer, créer un dossier, télécharger, envoyer un fichier.

### 📲 Page web et Wi-Fi du module
- **Wi-Fi permanent** `Moto_ESP32` (WPA2, canal 6) : le téléphone s'y connecte directement, la page s'ouvre sur `http://192.168.4.1`
  (le téléphone propose souvent tout seul « Se connecter au réseau », qui ouvre la page).
- Mot de passe d'origine **12345678**, à changer obligatoirement à la première connexion, puis modifiable dans l'onglet Système.
  En cas d'oubli : **bouton du module tenu 10 secondes** → retour à 12345678.
- Pendant la synchro à la maison, le module se connecte à la box en gardant son propre Wi-Fi (la page peut décrocher quelques secondes).

### 📲 Ancienne liaison avec l'application (`LIAISON_BLUETOOTH = 1`)
- **Bluetooth Low Energy** (nom `Moto_ESP32`, appairage avec code PIN) : données en direct, commandes, journal.
- **Wi-Fi à la demande** : le module ouvre son propre point d'accès `Moto_ESP32` (WPA2, adresse `192.168.4.1`) le temps d'un transfert,
  puis le referme. Tous les transferts de fichiers et les mises à jour passent par là (environ 50 fois plus rapide que le Bluetooth).
- Protocole décrit dans [`docs/protocole_ble.md`](docs/protocole_ble.md).

### ⬆️ Mise à jour du firmware sans fil (OTA)
- Par **Wi-Fi** (quelques secondes) depuis l'onglet **Système** de la page web (ou, avec l'ancienne appli, par Wi-Fi ou Bluetooth).
- Vérification MD5, deux emplacements de firmware (app0 / app1) : le firmware en place reste tant que le nouveau n'est pas complet.
- Le module refuse un fichier qui n'est pas un firmware d'application (par exemple `firmware-complet-0x0.bin`, réservé à l'USB).

### 🏠 Synchronisation au Wi-Fi de la maison
Quand la moto arrive à portée du Wi-Fi de la maison (et roule à moins de 15 km/h), le module s'y connecte seul et envoie
ce que la carte SD a enregistré depuis la dernière fois, **gratuitement, sur le compte Google** :

| Sur la carte SD | Destination |
|---|---|
| Journal `/journaux/*.log` | Google Sheets « Moto ESP32 - année », onglet **Journal** |
| Trace GPS `/gps/*.csv` | Google Sheets « Moto ESP32 - année », onglet **GPS** (avec liens Google Maps) |
| Trames CAN `/can/*/*.csv` | Google Drive, dossier **Moto ESP32** |
| Photos `/photos/*/*.jpg` | Google Photos, album **Moto ESP32** |

Rien n'est effacé de la carte, une coupure ne fait rien perdre (progression dans `/synchro/progression.txt`), et l'appli
peut forcer une synchro ou **tester le Wi-Fi** (le module explique pourquoi ça échoue). Un serveur PostgREST / Supabase
est aussi possible en option (scripts dans [`serveur/`](serveur/)). Mise en place pas à pas : [`docs/synchro_maison.md`](docs/synchro_maison.md).

### 🛠️ Surveillance et diagnostic
- Processeur, mémoires (interne et PSRAM), piles de toutes les tâches FreeRTOS, compteur de démarrages, version de la carte (V1 / V2, détectée au démarrage).
- **Rapport de plantage** : après un plantage, le résumé enregistré dans la partition « coredump » est lu au démarrage suivant et affiché dans l'appli.
- Protections au démarrage (un module ne lit jamais l'état d'un autre avant qu'il soit prêt) et pendant le Wi-Fi (réserve de mémoire interne, synchro suspendue après un plantage).

---

## La page web du module

Connecter le téléphone au Wi-Fi **Moto_ESP32**, puis ouvrir **http://192.168.4.1** (Chrome, Firefox, Safari…).
La page est dans le firmware (source : [`web/index.html`](web/index.html), compressée dans `include/page_web.h` à chaque compilation).

| Onglet | Contenu |
|---|---|
| **Tableau de bord** | Vitesse en grand (compteur de la moto si le bus CAN est branché, sinon GPS), batterie, satellites, 4G, courbe de vitesse, actions rapides |
| **GPS** | Carte avec la moto et sa trace (marche sans Internet, voir ci-dessous), position, vitesse, cap, altitude, satellites, précision, lien Google Maps |
| **Moto** | Bus CAN : régime, rapport, températures, carburant, voyants, codes défaut, trames vues, réglages |
| **Téléphone** | Appels (clavier DTMF, gain et coupure du micro, décrochage automatique), SMS (envoi, lecture, suppression), alertes SMS, haut-parleur, SIM et 4G |
| **Caméra** | Photo affichée dans la page, tous les réglages de l'image |
| **Fichiers** | Carte SD : parcourir, ouvrir, télécharger, envoyer, renommer, supprimer, créer un dossier |
| **LED** | Allumer/éteindre, luminosité, choix de l'animation |
| **Synchro** | Wi-Fi de la maison, compte Google, base facultative, test de connexion |
| **Journal** | Journal du module en direct (copiable) |
| **Système** | Infos du module, mémoire, batterie, tâches, dernier plantage, redémarrage, **mise à jour du firmware**, **mot de passe du Wi-Fi** |

**Carte sans Internet (0.8.1)** : la page affiche les cartes rangées sur la carte SD du module, dans `/cartes/<zoom>/<x>/<y>.png`.
Une zone absente est chargée sur OpenStreetMap par la 4G du téléphone (s'il en a), puis gardée sur la SD : il suffit de parcourir
une fois un trajet sur la carte avec la 4G pour l'avoir ensuite partout, même sur une tablette sans SIM.
Un fichier `.mbtiles` peut aussi être copié sur la SD avec `python outils/mbtiles_vers_carte_sd.py ma_region.mbtiles <lecteur SD>`.
Si la carte reste vide avec la 4G, ouvrir la page dans Chrome plutôt que dans la fenêtre « Se connecter au réseau ».

> ⚠️ Un **VPN actif** sur le téléphone empêche souvent d'atteindre `192.168.4.1` : le couper le temps d'utiliser la page.

### Mise à jour par l'appli FOTA ESP32 (firmware 0.8.1 et plus)

Le module inclut aussi la bibliothèque [FotaUniverselle](fota-universel/README.md) : l'appli **FOTA ESP32**,
la même pour tous les ESP32, peut le mettre à jour. Téléphone sur le Wi-Fi **Moto_ESP32**, ouvrir l'appli :
le module apparaît. Elle vérifie le `firmware.bin` (puce, projet, version) avant l'envoi et confirme la
nouvelle version après le redémarrage. **Clé OTA = mot de passe du Wi-Fi du module** (refusée tant que c'est
encore 12345678).

## Ce que fait l'application Android

> L'application est remplacée par la page web depuis le firmware 0.8.0. Elle ne fonctionne plus qu'avec `LIAISON_BLUETOOTH = 1`.

Application **Moto ESP32** (Kotlin / Jetpack Compose, Android 8.0 minimum). Un menu latéral donne un écran par fonction :

| Écran | Contenu |
|---|---|
| **Tableau de bord** | Résumé de tout le module (batterie, GPS, 4G, animation, appel en cours) et tableau de bord de la moto (données CAN) en haut |
| **GPS et carte** | Carte OpenStreetMap avec le trajet, compteur de vitesse, boussole, altitude, satellites par constellation, précision, courbes |
| **Bus CAN de la moto** | Tableau de bord façon compteur (moteur, vitesse, compteur total et trip, autonomie, conso, essence, pneus, béquille, embrayage, frein, clignotants, feux, régulateur, capteur de chute…), trames reçues, vitesse du bus, enregistrement sur la SD |
| **SMS, appels, 4G** | Lire, envoyer, supprimer les SMS ; composer, décrocher, raccrocher ; réglage du micro, décrochage automatique ; réseau et SIM avec historique du signal ; numéro et types d'alertes SMS, SMS de test |
| **Photo** | Prendre une photo, la voir, régler tous les paramètres de la caméra |
| **Fichiers de la carte SD** | Parcourir, renommer, déplacer, supprimer, créer un dossier, télécharger sur le téléphone, envoyer du téléphone vers la carte |
| **Lumières et son** | Choix de l'animation, luminosité, allumer / éteindre, volume, sortie audio, faire parler le module, tester le son |
| **Batterie et alimentation** | Charge, tension, source, autonomie, historique |
| **Module** | Processeur, mémoires, tâches FreeRTOS, carte SD, version de la carte, déconnexions Bluetooth, dernier plantage, redémarrage |
| **Journal** | Journal du module en direct |
| **Synchro à la maison** | Wi-Fi de la maison, codes Google, état de la dernière synchro, « Synchroniser maintenant », test du Wi-Fi |
| **Mise à jour du firmware** | Choisir un `firmware.bin` sur le téléphone et l'envoyer (Wi-Fi d'abord, Bluetooth en secours, 3 essais) |

Autres comportements :
- Un **appel entrant** s'affiche par-dessus n'importe quel écran.
- Le dernier module utilisé est mémorisé (bouton « Se connecter à ma moto ») ; le tableau de bord CAN reste visible même sans connexion.
- Pour les transferts Wi-Fi, le téléphone rejoint tout seul le Wi-Fi `Moto_ESP32` (Android 10+), puis revient à son réseau.
  ⚠️ **Couper le VPN du téléphone** pendant une mise à jour : il bloque l'adresse `192.168.4.1` du module.
- Le fond de carte OpenStreetMap a besoin d'Internet sur le téléphone.

Code et compilation de l'appli : [`android/README.md`](android/README.md).

---

## Matériel et brochage

| Élément | Détail |
|---|---|
| Carte | Waveshare ESP32-S3 A7670E 4G (ESP32-S3, 16 Mo de flash, PSRAM), version V1 ou V2 |
| Modem | SIMCom A7670E (LTE Cat-1 / 2G / GNSS), relié en UART à l'ESP32-S3 |
| Antennes | LTE et GNSS (connecteurs IPEX) |
| Caméra | OV2640 / OV5640 (connecteur 24 broches) |
| Micro | Micro MEMS de la carte, relié au modem (MIC_P / MIC_N) |
| Haut-parleur | Sur les pastilles SPK du modem |
| Stockage | Carte micro-SD |
| Batterie | Li-ion 18650, jauge MAX17048 |
| Bande LED | 14 × WS2812B |
| Bouton | Entre le GPIO 21 et la masse |
| Bus CAN (à venir) | Transceiver 3,3 V SN65HVD230 |
| Alimentation moto | 12 V sur l'entrée solaire (cavalier MPPT SET sur 12 V) |

Interrupteurs DIP au dos de la carte : **CAM** sur ON (alimente la caméra) et **4G** sur ON (alimente et démarre le modem).
La carte SIM doit avoir son **code PIN désactivé**.

### Broches

| Fonction | GPIO |
|---|---|
| Bande NeoPixel | 2 |
| Bouton des animations | 21 |
| Bus CAN TX / RX (désactivé) | 3 / 1 |
| Modem A7670E (UART, sens détecté au démarrage) | 17, 18 |
| Carte SD (SDMMC 1 bit) | CLK 5, CMD 4, D0 6 (pas de détection de carte) |
| LED RGB de la carte | 38 |
| Caméra SIOD / SIOC, D0 à D7 | 15 / 16, 7 à 14 |
| Moniteur série (UART0, via CH343) | TX 43, RX 44 |

Broches qui changent entre V1 et V2 (voir [`src/module_carte.cpp`](src/module_carte.cpp)) :

| Fonction | V1 | V2 |
|---|---|---|
| Jauge batterie MAX17048 (SDA / SCL) | 3 / 2 | 15 / 16 |
| Capteur de mouvement MPU6050 (même bus I2C) | 3 / 2 | 15 / 16 |
| Caméra XCLK, VSYNC, HREF, PCLK | 34, 36, 35, 37 | 39, 42, 41, 46 |

Au démarrage, le module cherche la jauge sur 15/16 (V2), puis sur 3/2 (V1), puis regarde la taille de la PSRAM.
Sur la V2, le GPIO 41 sert à la caméra et le GPIO 40 au signal RI du modem : c'est pourquoi la bande est sur le GPIO 2.
Sur la V1, le GPIO 2 est l'horloge de la jauge (bande désactivée) et le GPIO 3 sa donnée (bus CAN désactivé).

Brochage complet : [image Waveshare](ESP32-A7970_Brochage.png) et [tableau des GPIO](ESP32-A7970_Brochage.csv).

---

## Installer le firmware

### Première fois, ou changement de table des partitions : par USB

1. Brancher la carte sur le port USB-C (convertisseur CH343).
2. Avec un **outil web** qui écrit à l'adresse `0x0` (ESPHome Web, Spacehuhn ESPWebTool…) :
   écrire **`firmware-complet-0x0.bin`** à l'adresse **`0x0`**.
   ⚠️ Ne jamais écrire `firmware.bin` à `0x0` : la carte ne démarre plus (« Invalid image block »).
3. Ou avec esptool : `bootloader.bin` à `0x0`, `partitions.bin` à `0x8000`, `boot_app0.bin` à `0xe000`, `firmware.bin` à `0x10000`.
   Sans `bootloader.bin`, les réglages enregistrés (NVS) sont conservés.

Si le téléversement échoue : maintenir **BOOT**, appuyer brièvement sur **RESET**, relâcher **BOOT** au début de l'écriture.

### Ensuite : sans fil, depuis la page web

Onglet **Système** → **Mise à jour du firmware** → choisir `firmware.bin` → Envoyer. Le module redémarre seul et la page se reconnecte.

Avec l'ancienne application : écran **Mise à jour du firmware** → choisir `firmware.bin` → Envoyer. L'appli passe par le Wi-Fi du module, et par le Bluetooth si le Wi-Fi échoue.
Le module redémarre sur le nouveau firmware ; l'appli vérifie la nouvelle date de compilation après reconnexion.

---

## Premier démarrage

1. Sur le téléphone, se connecter au Wi-Fi **Moto_ESP32** avec le mot de passe **12345678**
   (accepter de rester connecté même « sans Internet » ; couper un éventuel VPN).
2. La page s'ouvre toute seule, sinon ouvrir **http://192.168.4.1**.
3. La page demande un **nouveau mot de passe** : l'enregistrer, puis dans les réglages Wi-Fi du téléphone
   « oublier » `Moto_ESP32` et s'y reconnecter avec le nouveau mot de passe.
4. Onglet **Téléphone** : enregistrer le numéro qui recevra les alertes et pourra commander le module par SMS.
5. Facultatif : onglet **Synchro** pour le Wi-Fi de la maison et les codes Google ([guide](docs/synchro_maison.md)).

Tous les réglages faits dans la page sont gardés dans la mémoire du module (NVS) et survivent aux mises à jour.

---

## Commandes par SMS

Acceptées **uniquement depuis le numéro des alertes** (majuscules et accents indifférents) :

| SMS | Effet |
|---|---|
| `Stop` (ou `Arrêt`) | Coupe toutes les alertes SMS automatiques |
| `Marche` (ou `Start`) | Remet les alertes SMS automatiques |
| `Appelle` (ou `Appel`, `Rappel`) | Le module rappelle ce numéro (micro de la carte) |

Le module répond par SMS pour confirmer.

---

## Fichiers sur la carte SD

```
/journaux/jj-mm-aaaa.log              journal du module, un fichier par jour
/gps/jj-mm-aaaa.csv                   trace GPS du jour
/photos/jj-mm-aaaa/*.jpg              photos, un dossier par jour
/can/jj-mm-aaaa/*.csv                 trames CAN brutes (quand le bus est actif)
/mouvement/jj-mm-aaaa/hh-mm-ss.csv    inclinaison et accélérations (si l'enregistrement est activé)
/sons/sms.wav, /sons/sonnerie.wav     sons personnalisés (facultatifs)
/synchro/progression.txt              ce qui est déjà parti chez Google
```

---

## Architecture du firmware

Chaque fonction est un **module** (`src/module_xxx.cpp` + `include/module_xxx.h`) qui tourne dans **sa propre tâche FreeRTOS**.
Le code est en français, avec des noms explicites, pour se lire presque comme un livre.
Les communications (modem, Bluetooth) tournent sur le cœur 0, les traitements (caméra, SD, LED, capteurs) sur le cœur 1.

```
src/
├── main.cpp                         Démarre les modules dans l'ordre
├── module_carte.cpp                 Version de la carte (V1 ou V2) et ses broches
├── module_systeme.cpp               Processeur, mémoires, tâches, démarrages, rapport de plantage
├── module_journal.cpp               Journal : série, carte SD et application
├── module_carte_sd.cpp              Accès à la carte SD partagé entre les tâches
├── module_horloge.cpp               Heure (GPS, réseau, téléphone)
├── module_modem.cpp                 Seul module qui parle au modem (commandes AT, notifications)
├── module_reseau_4g.cpp             Réseau 4G, carte SIM, signal
├── module_sms.cpp                   Envoi et réception des SMS
├── module_alertes_sms.cpp           Alertes automatiques et commandes par SMS
├── module_appels.cpp                Appels, micro, DTMF, décrochage automatique
├── module_haut_parleur.cpp          Voix de synthèse, sons, sonnerie, volume
├── module_gps.cpp                   Position GNSS et trace sur la SD
├── module_camera.cpp                Photos et réglages du capteur
├── module_canbus.cpp                Bus CAN : écoute, décodage J1939 / OBD-II, enregistrement
├── module_neopixels.cpp             Les 13 animations de la bande LED
├── module_bouton.cpp                Bouton des animations
├── module_batterie.cpp              Jauge de batterie et source d'alimentation
├── module_explorateur_fichiers.cpp  Fichiers de la carte SD pour l'application
├── module_mise_a_jour.cpp           Mise à jour du firmware (OTA)
├── module_appli.cpp                 Bluetooth : données, commandes, journal vers l'application
├── module_wifi.cpp                  Wi-Fi à la demande : transferts et mise à jour
├── module_synchro.cpp               Synchro au Wi-Fi de la maison (Google Sheets, Drive, Photos)
└── outils_texte.cpp                 Conversions de texte (UCS2 du modem, découpage des champs)
```

Tous les réglages qu'on peut avoir envie de changer (broches, version, délais) sont dans [`include/configuration.h`](include/configuration.h).
Table des partitions : [`partitions_moto.csv`](partitions_moto.csv) (16 Mo, deux emplacements de firmware de 6,25 Mo, coredump de 256 Ko).
L'ancien firmware est conservé dans [`archives/`](archives/), et des programmes de test du matériel dans [`tests/`](tests/README.md).

---

## Compiler soi-même

**Sans rien installer** : à chaque modification, GitHub Actions compile le firmware (« Firmware ESP32 ») et l'appli (« Application Android »)
et met les fichiers dans les releases [`firmware-test`](https://github.com/Meudo31/ESP32-S3-A7670E-4G/releases/tag/firmware-test)
et [`appli-test`](https://github.com/Meudo31/ESP32-S3-A7670E-4G/releases/tag/appli-test).
Le fichier de symboles `firmware.elf` de chaque compilation est gardé en artefact pour décoder les plantages.

**Avec PlatformIO** (VS Code) :
1. Copier `include/secrets.example.h` en `include/secrets.h` et choisir le code PIN Bluetooth (`SECRET_BLE_PIN`).
   Les autres valeurs (numéro des alertes, Wi-Fi de la maison, codes Google) sont facultatives : tout se règle aussi depuis l'appli.
   **Ce fichier n'est jamais envoyé sur GitHub** (il est dans `.gitignore`).
2. Vérifier le type de PSRAM dans `platformio.ini` :
   - ESP32-S3**R8** (8 Mo, OPI) : `board_build.arduino.memory_type = qio_opi`
   - ESP32-S3**R2** (2 Mo, Quad) : `board_build.arduino.memory_type = qio_qspi`
3. Brancher la carte en USB-C, **Upload**, puis **Monitor** (115200 bauds).

**Application** : ouvrir `android/` dans Android Studio, ou `cd android && ./gradlew assembleDebug`.

---

## À vérifier sur la carte

- **Bus CAN** : à câbler (SN65HVD230 sur GPIO 3 / 1) puis réactiver dans `configuration.h`. Le décodage J1939 n'a pas encore été vu sur la moto.
- **Appels** : le micro de la carte et le décrochage automatique sont à confirmer en vrai ; certaines variantes de l'A7670E n'ont pas de voix.
- **Synchro à la maison** : demande la création des codes Google (voir le guide) ; pas encore essayée de bout en bout.
- **Caméra** : réglages à valider sur la carte V2.
- **Source d'alimentation** : la carte ne mesure pas directement le 12 V ni l'USB ; la source est déduite de la charge.
  Pour une vraie mesure, câbler un pont diviseur vers une entrée analogique (`BROCHE_MESURE_12V`, `BROCHE_MESURE_USB`).
- **GPS** : l'ordre des champs de `AT+CGNSSINFO` peut varier selon la version du modem.

Plan de test complet : [`docs/plan_de_test.md`](docs/plan_de_test.md).

---

## Documentation

- [Anatomie du firmware](docs/architecture_firmware.html) : diagramme interactif (tâches FreeRTOS, files et verrous, séquences, modem, BLE, mémoire). Télécharger le fichier et l'ouvrir dans un navigateur.
- [Protocole Bluetooth et Wi-Fi entre le module et l'appli](docs/protocole_ble.md)
- [Synchronisation au Wi-Fi de la maison](docs/synchro_maison.md)
- [Bus CAN de l'Indian](docs/canbus_indian.md)
- [Plan de test](docs/plan_de_test.md)
- [Application Android](android/README.md)
- [Documentation Waveshare ESP32-S3-A7670E-4G](https://docs.waveshare.com/ESP32-S3-A7670E-4G) et [FAQ](https://docs.waveshare.com/ESP32-S3-A7670E-4G/FAQ)

Licence : voir [LICENSE](LICENSE).
