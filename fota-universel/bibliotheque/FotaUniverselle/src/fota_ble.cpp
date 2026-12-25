// Service Bluetooth de mise à jour : INFO (lecture), ORDRE (écriture + notification), DONNEES (écriture).
// La pile Bluetooth ne fait que déposer ce qu'elle reçoit dans une file ; l'écriture en flash se fait
// dans la tâche « fota_ble » pour ne jamais bloquer le Bluetooth. Le téléphone écrit AVEC réponse :
// quand la file est pleine, la réponse attend, et le téléphone ralentit de lui-même.
#include "fota_interne.h"

#if FOTA_AVEC_BLE

#ifdef FOTA_NIMBLE
#include <NimBLEDevice.h>
#define BLE_PREFIXE(x) NimBLE##x
#define PROPRIETE(x) NIMBLE_PROPERTY::x
#else
#include <BLEDevice.h>
#include <BLE2902.h>
#define BLE_PREFIXE(x) BLE##x
#define PROPRIETE(x) BLECharacteristic::PROPERTY_##x
#endif

using Caracteristique = BLE_PREFIXE(Characteristic);
using Rappels = BLE_PREFIXE(CharacteristicCallbacks);

namespace {

enum class Type : uint8_t { ORDRE, MORCEAU, DECONNEXION };

struct Message {
    Type     type;
    uint16_t taille;
    uint8_t  octets[FOTA_MORCEAU_MAX];
};

QueueHandle_t   file = nullptr;
Caracteristique* carInfo = nullptr;
Caracteristique* carOrdre = nullptr;
Caracteristique* carDonnees = nullptr;
bool erreurDejaSignalee = false;   // un seul « ERR » pour une rafale de morceaux refusés

// Copie la valeur écrite par le téléphone (std::string, String ou NimBLEAttValue selon la version).
template <typename V>
size_t copier(const V& valeur, uint8_t* destination, size_t max) {
    const size_t n = std::min((size_t)valeur.length(), max);
    memcpy(destination, (const uint8_t*)valeur.c_str(), n);
    return n;
}

void deposer(Type type, Caracteristique* c, TickType_t attente) {
    static Message m;   // appelé seulement depuis la tâche Bluetooth : un seul à la fois
    m.type = type;
    m.taille = c ? (uint16_t)copier(c->getValue(), m.octets, sizeof m.octets) : 0;
    xQueueSend(file, &m, attente);
}

void repondre(const std::string& texte) {
    carOrdre->setValue((uint8_t*)texte.data(), texte.size());
    carOrdre->notify();
}

void mettreAJourInfo() {
    const std::string j = FotaInterne::infoJson();
    carInfo->setValue((uint8_t*)j.data(), j.size());
}

// ─────────────────────────────── rappels de la pile Bluetooth ───────────────────────────────

class RappelsOrdre : public Rappels {
    void onWrite(Caracteristique* c) override { deposer(Type::ORDRE, c, pdMS_TO_TICKS(1000)); }
};

class RappelsDonnees : public Rappels {
    void onWrite(Caracteristique* c) override { deposer(Type::MORCEAU, c, pdMS_TO_TICKS(3000)); }
};

class RappelsInfo : public Rappels {
    void onRead(Caracteristique*) override { mettreAJourInfo(); }
};

#ifdef FOTA_NIMBLE
class RappelsServeur : public NimBLEServerCallbacks {
    void onConnect(NimBLEServer* s, ble_gap_conn_desc* d) override {
        // Intervalle de connexion court (7,5-15 ms) : envoi plus rapide.
        s->updateConnParams(d->conn_handle, 6, 12, 0, 400);
    }
    void onDisconnect(NimBLEServer*) override { deposer(Type::DECONNEXION, nullptr, 0); }
};
#else
class RappelsServeur : public BLEServerCallbacks {
    void onConnect(BLEServer*) override {}
    void onDisconnect(BLEServer* s) override {
        deposer(Type::DECONNEXION, nullptr, 0);
        s->startAdvertising();   // le Bluetooth d'origine ne relance pas la publicité tout seul
    }
};
#endif

// ─────────────────────────────── traitement (tâche fota_ble) ───────────────────────────────

void traiterUnOrdre(const Message& m) {
    char texte[160];
    const size_t n = std::min((size_t)m.taille, sizeof texte - 1);
    memcpy(texte, m.octets, n);
    texte[n] = '\0';

    if (strncmp(texte, "BEGIN ", 6) == 0) {
        unsigned long taille = 0;
        char md5[40] = {0}, cle[80] = {0};
        if (sscanf(texte + 6, "%lu %39s %79s", &taille, md5, cle) < 3 || taille == 0) {
            repondre("ERR format : BEGIN <taille> <md5> <clé>");
            return;
        }
        if (!FotaInterne::cleCorrecte(cle)) { repondre("ERR clé OTA incorrecte"); return; }
        erreurDejaSignalee = false;
#if FOTA_AVEC_WIFI
        // Wi-Fi temporaire resté ouvert (essai Wi-Fi raté) : les deux radios partagent l'antenne et le
        // Bluetooth tombait à 1 Ko/s sur le module moto. On le ferme.
        FotaWifi::fermerPointDAcces();
#endif
        const std::string e = FotaSession::commencer(FotaSession::Canal::BLE, taille, md5);
        repondre(e.empty() ? "OK" : "ERR " + e);
    } else if (strcmp(texte, "END") == 0) {
        const std::string e = FotaSession::terminer(FotaSession::Canal::BLE);
        repondre(e.empty() ? "DONE" : "ERR " + e);
    } else if (strcmp(texte, "ABORT") == 0) {
        FotaSession::annuler(FotaSession::Canal::BLE, "annulée par l'appli");
        repondre("OK");
    } else if (strncmp(texte, "WIFI", 4) == 0) {
#if FOTA_AVEC_WIFI
        if (!FotaInterne::reglages.pointDAcces) { repondre("ERR Wi-Fi désactivé dans ce firmware"); return; }
        if (!FotaInterne::cleCorrecte(texte[4] == ' ' ? texte + 5 : "")) { repondre("ERR clé OTA incorrecte"); return; }
        std::string nom, motDePasse, adresse;
        uint16_t port = 0;
        if (!FotaWifi::ouvrirPointDAcces(nom, motDePasse, adresse, port)) { repondre("ERR Wi-Fi impossible à ouvrir"); return; }
        repondre("WIFI " + nom + " " + motDePasse + " " + adresse + " " + std::to_string(port));
#else
        repondre("ERR Wi-Fi absent de ce firmware");
#endif
    } else if (strncmp(texte, "REDEMARRER", 10) == 0) {
        if (!FotaInterne::cleCorrecte(texte[10] == ' ' ? texte + 11 : "")) { repondre("ERR clé OTA incorrecte"); return; }
        repondre("OK");
        FotaSession::redemarrerDans(800);
    } else {
        repondre("ERR ordre inconnu");
    }
}

void tache(void*) {
    static Message m;
    for (;;) {
        if (xQueueReceive(file, &m, pdMS_TO_TICKS(1000)) == pdPASS) {
            switch (m.type) {
                case Type::ORDRE: traiterUnOrdre(m); break;
                case Type::MORCEAU: {
                    const std::string e = FotaSession::ecrire(FotaSession::Canal::BLE, m.octets, m.taille);
                    // Après une erreur, l'appli continue d'envoyer quelques morceaux : on ne le dit qu'une fois.
                    if (!e.empty() && !erreurDejaSignalee) { erreurDejaSignalee = true; repondre("ERR " + e); }
                    break;
                }
                case Type::DECONNEXION: FotaSession::annuler(FotaSession::Canal::BLE, "téléphone déconnecté"); break;
            }
        }
        // Envoi Bluetooth abandonné sans déconnexion visible (serveur Bluetooth du projet) : 15 s sans morceau.
        if (FotaSession::canal() == FotaSession::Canal::BLE && millis() - FotaSession::dernierEchangeMs() > 15000) {
            FotaSession::annuler(FotaSession::Canal::BLE, "plus rien reçu depuis 15 s");
        }
    }
}

}  // namespace

namespace FotaBle {

bool demarrer(FotaServeurBle* serveur) {
    file = xQueueCreate(4, sizeof(Message));
    if (file == nullptr) return false;

    const bool serveurAMoi = (serveur == nullptr);
    if (serveurAMoi) {
        if (BLE_PREFIXE(Device)::getInitialized()) {
            FOTA_LOG("Le Bluetooth est déjà utilisé par le projet : appeler Fota::demarrerAvecServeurBle(serveur, reglages)");
            return false;
        }
        BLE_PREFIXE(Device)::init(FotaInterne::nomVisible());
        serveur = BLE_PREFIXE(Device)::createServer();
        serveur->setCallbacks(new RappelsServeur());
    }
    BLE_PREFIXE(Device)::setMTU(517);

#ifdef FOTA_NIMBLE
    auto* service = serveur->createService(FOTA_UUID_SERVICE);
#else
    auto* service = serveur->createService(BLEUUID(FOTA_UUID_SERVICE), 16);
#endif
    carInfo = service->createCharacteristic(FOTA_UUID_INFO, PROPRIETE(READ));
    carInfo->setCallbacks(new RappelsInfo());
    carOrdre = service->createCharacteristic(FOTA_UUID_ORDRE, PROPRIETE(WRITE) | PROPRIETE(NOTIFY));
    carOrdre->setCallbacks(new RappelsOrdre());
    carDonnees = service->createCharacteristic(FOTA_UUID_DONNEES, PROPRIETE(WRITE) | PROPRIETE(WRITE_NR));
    carDonnees->setCallbacks(new RappelsDonnees());
#ifndef FOTA_NIMBLE
    carOrdre->addDescriptor(new BLE2902());   // abonnement aux notifications
#endif
    mettreAJourInfo();
    service->start();

    if (serveurAMoi) {
        // Publicité : l'UUID du service (c'est ce que cherche l'appli) ; le nom va dans la réponse au scan
        // (les deux ensemble ne tiennent pas dans les 31 octets d'une annonce).
        auto* publicite = BLE_PREFIXE(Device)::getAdvertising();
        BLE_PREFIXE(AdvertisementData) annonce, reponse;
        annonce.setFlags(0x06);
        annonce.setCompleteServices(BLE_PREFIXE(UUID)(FOTA_UUID_SERVICE));
        reponse.setName(FotaInterne::nomVisible());
        publicite->setAdvertisementData(annonce);
        publicite->setScanResponseData(reponse);
        publicite->start();
    }
    FOTA_LOG("Bluetooth prêt, visible sous le nom « %s »", FotaInterne::nomVisible());

    return xTaskCreatePinnedToCore(tache, "fota_ble", 4096, nullptr, FotaInterne::reglages.priorite, nullptr,
                                   FotaInterne::reglages.coeur) == pdPASS;
}

}  // namespace FotaBle

#endif  // FOTA_AVEC_BLE
