// Mise à jour par Wi-Fi, deux façons :
//  1. point d'accès temporaire : l'appli le demande par Bluetooth (ordre WIFI), l'ESP32 ouvre un Wi-Fi
//     « FOTA-<nom>-<xxxx> » protégé par un mot de passe gardé en mémoire, le téléphone s'y connecte et
//     envoie le fichier en HTTP (une dizaine de secondes au lieu d'une minute ou deux en Bluetooth) ;
//  2. réseau local : votre programme connecte l'ESP32 à la box (WiFi.begin) ; la bibliothèque s'annonce
//     en mDNS (_fotaesp32._tcp) et l'appli le trouve sur le même réseau, sans Bluetooth.
#include "fota_interne.h"

#if FOTA_AVEC_WIFI

#include <ESPmDNS.h>
#include <Preferences.h>
#include <WebServer.h>
#include <WiFi.h>
#include <esp_random.h>
#if FOTA_AVEC_BLE && ESP_ARDUINO_VERSION_MAJOR < 3
#include <esp_coexist.h>
#define FOTA_PRIORITE_RADIO(p) esp_coex_preference_set(p)
#else
#define FOTA_PRIORITE_RADIO(p)
#endif

namespace FotaWifi { std::string adresseSurLaBox(); }

namespace {

WebServer*   serveur = nullptr;
TaskHandle_t tacheWifi = nullptr;
bool         serveurDemarre = false;
volatile bool ouvertureDemandee = false;
volatile bool pointDAcces = false;
wifi_mode_t  modeAvant = WIFI_OFF;
uint32_t     derniereActivite = 0;
std::string  nomDuPointDAcces;
std::string  motDePasse;
bool         mdnsAnnonce = false;
bool         staConnecteAvant = false;
volatile bool fermetureDemandee = false;

// ─────────────────────────────── HTTP ───────────────────────────────

std::string erreurHttp;
int         codeHttp = 200;

void repondreInfo() {
    derniereActivite = millis();
    const std::string j = FotaInterne::infoJson();
    serveur->sendHeader("Access-Control-Allow-Origin", "*");
    serveur->send(200, "application/json", j.c_str());
}

void recevoirUnMorceau() {
    HTTPUpload& envoi = serveur->upload();
    derniereActivite = millis();
    switch (envoi.status) {
        case UPLOAD_FILE_START:
            erreurHttp.clear();
            codeHttp = 200;
            FOTA_PRIORITE_RADIO(ESP_COEX_PREFER_WIFI);
            if (!FotaInterne::cleCorrecte(serveur->arg("cle").c_str())) {
                erreurHttp = "clé OTA incorrecte"; codeHttp = 403;
                break;
            }
            erreurHttp = FotaSession::commencer(FotaSession::Canal::WIFI, 0, serveur->arg("md5").c_str());
            if (!erreurHttp.empty()) codeHttp = 409;
            break;
        case UPLOAD_FILE_WRITE:
            if (!erreurHttp.empty()) break;
            erreurHttp = FotaSession::ecrire(FotaSession::Canal::WIFI, envoi.buf, envoi.currentSize);
            if (!erreurHttp.empty()) codeHttp = 400;
            break;
        case UPLOAD_FILE_END:
            if (!erreurHttp.empty()) break;
            erreurHttp = FotaSession::terminer(FotaSession::Canal::WIFI);
            if (!erreurHttp.empty()) codeHttp = 400;
            break;
        case UPLOAD_FILE_ABORTED:
            FotaSession::annuler(FotaSession::Canal::WIFI, "envoi interrompu");
            erreurHttp = "envoi interrompu"; codeHttp = 500;
            break;
    }
}

void terminerLEnvoi() {
    if (erreurHttp.empty() && codeHttp == 200) {
        serveur->send(200, "text/plain", "DONE");   // le redémarrage est déjà programmé (1,5 s)
    } else {
        FOTA_LOG("Envoi par Wi-Fi refusé : %s", erreurHttp.c_str());
        serveur->send(codeHttp, "text/plain; charset=utf-8", erreurHttp.c_str());
    }
}

void preparerLeServeur() {
    serveur = new WebServer(FOTA_PORT_HTTP);
    serveur->on("/ping", HTTP_GET, []() { derniereActivite = millis(); serveur->send(200, "text/plain", "ok"); });
    serveur->on("/fota/info", HTTP_GET, repondreInfo);
    serveur->on("/fota/firmware", HTTP_POST, terminerLEnvoi, recevoirUnMorceau);
    serveur->onNotFound([]() { serveur->send(404, "text/plain", "?"); });
}

// ─────────────────────────────── point d'accès ───────────────────────────────

void allumerLePointDAcces() {
    modeAvant = WiFi.getMode();
    const bool surLaBox = (modeAvant & WIFI_STA) && WiFi.isConnected();
    WiFi.mode((modeAvant & WIFI_STA) ? WIFI_AP_STA : WIFI_AP);
    // Même canal que la box si l'ESP32 y est connecté (une seule radio).
    const int canal = surLaBox ? WiFi.channel() : 6;
    WiFi.softAP(nomDuPointDAcces.c_str(), motDePasse.c_str(), canal, 0, 1);   // visible, un seul téléphone
    // Le point d'accès finit de démarrer dans une autre tâche : on attend qu'il ait son adresse.
    // (Un arrêt trop rapide pendant ce démarrage faisait planter lwIP sur le module moto.)
    for (int i = 0; i < 30 && WiFi.softAPIP() == IPAddress((uint32_t)0); i++) vTaskDelay(pdMS_TO_TICKS(100));
    vTaskDelay(pdMS_TO_TICKS(300));
    pointDAcces = true;
    derniereActivite = millis();
    FOTA_PRIORITE_RADIO(ESP_COEX_PREFER_WIFI);
    FOTA_LOG("Wi-Fi « %s » ouvert (%s, port %u)", nomDuPointDAcces.c_str(), WiFi.softAPIP().toString().c_str(),
             (unsigned)FOTA_PORT_HTTP);
}

void eteindreLePointDAcces() {
    vTaskDelay(pdMS_TO_TICKS(300));   // laisse lwIP finir d'envoyer
    WiFi.softAPdisconnect(true);
    vTaskDelay(pdMS_TO_TICKS(300));
    if (!(modeAvant & WIFI_STA)) WiFi.mode(WIFI_OFF);
    vTaskDelay(pdMS_TO_TICKS(200));
    FOTA_PRIORITE_RADIO(ESP_COEX_PREFER_BALANCE);
    pointDAcces = false;
    FOTA_LOG("Wi-Fi temporaire fermé");
}

// ─────────────────────────────── réseau local (box) ───────────────────────────────

std::string nomPourLeReseau() {
    std::string n = "fota-";
    for (const char* c = FotaInterne::nomVisible(); *c && n.size() < 24; c++) {
        const char l = tolower((unsigned char)*c);
        if ((l >= 'a' && l <= 'z') || (l >= '0' && l <= '9')) n += l;
        else if (n.back() != '-') n += '-';
    }
    char suffixe[6];
    snprintf(suffixe, sizeof suffixe, "-%04x", (unsigned)(ESP.getEfuseMac() >> 32) & 0xFFFF);
    return n + suffixe;
}

void annoncerSurLaBox() {
    const std::string nomReseau = nomPourLeReseau();
    MDNS.begin(nomReseau.c_str());   // échoue sans gravité si le projet a déjà démarré mDNS
    MDNS.addService(FOTA_SERVICE_MDNS, "tcp", FOTA_PORT_HTTP);
    MDNS.addServiceTxt(FOTA_SERVICE_MDNS, "tcp", "nom", FotaInterne::nomVisible());
    MDNS.addServiceTxt(FOTA_SERVICE_MDNS, "tcp", "version", Fota::version());
    MDNS.addServiceTxt(FOTA_SERVICE_MDNS, "tcp", "puce",
                       FotaInterne::nomDeLaPuce(FotaInterne::identifiantDeCettePuce()));
    mdnsAnnonce = true;
    FOTA_LOG("Visible sur le réseau : %s (%s.local, port %u)", FotaWifi::adresseSurLaBox().c_str(), nomReseau.c_str(),
             (unsigned)FOTA_PORT_HTTP);
}

// ─────────────────────────────── tâche ───────────────────────────────

void tache(void*) {
    preparerLeServeur();
    for (;;) {
        if (ouvertureDemandee) {
            ouvertureDemandee = false;
            if (!pointDAcces) allumerLePointDAcces();
            derniereActivite = millis();
        }

        // Wi-Fi ouvert par le projet lui-même : connexion à la box, ou point d'accès permanent du projet.
        const wifi_mode_t mode = WiFi.getMode();
        const bool surLaBox = FotaInterne::reglages.reseauLocal &&
                              (((mode & WIFI_STA) && WiFi.isConnected()) || ((mode & WIFI_AP) && !pointDAcces));
        if (surLaBox && !staConnecteAvant && !mdnsAnnonce) annoncerSurLaBox();
        staConnecteAvant = surLaBox;

        const bool serveurUtile = pointDAcces || surLaBox;
        if (serveurUtile && !serveurDemarre) { serveur->begin(); serveurDemarre = true; }
        if (!serveurUtile && serveurDemarre) { serveur->stop(); serveurDemarre = false; }

        if (serveurDemarre) serveur->handleClient();

        // Fermeture du Wi-Fi temporaire sur demande (envoi par Bluetooth) ou après un délai sans échange.
        bool fermer = fermetureDemandee;
        if (pointDAcces && !FotaSession::enCours() &&
            millis() - derniereActivite > FotaInterne::reglages.dureePointDAccesS * 1000UL)
            fermer = true;
        fermetureDemandee = false;
        if (pointDAcces && fermer) {
            if (serveurDemarre && !surLaBox) { serveur->stop(); serveurDemarre = false; }
            eteindreLePointDAcces();
        }

        if (serveurDemarre) vTaskDelay(pdMS_TO_TICKS(2));
        else ulTaskNotifyTake(pdTRUE, FotaInterne::reglages.reseauLocal ? pdMS_TO_TICKS(1000) : portMAX_DELAY);
    }
}

std::string tirerUnMotDePasse() {
    const char* lettres = "abcdefghjkmnpqrstuvwxyz23456789";
    std::string m;
    for (int i = 0; i < 12; i++) m += lettres[esp_random() % strlen(lettres)];
    return m;
}

}  // namespace

namespace FotaWifi {

bool demarrer() {
    // Mot de passe tiré une fois pour toutes : le téléphone se souvient du réseau déjà accepté.
    Preferences memoire;
    memoire.begin("fota", false);
    String m = memoire.getString("mdp", "");
    if (m.length() < 8) {
        m = tirerUnMotDePasse().c_str();
        memoire.putString("mdp", m);
    }
    memoire.end();
    motDePasse = m.c_str();

    char suffixe[6];
    snprintf(suffixe, sizeof suffixe, "-%04X", (unsigned)(ESP.getEfuseMac() >> 32) & 0xFFFF);
    nomDuPointDAcces = std::string("FOTA-") + FotaInterne::nomVisible();
    for (char& c : nomDuPointDAcces) if (c == ' ') c = '_';   // l'appli sépare les champs par des espaces
    if (nomDuPointDAcces.size() > 26) nomDuPointDAcces.resize(26);
    nomDuPointDAcces += suffixe;

    return xTaskCreatePinnedToCore(tache, "fota_wifi", 6144, nullptr, FotaInterne::reglages.priorite, &tacheWifi,
                                   FotaInterne::reglages.coeur) == pdPASS;
}

bool ouvrirPointDAcces(std::string& nom, std::string& mdp, std::string& adresse, uint16_t& port) {
    if (tacheWifi == nullptr) return false;
    ouvertureDemandee = true;
    xTaskNotifyGive(tacheWifi);
    for (int i = 0; i < 100 && !pointDAcces; i++) vTaskDelay(pdMS_TO_TICKS(100));
    if (!pointDAcces) return false;
    derniereActivite = millis();
    nom = nomDuPointDAcces;
    mdp = motDePasse;
    adresse = WiFi.softAPIP().toString().c_str();
    port = FOTA_PORT_HTTP;
    return true;
}

bool pointDAccesOuvert() { return pointDAcces; }

void fermerPointDAcces() {
    if (!pointDAcces || tacheWifi == nullptr) return;
    fermetureDemandee = true;
    xTaskNotifyGive(tacheWifi);
}

std::string adresseSurLaBox() {
    const wifi_mode_t mode = WiFi.getMode();
    if ((mode & WIFI_STA) && WiFi.isConnected()) return WiFi.localIP().toString().c_str();
    if ((mode & WIFI_AP) && !pointDAcces && FotaInterne::reglages.reseauLocal) return WiFi.softAPIP().toString().c_str();
    return "";
}

}  // namespace FotaWifi

#endif  // FOTA_AVEC_WIFI
