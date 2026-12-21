#pragma once
// Partagé entre les fichiers de la bibliothèque (ne pas inclure dans un projet).
#include <string>
#include "FotaUniverselle.h"

// Messages sur le port série (rien ne s'affiche si Serial n'est pas démarré).
#define FOTA_LOG(format, ...) Serial.printf("[FOTA] " format "\n", ##__VA_ARGS__)

namespace FotaInterne {

// Réglages donnés à Fota::demarrer (copie).
extern FotaReglages reglages;

// Nom visible (réglages.nomVisible ou nom du projet).
const char* nomVisible();

// true si « cle » est la bonne clé OTA. Une mauvaise clé fait attendre 1,5 s (essais au hasard).
bool cleCorrecte(const char* cle);

// JSON décrivant l'appareil (caractéristique INFO et GET /fota/info).
std::string infoJson();

// Nom de la puce pour un identifiant d'image (en-tête du .bin, octets 12-13).
const char* nomDeLaPuce(uint16_t identifiant);
uint16_t identifiantDeCettePuce();

}  // namespace FotaInterne

// ─────────── Session de mise à jour : une seule à la fois, par Bluetooth OU par Wi-Fi ───────────
namespace FotaSession {

enum class Canal : uint8_t { AUCUN, BLE, WIFI };

// Chaque fonction renvoie "" si tout va bien, sinon la raison de l'échec (la session est alors annulée).
std::string commencer(Canal canal, size_t taille /* 0 = inconnue */, const char* md5);
std::string ecrire(Canal canal, const uint8_t* octets, size_t taille);
std::string terminer(Canal canal);   // vérifie l'image puis programme le redémarrage
void annuler(Canal canal, const char* raison);

bool enCours();
Canal canal();
uint32_t dernierEchangeMs();
void redemarrerDans(uint32_t ms);

}  // namespace FotaSession

#if FOTA_AVEC_BLE
namespace FotaBle {
bool demarrer(FotaServeurBle* serveurExistant);
}
#endif

#if FOTA_AVEC_WIFI
namespace FotaWifi {
bool demarrer();
// Ouvre le Wi-Fi temporaire (appelé à la demande de l'appli). Bloque jusqu'à 10 s.
bool ouvrirPointDAcces(std::string& nom, std::string& motDePasse, std::string& adresse, uint16_t& port);
bool pointDAccesOuvert();
void fermerPointDAcces();   // ex. envoi par Bluetooth : le Wi-Fi ouvert le ralentirait beaucoup
std::string adresseSurLaBox();   // "" si pas connecté à une box
}
#endif
