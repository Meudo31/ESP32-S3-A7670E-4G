#pragma once
/* ══════════════════════════════════════════════════════════════════════════════
   FotaUniverselle : mise à jour du firmware par l'appli Android « FOTA ESP32 »,
   la même pour tous les projets ESP32 (ESP32, S2, S3, C3, C6…).

   Utilisation minimale (voir README.md) :

     #include <FotaUniverselle.h>
     FOTA_IDENTITE("Detecteur", "1.2.0");      // nom du projet + version, une seule fois (main.cpp)

     void setup() {
       FotaReglages reglages;
       reglages.cle = "ma-cle-ota";            // demandée par l'appli avant chaque mise à jour
       Fota::demarrer(reglages);
       ... vos tâches ...
     }

   Options de compilation (build_flags) :
     -D FOTA_NIMBLE      utiliser NimBLE-Arduino 1.4 au lieu du Bluetooth d'origine (Bluedroid)
     -D FOTA_SANS_BLE    pas de Bluetooth (automatique sur l'ESP32-S2, qui n'en a pas)
     -D FOTA_SANS_WIFI   pas de Wi-Fi (gagne ~450 Ko de flash ; envoi par Bluetooth seulement)
     -D FOTA_PORT_HTTP=… port du serveur de mise à jour (8032 par défaut)
   ══════════════════════════════════════════════════════════════════════════════ */

#include <Arduino.h>
#include <sdkconfig.h>
#include "fota_protocole.h"

#if defined(CONFIG_BT_ENABLED) && CONFIG_BT_ENABLED && !defined(FOTA_SANS_BLE)
#define FOTA_AVEC_BLE 1
#else
#define FOTA_AVEC_BLE 0
#endif

#if !defined(FOTA_SANS_WIFI)
#define FOTA_AVEC_WIFI 1
#else
#define FOTA_AVEC_WIFI 0
#endif

#if FOTA_AVEC_BLE
#ifdef FOTA_NIMBLE
class NimBLEServer;
using FotaServeurBle = NimBLEServer;
#else
class BLEServer;
using FotaServeurBle = BLEServer;
#endif
#endif

/* Nom du projet et version, écrits en clair dans le firmware.bin : l'appli les lit dans le fichier
   choisi et les compare à ceux de l'appareil, pour éviter d'envoyer le firmware d'un autre projet.
   « nom » et « version » doivent être des textes entre guillemets (ou des #define de textes). */
#define FOTA_IDENTITE(nom, version)                                                     \
    extern "C" __attribute__((used)) const char fota_identite[] =                       \
        "@FOTA1@" nom "|" version "|" __DATE__ " " __TIME__ "@"

struct FotaReglages {
    // Clé demandée par l'appli avant toute mise à jour (vide : aucune clé, déconseillé).
    const char* cle = "";
    // Facultatif : vérification de la clé par votre programme (ex. clé qui change pendant le fonctionnement).
    // Si présent, remplace « cle ».
    bool (*verifierCle)(const char* cle) = nullptr;
    // Nom visible en Bluetooth et dans l'appli. nullptr : le nom donné à FOTA_IDENTITE.
    const char* nomVisible = nullptr;
    // Service Bluetooth (ignoré sur une puce sans Bluetooth ou avec -D FOTA_SANS_BLE).
    bool bluetooth = true;
    // Envoi rapide par un Wi-Fi temporaire ouvert par l'ESP32 à la demande de l'appli (par Bluetooth).
    bool pointDAcces = true;
    // Serveur de mise à jour sur le Wi-Fi que votre programme ouvre déjà : la box (WiFi.begin) et/ou
    // son propre point d'accès (WiFi.softAP). L'appli le trouve sur ce réseau.
    bool reseauLocal = false;
    // Fermeture du Wi-Fi temporaire après ce délai sans échange.
    uint32_t dureePointDAccesS = 180;
    // Tâches de la bibliothèque.
    UBaseType_t priorite = 2;
    BaseType_t  coeur    = tskNO_AFFINITY;
    // Appelées au début d'une mise à jour (ex. mettre en pause vos tâches) et si elle échoue.
    void (*avantMiseAJour)() = nullptr;
    void (*apresEchec)()     = nullptr;
};

namespace Fota {

// Démarre la mise à jour par l'appli. Crée son propre serveur Bluetooth si besoin.
bool demarrer(const FotaReglages& reglages);

#if FOTA_AVEC_BLE
// Pour un projet qui a déjà SON serveur Bluetooth : ajoute le service de mise à jour à ce serveur.
// À appeler avant de lancer la publicité (advertising) ; ajoutez aussi Fota::uuidDuService() à
// la publicité pour que l'appli trouve l'appareil.
bool demarrerAvecServeurBle(FotaServeurBle* serveur, const FotaReglages& reglages);
#endif

const char* uuidDuService();

// true pendant la réception d'un firmware (vos tâches peuvent se mettre en pause).
bool enCours();

// Nom, version et date de compilation (tirés de FOTA_IDENTITE).
const char* nom();
const char* version();
const char* dateDeCompilation();

}  // namespace Fota
