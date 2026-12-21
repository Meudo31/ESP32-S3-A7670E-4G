// Session de mise à jour : écrit le firmware dans l'autre partition (le programme qui tourne n'est
// jamais effacé), vérifie l'image dès les premiers octets, puis le MD5, puis redémarre.
// Une seule session à la fois : un envoi par Bluetooth et un envoi par Wi-Fi ne peuvent pas se mélanger.
#include <Update.h>
#include <esp_timer.h>
#include "fota_interne.h"

namespace {

SemaphoreHandle_t verrou = nullptr;
FotaSession::Canal canalActif = FotaSession::Canal::AUCUN;
size_t   tailleAttendue = 0;   // 0 = inconnue (Wi-Fi)
size_t   tailleRecue = 0;
uint32_t dernierEchange = 0;
uint8_t  entete[36];           // début du fichier, pour le vérifier même s'il arrive en petits morceaux
size_t   enteteRecu = 0;
bool     enteteVerifie = false;
esp_timer_handle_t minuterieDeRedemarrage = nullptr;

void prendre() {
    if (verrou == nullptr) verrou = xSemaphoreCreateMutex();
    xSemaphoreTake(verrou, portMAX_DELAY);
}
void rendre() { xSemaphoreGive(verrou); }

// Vérifie le début d'une image d'application ESP32. Renvoie "" si elle convient.
std::string problemeDansLEntete(const uint8_t* o, size_t n) {
    if (n == 0 || o[0] != 0xE9) return "ce fichier n'est pas un firmware ESP32";
    if (n >= 14) {
        const uint16_t puce = o[12] | (o[13] << 8);
        if (puce != FotaInterne::identifiantDeCettePuce()) {
            return std::string("firmware compilé pour un ") + FotaInterne::nomDeLaPuce(puce) + ", cet appareil est un " +
                   FotaInterne::nomDeLaPuce(FotaInterne::identifiantDeCettePuce());
        }
    }
    if (n >= 36) {
        // Un programme porte sa description (esp_app_desc_t, mot magique 0xABCD5432) juste après l'en-tête
        // de l'image (24 octets) et celui du premier segment (8 octets). Un bootloader n'en a pas : c'est
        // le cas d'une image complète faite pour l'USB (adresse 0x0), qui empêcherait l'appareil de démarrer.
        const uint32_t magique = o[32] | (o[33] << 8) | (o[34] << 16) | ((uint32_t)o[35] << 24);
        if (magique != 0xABCD5432UL) return "image complète pour l'USB (adresse 0x0) : envoyer firmware.bin";
    }
    return "";
}

// À appeler verrou pris.
void abandonner(const char* raison) {
    if (canalActif == FotaSession::Canal::AUCUN) return;
    if (Update.isRunning()) Update.abort();
    canalActif = FotaSession::Canal::AUCUN;
    FOTA_LOG("Mise à jour abandonnée : %s", raison);
    if (FotaInterne::reglages.apresEchec) FotaInterne::reglages.apresEchec();
}

void redemarrer(void*) { ESP.restart(); }

}  // namespace

namespace FotaSession {

std::string commencer(Canal canal, size_t taille, const char* md5) {
    prendre();
    std::string erreur;
    const uint32_t maintenant = millis();
    if (canalActif != Canal::AUCUN && canalActif != canal && maintenant - dernierEchange < 10000) {
        erreur = canalActif == Canal::WIFI ? "un envoi par Wi-Fi est déjà en cours" : "un envoi par Bluetooth est déjà en cours";
        rendre();
        return erreur;
    }
    abandonner("nouvel envoi");
    if (Update.isRunning()) Update.abort();   // envoi précédent coupé net (téléphone parti)

    if (taille > 0 && !Update.begin(taille, U_FLASH)) erreur = Update.errorString();
    else if (taille == 0 && !Update.begin(UPDATE_SIZE_UNKNOWN, U_FLASH)) erreur = Update.errorString();
    else if (md5 && strlen(md5) == 32 && !Update.setMD5(md5)) erreur = "empreinte MD5 invalide";
    if (!erreur.empty()) {
        if (Update.isRunning()) Update.abort();
        rendre();
        return erreur;
    }
    canalActif = canal;
    tailleAttendue = taille;
    tailleRecue = 0;
    enteteRecu = 0;
    enteteVerifie = false;
    dernierEchange = maintenant;
    rendre();
    FOTA_LOG("Début de la mise à jour par %s (%u octets)", canal == Canal::BLE ? "Bluetooth" : "Wi-Fi", (unsigned)taille);
    if (FotaInterne::reglages.avantMiseAJour) FotaInterne::reglages.avantMiseAJour();
    return "";
}

std::string ecrire(Canal canal, const uint8_t* octets, size_t taille) {
    prendre();
    std::string erreur;
    if (canalActif != canal) {
        rendre();
        return "aucune mise à jour en cours";
    }
    dernierEchange = millis();
    if (!enteteVerifie) {
        const size_t aCopier = std::min(taille, sizeof(entete) - enteteRecu);
        memcpy(entete + enteteRecu, octets, aCopier);
        enteteRecu += aCopier;
        erreur = problemeDansLEntete(entete, enteteRecu);
        if (enteteRecu == sizeof(entete)) enteteVerifie = true;
    }
    if (erreur.empty() && tailleAttendue > 0 && tailleRecue + taille > tailleAttendue) erreur = "plus de données que prévu";
    if (erreur.empty() && Update.write((uint8_t*)octets, taille) != taille) erreur = Update.errorString();
    if (erreur.empty()) tailleRecue += taille;
    else abandonner(erreur.c_str());
    rendre();
    return erreur;
}

std::string terminer(Canal canal) {
    prendre();
    std::string erreur;
    if (canalActif != canal) erreur = "aucune mise à jour en cours";
    else if (!enteteVerifie) erreur = "fichier trop court";
    else if (tailleAttendue > 0 && tailleRecue != tailleAttendue)
        erreur = "reçu " + std::to_string(tailleRecue) + " octets sur " + std::to_string(tailleAttendue);
    else if (!Update.end(true)) erreur = Update.errorString();   // vérifie aussi le MD5 et l'image
    if (!erreur.empty()) {
        abandonner(erreur.c_str());
    } else {
        canalActif = Canal::AUCUN;
        FOTA_LOG("Mise à jour réussie (%u octets), redémarrage", (unsigned)tailleRecue);
        redemarrerDans(1500);   // laisse partir la réponse « DONE »
    }
    rendre();
    return erreur;
}

void annuler(Canal canal, const char* raison) {
    prendre();
    if (canalActif == canal) abandonner(raison);
    rendre();
}

bool enCours() { return canalActif != Canal::AUCUN; }
Canal canal() { return canalActif; }
uint32_t dernierEchangeMs() { return dernierEchange; }

void redemarrerDans(uint32_t ms) {
    if (minuterieDeRedemarrage == nullptr) {
        esp_timer_create_args_t args = {};
        args.callback = redemarrer;
        args.name = "fota_redemarrage";
        if (esp_timer_create(&args, &minuterieDeRedemarrage) != ESP_OK) { ESP.restart(); return; }
    }
    esp_timer_stop(minuterieDeRedemarrage);
    esp_timer_start_once(minuterieDeRedemarrage, (uint64_t)ms * 1000);
}

}  // namespace FotaSession
