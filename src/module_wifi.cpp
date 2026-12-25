#include <WiFi.h>
#include <WebServer.h>
#include <DNSServer.h>
#include <Update.h>
#include <Preferences.h>
#include <esp_random.h>
#include <esp_coexist.h>

#include "configuration.h"
#include "module_wifi.h"
#include "module_carte_sd.h"
#include "module_journal.h"
#include "module_mise_a_jour.h"
#include "module_systeme.h"
#include "module_synchro.h"
#include "module_page_web.h"

namespace {

const char*    NOM_DU_WIFI                   = NOM_DU_WIFI_DU_MODULE;
const size_t   TAILLE_DU_TAMPON              = 16 * 1024;   // écritures sur la carte SD par paquets de 16 Ko
const uint8_t  CANAL_DU_WIFI                 = 6;
const uint8_t  TELEPHONES_AU_MAXIMUM         = 2;

WebServer        serveur(80);
DNSServer        serveurDeNoms;     // répond 192.168.4.1 à tous les noms : le téléphone ouvre la page tout seul
String           motDePasseDuWifi;
volatile bool    motDePassePersonnel = false;   // false = encore 12345678 : la page oblige à le changer
volatile uint32_t nouveauMotDePasseAAppliquerMs = 0;   // 0 = rien à faire
volatile bool    ouvertureDemandee = false;
volatile bool    ouvert            = false;
uint32_t         derniereActivite  = 0;
TaskHandle_t     tacheWifi         = nullptr;
SemaphoreHandle_t verrouDuMotDePasse = nullptr;

// Le Wi-Fi et le Bluetooth partagent la même antenne. Point d'accès ouvert mais sans transfert :
// priorité au Bluetooth (sinon le téléphone perd la liaison Bluetooth, raison 0x22). Pendant un
// transfert Wi-Fi : priorité au Wi-Fi. Sans Bluetooth (LIAISON_BLUETOOTH = 0), rien à partager.
void prioriteRadio(esp_coex_prefer_t priorite) {
#if LIAISON_BLUETOOTH
    esp_coex_preference_set(priorite);
#else
    (void)priorite;
#endif
}

// Tant que le mot de passe d'origine n'est pas changé, la page n'a droit qu'à l'écran de changement.
bool accesRefuse() { return !motDePassePersonnel; }

// ─────────────────────────────── Envoi d'un fichier vers la carte SD ───────────────────────────────

struct FichierRecu {
    File     fichier;
    String   cheminFinal;
    String   cheminTemporaire;
    uint8_t* tampon = nullptr;
    size_t   remplissage = 0;
    size_t   octets = 0;
    bool     erreur = false;
    String   message;
};
FichierRecu recu;

bool ecrireLeTampon() {
    if (recu.remplissage == 0) return true;
    bool reussi = false;
    if (prendreLaCarteSD(8000)) {
        reussi = recu.fichier && recu.fichier.write(recu.tampon, recu.remplissage) == recu.remplissage;
        rendreLaCarteSD();
    }
    recu.remplissage = 0;
    return reussi;
}

void oublierLeFichierRecu(bool effacer) {
    if (recu.fichier && prendreLaCarteSD(8000)) {
        recu.fichier.close();
        rendreLaCarteSD();
    }
    if (effacer && recu.cheminTemporaire.length() > 0) supprimerFichierOuDossier(recu.cheminTemporaire.c_str());
    free(recu.tampon);
    recu = FichierRecu();
}

void recevoirUnMorceauDeFichier() {
    HTTPUpload& envoi = serveur.upload();
    derniereActivite = millis();
    switch (envoi.status) {
        case UPLOAD_FILE_START: {
            prioriteRadio(ESP_COEX_PREFER_WIFI);
            oublierLeFichierRecu(true);
            if (accesRefuse()) { recu.erreur = true; recu.message = "Change d'abord le mot de passe du Wi-Fi"; break; }
            recu.cheminFinal = serveur.arg("chemin");
            if (!recu.cheminFinal.startsWith("/") || recu.cheminFinal.endsWith("/")) {
                recu.erreur = true; recu.message = "Chemin invalide"; break;
            }
            recu.cheminTemporaire = recu.cheminFinal + ".part";
            recu.tampon = (uint8_t*)ps_malloc(TAILLE_DU_TAMPON);
            {   // crée le dossier d'arrivée s'il n'existe pas (ex. /cartes/15/16584/ pour une tuile de carte)
                const String dossier = recu.cheminFinal.substring(0, recu.cheminFinal.lastIndexOf('/'));
                if (dossier.length() > 0) creerUnDossier(dossier.c_str());
            }
            supprimerFichierOuDossier(recu.cheminTemporaire.c_str());
            if (recu.tampon != nullptr && prendreLaCarteSD(8000)) {
                recu.fichier = systemeDeFichiersDeLaCarteSD().open(recu.cheminTemporaire, FILE_WRITE);
                rendreLaCarteSD();
            }
            if (!recu.fichier) { recu.erreur = true; recu.message = "Impossible de créer le fichier (carte SD ?)"; }
            break;
        }
        case UPLOAD_FILE_WRITE: {
            if (recu.erreur) break;
            const uint8_t* octets = envoi.buf;
            size_t reste = envoi.currentSize;
            while (reste > 0 && !recu.erreur) {
                const size_t aCopier = min(reste, TAILLE_DU_TAMPON - recu.remplissage);
                memcpy(recu.tampon + recu.remplissage, octets, aCopier);
                recu.remplissage += aCopier;
                recu.octets += aCopier;
                octets += aCopier;
                reste -= aCopier;
                if (recu.remplissage == TAILLE_DU_TAMPON && !ecrireLeTampon()) {
                    recu.erreur = true; recu.message = "Écriture sur la carte SD impossible";
                }
            }
            break;
        }
        case UPLOAD_FILE_END:
            if (!recu.erreur && !ecrireLeTampon()) { recu.erreur = true; recu.message = "Écriture sur la carte SD impossible"; }
            break;
        case UPLOAD_FILE_ABORTED:
            recu.erreur = true; recu.message = "Envoi interrompu";
            break;
    }
}

void terminerLEnvoiDUnFichier() {
    if (accesRefuse()) { serveur.send(403, "text/plain", "Change d'abord le mot de passe du Wi-Fi"); oublierLeFichierRecu(true); return; }
    bool reussi = !recu.erreur && recu.cheminFinal.length() > 0;
    if (reussi) {
        if (recu.fichier && prendreLaCarteSD(8000)) { recu.fichier.close(); rendreLaCarteSD(); }
        supprimerFichierOuDossier(recu.cheminFinal.c_str());
        reussi = renommerOuDeplacer(recu.cheminTemporaire.c_str(), recu.cheminFinal.c_str());
        if (!reussi) recu.message = "Impossible de renommer le fichier reçu";
    }
    ecrireDansLeJournal("[WIFI] Réception de %s (%u octets) : %s.", recu.cheminFinal.c_str(), (unsigned)recu.octets,
                        reussi ? "OK" : recu.message.c_str());
    if (reussi) serveur.send(200, "text/plain", "OK");
    else        serveur.send(500, "text/plain", recu.message.length() ? recu.message : String("Échec"));
    oublierLeFichierRecu(!reussi);
}

// ─────────────────────────────── Téléchargement d'un fichier de la carte SD ───────────────────────────────

// Type du fichier d'après son extension : la page affiche directement les photos et les textes.
const char* typeDuFichier(const String& chemin) {
    String c = chemin;
    c.toLowerCase();
    if (c.endsWith(".jpg") || c.endsWith(".jpeg")) return "image/jpeg";
    if (c.endsWith(".png"))  return "image/png";
    if (c.endsWith(".txt") || c.endsWith(".log")) return "text/plain; charset=utf-8";
    if (c.endsWith(".csv"))  return "text/csv; charset=utf-8";
    if (c.endsWith(".json")) return "application/json";
    if (c.endsWith(".htm") || c.endsWith(".html")) return "text/html; charset=utf-8";
    if (c.endsWith(".wav"))  return "audio/wav";
    if (c.endsWith(".mp3"))  return "audio/mpeg";
    if (c.endsWith(".amr"))  return "audio/amr";
    return "application/octet-stream";
}

// Envoie un fichier de la carte SD. telechargement : le navigateur l'enregistre sous son nom.
// dureeEnCacheS : combien de temps le navigateur peut le garder sans redemander (0 = toujours redemander).
void envoyerUnFichierDeLaCarteSD(const String& chemin, bool telechargement, uint32_t dureeEnCacheS) {
    File fichier;
    if (prendreLaCarteSD(8000)) {
        // exists() d'abord : open() sur un fichier absent écrit une erreur sur le port série (une par tuile de carte !)
        if (systemeDeFichiersDeLaCarteSD().exists(chemin)) fichier = systemeDeFichiersDeLaCarteSD().open(chemin, FILE_READ);
        rendreLaCarteSD();
    }
    if (!fichier || fichier.isDirectory()) {
        serveur.send(404, "text/plain", "Fichier introuvable");
        return;
    }
    const size_t taille = fichier.size();
    uint8_t* tampon = (uint8_t*)ps_malloc(TAILLE_DU_TAMPON);
    if (tampon == nullptr) {
        fichier.close();
        serveur.send(500, "text/plain", "Mémoire insuffisante");
        return;
    }
    if (telechargement) {
        serveur.sendHeader("Content-Disposition", "attachment; filename=\"" + chemin.substring(chemin.lastIndexOf('/') + 1) + "\"");
    }
    serveur.sendHeader("Cache-Control", dureeEnCacheS ? "max-age=" + String(dureeEnCacheS) : String("no-cache"));
    serveur.setContentLength(taille);
    serveur.send(200, typeDuFichier(chemin), "");
    size_t envoyes = 0;
    while (envoyes < taille) {
        size_t lus = 0;
        if (prendreLaCarteSD(8000)) {   // la carte n'est prise que le temps de lire 16 Ko
            lus = fichier.read(tampon, min(TAILLE_DU_TAMPON, taille - envoyes));
            rendreLaCarteSD();
        }
        if (lus == 0) break;
        if (serveur.client().write(tampon, lus) != lus) break;
        envoyes += lus;
        derniereActivite = millis();
    }
    free(tampon);
    if (prendreLaCarteSD(8000)) { fichier.close(); rendreLaCarteSD(); }
    if (dureeEnCacheS == 0) ecrireDansLeJournal("[WIFI] Envoi de %s : %u / %u octets.", chemin.c_str(), (unsigned)envoyes, (unsigned)taille);
}

void envoyerUnFichierAuTelephone() {
    derniereActivite = millis();
    if (accesRefuse()) { serveur.send(403, "text/plain", "Change d'abord le mot de passe du Wi-Fi"); return; }
    envoyerUnFichierDeLaCarteSD(serveur.arg("chemin"), serveur.hasArg("dl"), 0);
}

// Tuiles de la carte GPS : /tuiles/<zoom>/<x>/<y>.png est lu dans /cartes/<zoom>/<x>/<y>.png sur la carte SD.
// Le navigateur les garde 30 jours. Une tuile absente répond 404 : la page la charge alors par Internet
// (si le téléphone a la 4G) et l'enregistre ici pour la prochaine fois.
void envoyerUneTuileDeCarte() {
    if (accesRefuse()) { serveur.send(403, "text/plain", "Change d'abord le mot de passe du Wi-Fi"); return; }
    const String chemin = "/cartes" + serveur.uri().substring(strlen("/tuiles"));
    if (chemin.indexOf("..") >= 0) { serveur.send(400, "text/plain", "Chemin invalide"); return; }
    envoyerUnFichierDeLaCarteSD(chemin, false, 30UL * 24 * 3600);
}

// ─────────────────────────────── Mise à jour du firmware ───────────────────────────────

bool   erreurDeMiseAJour = false;
String messageDeMiseAJour;

void recevoirUnMorceauDeFirmware() {
    HTTPUpload& envoi = serveur.upload();
    derniereActivite = millis();
    switch (envoi.status) {
        case UPLOAD_FILE_START:
            prioriteRadio(ESP_COEX_PREFER_WIFI);
            erreurDeMiseAJour = false;
            messageDeMiseAJour = "";
            if (accesRefuse()) { erreurDeMiseAJour = true; messageDeMiseAJour = "Change d'abord le mot de passe du Wi-Fi"; break; }
            annulerLaMiseAJourEnCours();   // au cas où une mise à jour par Bluetooth serait en cours
            // Un envoi précédent coupé net (téléphone parti) laisse Update « en cours » : sans ça,
            // toutes les mises à jour suivantes seraient refusées jusqu'au redémarrage du module.
            if (Update.isRunning()) Update.abort();
            ecrireDansLeJournal("[WIFI] Mise à jour du firmware reçue par Wi-Fi...");
            if (!Update.begin(UPDATE_SIZE_UNKNOWN)) { erreurDeMiseAJour = true; messageDeMiseAJour = Update.errorString(); }
            break;
        case UPLOAD_FILE_WRITE:
            if (!erreurDeMiseAJour && envoi.totalSize == 0) {   // tout premier morceau (totalSize n'est compté qu'après)
                const char* probleme = problemeDansLeDebutDuFirmware(envoi.buf, envoi.currentSize);
                if (probleme != nullptr) { Update.abort(); erreurDeMiseAJour = true; messageDeMiseAJour = probleme; }
            }
            if (!erreurDeMiseAJour && Update.write(envoi.buf, envoi.currentSize) != envoi.currentSize) {
                erreurDeMiseAJour = true; messageDeMiseAJour = Update.errorString();
            }
            break;
        case UPLOAD_FILE_END:
            if (!erreurDeMiseAJour && !Update.end(true)) { erreurDeMiseAJour = true; messageDeMiseAJour = Update.errorString(); }
            break;
        case UPLOAD_FILE_ABORTED:
            Update.abort();
            erreurDeMiseAJour = true; messageDeMiseAJour = "Envoi interrompu";
            break;
    }
}

void terminerLaMiseAJour() {
    if (accesRefuse() && !erreurDeMiseAJour) { erreurDeMiseAJour = true; messageDeMiseAJour = "Change d'abord le mot de passe du Wi-Fi"; }
    if (erreurDeMiseAJour) {
        ecrireDansLeJournal("[WIFI] Mise à jour refusée : %s.", messageDeMiseAJour.c_str());
        serveur.send(500, "text/plain", messageDeMiseAJour);
        return;
    }
    ecrireDansLeJournal("[WIFI] Mise à jour vérifiée, redémarrage.");
    serveur.send(200, "text/plain", "OK");
    redemarrerDansQuelquesInstants(1500);
}

// ─────────────────────────────── Point d'accès ───────────────────────────────

void preparerLeServeur() {
    serveur.on("/ping", HTTP_GET, []() { derniereActivite = millis(); serveur.send(200, "text/plain", "ok"); });
    serveur.on("/fichier", HTTP_GET, envoyerUnFichierAuTelephone);
    serveur.on("/fichier", HTTP_POST, terminerLEnvoiDUnFichier, recevoirUnMorceauDeFichier);
    serveur.on("/firmware", HTTP_POST, terminerLaMiseAJour, recevoirUnMorceauDeFirmware);
    ajouterLaPageWeb(serveur);
    // Toute autre adresse (test d'Internet du téléphone, site tapé par erreur) renvoie vers la page :
    // c'est ce qui fait apparaître « Se connecter au réseau » sur le téléphone, qui ouvre alors la page.
    serveur.onNotFound([]() {
        if (serveur.uri().startsWith("/tuiles/") && serveur.method() == HTTP_GET) {
            envoyerUneTuileDeCarte();
        } else if (serveur.hostHeader() != ADRESSE_DE_LA_PAGE_WEB) {
            serveur.sendHeader("Location", "http://" ADRESSE_DE_LA_PAGE_WEB "/", true);
            serveur.send(302, "text/plain", "");
        } else {
            serveur.send(404, "text/plain", "Adresse inconnue");
        }
    });
}

String copieDuMotDePasse() {
    xSemaphoreTake(verrouDuMotDePasse, portMAX_DELAY);
    const String copie = motDePasseDuWifi;
    xSemaphoreGive(verrouDuMotDePasse);
    return copie;
}

void allumer() {
    // Le Wi-Fi de la maison (synchro) peut tourner en même temps : on le garde s'il est là.
    WiFi.mode((WiFi.getMode() & WIFI_MODE_STA) ? WIFI_AP_STA : WIFI_AP);
    WiFi.softAPConfig(IPAddress(192, 168, 4, 1), IPAddress(192, 168, 4, 1), IPAddress(255, 255, 255, 0));
    WiFi.softAP(NOM_DU_WIFI, copieDuMotDePasse().c_str(), CANAL_DU_WIFI, 0, TELEPHONES_AU_MAXIMUM);
    // Le démarrage du point d'accès finit dans une autre tâche (lwIP, cœur 0) : on attend qu'il soit
    // vraiment prêt. Sans cette attente, un arrêt rapide (WIFI_OFF juste après WIFI_ON) coupait le Wi-Fi
    // pendant que lwIP l'utilisait encore : plantage LoadProhibited dans ieee80211_output (0.7.2).
    WiFi.waitStatusBits(AP_STARTED_BIT, 3000);
    prioriteRadio(ESP_COEX_PREFER_BT);
    vTaskDelay(pdMS_TO_TICKS(300));
    serveur.begin();
    serveurDeNoms.setErrorReplyCode(DNSReplyCode::NoError);
    serveurDeNoms.start(53, "*", WiFi.softAPIP());
    ouvert = true;
    derniereActivite = millis();
    ecrireDansLeJournal("[WIFI] Point d'accès %s ouvert : page http://%s%s.", NOM_DU_WIFI, WiFi.softAPIP().toString().c_str(),
                        motDePassePersonnel ? "" : " (mot de passe d'origine 12345678, à changer)");
}

// Nouveau mot de passe : le point d'accès repart avec lui (le téléphone est déconnecté et doit
// se reconnecter avec le nouveau mot de passe).
void appliquerLeNouveauMotDePasse() {
    serveurDeNoms.stop();
    vTaskDelay(pdMS_TO_TICKS(200));
    WiFi.softAPdisconnect(false);
    vTaskDelay(pdMS_TO_TICKS(300));
    WiFi.softAP(NOM_DU_WIFI, copieDuMotDePasse().c_str(), CANAL_DU_WIFI, 0, TELEPHONES_AU_MAXIMUM);
    WiFi.waitStatusBits(AP_STARTED_BIT, 3000);
    serveurDeNoms.start(53, "*", WiFi.softAPIP());
    ecrireDansLeJournal("[WIFI] Point d'accès relancé avec le nouveau mot de passe%s.",
                        motDePassePersonnel ? "" : " (celui d'origine, 12345678)");
}

void eteindre() {
    serveurDeNoms.stop();
    serveur.stop();
    oublierLeFichierRecu(true);
    // Laisse lwIP finir ce qu'il envoyait (fermeture des connexions, annonces) avant d'arrêter le Wi-Fi.
    vTaskDelay(pdMS_TO_TICKS(300));
    WiFi.softAPdisconnect(false);
    vTaskDelay(pdMS_TO_TICKS(300));
    WiFi.mode(WIFI_OFF);
    vTaskDelay(pdMS_TO_TICKS(200));
    prioriteRadio(ESP_COEX_PREFER_BALANCE);
    ouvert = false;
    ecrireDansLeJournal("[WIFI] Point d'accès fermé.");
}

void tacheDuWifi(void*) {
    preparerLeServeur();
    for (;;) {
        if (!ouvert) {
            ulTaskNotifyTake(pdTRUE, portMAX_DELAY);   // dort jusqu'à une demande d'ouverture
        }
        if (ouvertureDemandee && !ouvert) allumer();
        ouvertureDemandee = false;
        if (!ouvert) continue;
        serveurDeNoms.processNextRequest();
        serveur.handleClient();
        if (nouveauMotDePasseAAppliquerMs != 0 && (int32_t)(millis() - nouveauMotDePasseAAppliquerMs) >= 0) {
            nouveauMotDePasseAAppliquerMs = 0;
            appliquerLeNouveauMotDePasse();
        }
        // Tant qu'aucun téléphone n'est connecté au point d'accès : priorité au Bluetooth (sinon il décroche).
        // Dès qu'un téléphone a rejoint le Wi-Fi : priorité au Wi-Fi, sinon les échanges HTTP (ping, envoi)
        // n'ont presque plus de temps radio et l'appli conclut « le module ne répond pas sur le Wi-Fi ».
        {
            static int telephonesAvant = -1;
            const int telephones = WiFi.softAPgetStationNum();
            if (telephones != telephonesAvant) {
                telephonesAvant = telephones;
                prioriteRadio(telephones > 0 ? ESP_COEX_PREFER_WIFI : ESP_COEX_PREFER_BT);
                ecrireDansLeJournal("[WIFI] %d téléphone(s) connecté(s) au point d'accès.", telephones);
            }
        }
        // Le point d'accès reste ouvert en permanence (c'est lui qui porte la page web).
        // S'il est tombé (Wi-Fi de la maison coupé par la synchro, par exemple), on le rouvre.
        static uint32_t derniereVerification = 0;
        if (millis() - derniereVerification >= 5000) {
            derniereVerification = millis();
            if ((WiFi.getMode() & WIFI_MODE_AP) == 0) {
                ecrireDansLeJournal("[WIFI] Point d'accès retrouvé fermé : réouverture.");
                ouvert = false;
                serveurDeNoms.stop();
                serveur.stop();
                allumer();
            }
        }
        vTaskDelay(pdMS_TO_TICKS(2));
    }
}

} // namespace

bool ouvrirLeWifi(String& nom, String& motDePasse, String& adresse) {
    if (tacheWifi == nullptr) return false;
    ouvertureDemandee = true;
    derniereActivite = millis();
    xTaskNotifyGive(tacheWifi);
    for (int attente = 0; attente < 240 && !ouvert; attente++) vTaskDelay(pdMS_TO_TICKS(50));   // 12 s : le temps d'arrêter une synchro en cours
    nom = NOM_DU_WIFI;
    motDePasse = copieDuMotDePasse();
    adresse = ADRESSE_DE_LA_PAGE_WEB;
    return ouvert;
}

// Le point d'accès porte la page web : il n'est plus jamais fermé à la demande.
void fermerLeWifi() {}

bool wifiOuvert() { return ouvert; }

int telephonesSurLeWifiDuModule() { return ouvert ? WiFi.softAPgetStationNum() : 0; }

bool motDePasseDuWifiAChanger() { return !motDePassePersonnel; }

bool motDePasseDuWifiCorrect(const char* motDePasse) {
    // Tant que le mot de passe d'origine (12345678) n'a pas été changé, rien n'est accepté (comme la page web).
    return motDePassePersonnel && motDePasse != nullptr && copieDuMotDePasse() == motDePasse;
}

bool changerLeMotDePasseDuWifi(const String& actuel, const String& nouveau, String& explication) {
    // À la première connexion, le téléphone vient d'entrer 12345678 : inutile de le redemander.
    if (motDePassePersonnel && actuel != copieDuMotDePasse()) { explication = "Mot de passe actuel incorrect."; return false; }
    if (nouveau.length() < 8 || nouveau.length() > 63) { explication = "Le mot de passe doit faire de 8 à 63 caractères."; return false; }
    for (size_t i = 0; i < nouveau.length(); i++) {
        if (nouveau[i] < 0x20 || nouveau[i] > 0x7E) {
            explication = "Lettres sans accent, chiffres et signes simples seulement (pas d'accents ni d'émojis).";
            return false;
        }
    }
    if (nouveau == MOT_DE_PASSE_WIFI_PAR_DEFAUT) { explication = "Choisis un autre mot de passe que celui d'origine."; return false; }

    Preferences memoire;
    memoire.begin("wifi", false);
    const bool enregistre = memoire.putString("mdp", nouveau) == nouveau.length() && memoire.putBool("perso", true);
    memoire.end();
    if (!enregistre) { explication = "Enregistrement impossible (mémoire du module)."; return false; }

    xSemaphoreTake(verrouDuMotDePasse, portMAX_DELAY);
    motDePasseDuWifi = nouveau;
    xSemaphoreGive(verrouDuMotDePasse);
    motDePassePersonnel = true;
    nouveauMotDePasseAAppliquerMs = millis() + 2500;   // laisse partir la réponse avant de relancer le Wi-Fi
    ecrireDansLeJournal("[WIFI] Mot de passe du Wi-Fi changé depuis la page web.");
    explication = "Mot de passe changé. Le Wi-Fi du module redémarre : reconnecte le téléphone à « "
                  NOM_DU_WIFI_DU_MODULE " » avec le nouveau mot de passe.";
    return true;
}

void remettreLeMotDePasseDuWifiParDefaut() {
    Preferences memoire;
    memoire.begin("wifi", false);
    memoire.putString("mdp", MOT_DE_PASSE_WIFI_PAR_DEFAUT);
    memoire.putBool("perso", false);
    memoire.end();
    xSemaphoreTake(verrouDuMotDePasse, portMAX_DELAY);
    motDePasseDuWifi = MOT_DE_PASSE_WIFI_PAR_DEFAUT;
    xSemaphoreGive(verrouDuMotDePasse);
    motDePassePersonnel = false;
    nouveauMotDePasseAAppliquerMs = millis() + 500;
    ecrireDansLeJournal("[WIFI] Mot de passe du Wi-Fi remis à 12345678 (appui long sur le bouton).");
}

bool demarrerModuleWifi() {
    verrouDuMotDePasse = xSemaphoreCreateMutex();
    if (verrouDuMotDePasse == nullptr) return false;
    // Mot de passe d'origine 12345678 tant qu'il n'a pas été changé depuis la page web.
    // (L'ancien mot de passe tiré au hasard des versions 0.4 à 0.7 n'est pas gardé.)
    Preferences memoire;
    memoire.begin("wifi", false);
    motDePassePersonnel = memoire.getBool("perso", false);
    motDePasseDuWifi = motDePassePersonnel ? memoire.getString("mdp", "") : String(MOT_DE_PASSE_WIFI_PAR_DEFAUT);
    if (motDePasseDuWifi.length() < 8) {
        motDePassePersonnel = false;
        motDePasseDuWifi = MOT_DE_PASSE_WIFI_PAR_DEFAUT;
    }
    memoire.end();
    WiFi.mode(WIFI_OFF);
    if (!creerTacheSurveillee(tacheDuWifi, "Wifi", 8192, PRIORITE_NORMALE, COEUR_TRAITEMENTS, &tacheWifi)) return false;
    // Le point d'accès s'ouvre tout de suite et reste ouvert : la page web est toujours joignable.
    ouvertureDemandee = true;
    xTaskNotifyGive(tacheWifi);
    return true;
}
