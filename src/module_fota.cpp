#include <FotaUniverselle.h>

#include "configuration.h"
#include "module_fota.h"
#include "module_journal.h"
#include "module_synchro.h"
#include "module_wifi.h"

// Nom du projet et version, écrits dans le firmware.bin : l'appli FOTA ESP32 refuse sans confirmation
// d'envoyer ici le firmware d'un autre projet.
FOTA_IDENTITE("Moto ESP32", VERSION_DU_FIRMWARE);

namespace {

bool cleCorrecte(const char* cle) {
    const bool correcte = motDePasseDuWifiCorrect(cle);
    if (!correcte) ecrireDansLeJournal("[FOTA] Clé refusée (mot de passe du Wi-Fi du module attendu).");
    return correcte;
}

void avantMiseAJour() {
    ecrireDansLeJournal("[FOTA] Réception d'un nouveau firmware par l'appli FOTA ESP32...");
    interrompreLaSynchronisation();   // le Wi-Fi et la mémoire vont à la mise à jour
}

void apresEchec() { ecrireDansLeJournal("[FOTA] Mise à jour abandonnée, l'ancien firmware reste en place."); }

} // namespace

bool demarrerModuleFota() {
    FotaReglages reglages;
    reglages.verifierCle = cleCorrecte;
    reglages.nomVisible = NOM_DU_WIFI_DU_MODULE;
    reglages.bluetooth = false;      // voir module_fota.h
    reglages.pointDAcces = false;    // le module a déjà son Wi-Fi permanent « Moto_ESP32 »
    reglages.reseauLocal = true;     // serveur sur ce Wi-Fi (et sur la box pendant une synchro)
    reglages.avantMiseAJour = avantMiseAJour;
    reglages.apresEchec = apresEchec;
    reglages.priorite = PRIORITE_NORMALE;
    const bool reussi = Fota::demarrer(reglages);
    if (reussi) ecrireDansLeJournal("[FOTA] Prêt pour l'appli FOTA ESP32 (port %u).", (unsigned)FOTA_PORT_HTTP);
    return reussi;
}
