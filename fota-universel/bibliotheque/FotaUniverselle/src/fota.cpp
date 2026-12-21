#include <esp_ota_ops.h>
#include "fota_interne.h"

// Défini dans le projet par FOTA_IDENTITE("nom", "version"). Si l'éditeur de liens dit
// « undefined reference to fota_identite », ajoutez cette ligne dans votre main.cpp.
extern "C" const char fota_identite[];

namespace {

bool   demarree = false;
char   nomDuProjet[33]  = "?";
char   versionDuProjet[33] = "?";
char   dateDuProjet[24] = "?";

// "@FOTA1@nom|version|Dec 21 2026 17:00:00@" → trois champs
void lireLIdentite() {
    const char* p = strstr(fota_identite, "@FOTA1@");
    if (p == nullptr) return;
    p += 7;
    char* champs[3] = {nomDuProjet, versionDuProjet, dateDuProjet};
    const size_t tailles[3] = {sizeof(nomDuProjet), sizeof(versionDuProjet), sizeof(dateDuProjet)};
    for (int i = 0; i < 3 && *p; i++) {
        size_t n = 0;
        while (*p && *p != '|' && *p != '@') {
            if (n + 1 < tailles[i]) champs[i][n++] = *p;
            p++;
        }
        champs[i][n] = '\0';
        if (*p) p++;
    }
}

// Ajoute « texte » entre guillemets au JSON, en échappant ce qui doit l'être.
void ajouterTexte(std::string& j, const char* texte) {
    j += '"';
    for (const char* c = texte; *c; c++) {
        if (*c == '"' || *c == '\\') { j += '\\'; j += *c; }
        else if ((uint8_t)*c >= 0x20) j += *c;
    }
    j += '"';
}

}  // namespace

namespace FotaInterne {

FotaReglages reglages;

const char* nomVisible() {
    return (reglages.nomVisible && *reglages.nomVisible) ? reglages.nomVisible : nomDuProjet;
}

bool cleCorrecte(const char* cle) {
    if (reglages.verifierCle) {
        if (reglages.verifierCle(cle ? cle : "")) return true;
        vTaskDelay(pdMS_TO_TICKS(1500));
        return false;
    }
    const char* attendue = reglages.cle ? reglages.cle : "";
    if (strcmp(cle ? cle : "", attendue) == 0) return true;
    // Le champ « clé » vide côté appli est envoyé comme « - » (pour garder le format « BEGIN t md5 clé »).
    if (*attendue == '\0' && cle && strcmp(cle, "-") == 0) return true;
    vTaskDelay(pdMS_TO_TICKS(1500));
    return false;
}

const char* nomDeLaPuce(uint16_t id) {
    switch (id) {
        case 0:  return "ESP32";
        case 2:  return "ESP32-S2";
        case 5:  return "ESP32-C3";
        case 9:  return "ESP32-S3";
        case 12: return "ESP32-C2";
        case 13: return "ESP32-C6";
        case 16: return "ESP32-H2";
        case 18: return "ESP32-P4";
        case 20: return "ESP32-C61";
        case 23: return "ESP32-C5";
        default: return "puce inconnue";
    }
}

uint16_t identifiantDeCettePuce() {
#ifdef CONFIG_IDF_FIRMWARE_CHIP_ID
    return CONFIG_IDF_FIRMWARE_CHIP_ID;
#elif defined(CONFIG_IDF_TARGET_ESP32S3)
    return 9;
#elif defined(CONFIG_IDF_TARGET_ESP32C3)
    return 5;
#elif defined(CONFIG_IDF_TARGET_ESP32S2)
    return 2;
#else
    return 0;
#endif
}

std::string infoJson() {
    static uint32_t tailleDuProgramme = 0;
    if (tailleDuProgramme == 0) tailleDuProgramme = ESP.getSketchSize();   // lecture de la flash : une fois

    const esp_partition_t* prochaine = esp_ota_get_next_update_partition(nullptr);
    const uint64_t mac = ESP.getEfuseMac();
    char texteMac[18];
    snprintf(texteMac, sizeof texteMac, "%02X:%02X:%02X:%02X:%02X:%02X", (uint8_t)(mac), (uint8_t)(mac >> 8),
             (uint8_t)(mac >> 16), (uint8_t)(mac >> 24), (uint8_t)(mac >> 32), (uint8_t)(mac >> 40));

    std::string j = "{\"protocole\":" + std::to_string(FOTA_VERSION_PROTOCOLE);
    j += ",\"nom\":";      ajouterTexte(j, nomVisible());
    j += ",\"projet\":";   ajouterTexte(j, nomDuProjet);
    j += ",\"version\":";  ajouterTexte(j, versionDuProjet);
    j += ",\"date\":";     ajouterTexte(j, dateDuProjet);
    j += ",\"puce\":";     ajouterTexte(j, nomDeLaPuce(identifiantDeCettePuce()));
    j += ",\"puce_id\":" + std::to_string(identifiantDeCettePuce());
    j += ",\"rev\":" + std::to_string(ESP.getChipRevision());
    j += ",\"flash\":" + std::to_string(ESP.getFlashChipSize());
    j += ",\"taille\":" + std::to_string(tailleDuProgramme);
    j += ",\"libre\":" + std::to_string(prochaine ? prochaine->size : 0);
    j += ",\"mac\":";      ajouterTexte(j, texteMac);
    j += ",\"cle\":";      j += (reglages.verifierCle || (reglages.cle && *reglages.cle)) ? "true" : "false";
    j += ",\"ble\":";      j += (FOTA_AVEC_BLE && reglages.bluetooth) ? "true" : "false";
#if FOTA_AVEC_WIFI
    j += ",\"wifi\":";     j += reglages.pointDAcces ? "true" : "false";
    j += ",\"ip\":";       ajouterTexte(j, FotaWifi::adresseSurLaBox().c_str());
#else
    j += ",\"wifi\":false,\"ip\":\"\"";
#endif
    j += ",\"port\":" + std::to_string(FOTA_PORT_HTTP);
    j += ",\"en_cours\":";  j += FotaSession::enCours() ? "true" : "false";
    j += "}";
    return j;
}

}  // namespace FotaInterne

namespace Fota {

bool demarrer(const FotaReglages& r) {
    if (demarree) return true;
    lireLIdentite();
    FotaInterne::reglages = r;
    bool reussi = true;
    FOTA_LOG("%s %s (%s)", nomDuProjet, versionDuProjet, dateDuProjet);
#if FOTA_AVEC_WIFI
    if (r.pointDAcces || r.reseauLocal) reussi &= FotaWifi::demarrer();
#endif
#if FOTA_AVEC_BLE
    if (r.bluetooth) reussi &= FotaBle::demarrer(nullptr);
#endif
    demarree = true;
    return reussi;
}

#if FOTA_AVEC_BLE
bool demarrerAvecServeurBle(FotaServeurBle* serveur, const FotaReglages& r) {
    if (demarree) return true;
    lireLIdentite();
    FotaInterne::reglages = r;
    FotaInterne::reglages.bluetooth = true;
    bool reussi = true;
#if FOTA_AVEC_WIFI
    if (r.pointDAcces || r.reseauLocal) reussi &= FotaWifi::demarrer();
#endif
    reussi &= FotaBle::demarrer(serveur);
    demarree = true;
    return reussi;
}
#endif

const char* uuidDuService() { return FOTA_UUID_SERVICE; }
bool enCours() { return FotaSession::enCours(); }
const char* nom() { lireLIdentite(); return nomDuProjet; }
const char* version() { lireLIdentite(); return versionDuProjet; }
const char* dateDeCompilation() { lireLIdentite(); return dateDuProjet; }

}  // namespace Fota
