#include "configuration.h"
#include "module_page_web.h"
#include "module_appli.h"
#include "module_journal.h"
#include "module_wifi.h"
#include "page_web.h"   // la page compressée, produite par outils/generer_page_web.py à partir de web/index.html

namespace {

// ─────────────────────────────── Boîte aux lettres de la page ───────────────────────────────
// Chaque message (état, réponse, ligne du journal) prend une case numérotée. La page relève
// les cases dont le numéro dépasse le dernier qu'elle a lu. Les plus anciennes sont écrasées :
// si la page a trop attendu, elle le voit (« perdus ») et redemande tout l'état.

const size_t   NOMBRE_DE_CASES_EN_PSRAM = 160;
const size_t   NOMBRE_DE_CASES_SANS_PSRAM = 24;
const size_t   TAILLE_D_UNE_CASE        = 1024;
const size_t   TAILLE_MAXIMUM_D_UN_RELEVE = 24 * 1024;
const uint32_t PAGE_ABSENTE_APRES_MS    = 6000;

struct Case {
    uint32_t numero;
    uint16_t taille;
    char     texte[TAILLE_D_UNE_CASE];
};

Case*             cases            = nullptr;
size_t            nombreDeCases    = 0;
uint32_t          prochainNumero   = 1;
SemaphoreHandle_t verrou           = nullptr;
volatile uint32_t dernierReleveMs  = 0;
volatile bool     etatAEnvoyer     = false;
WebServer*        leServeur        = nullptr;

// Réserve la case suivante (verrou pris) ; renvoie nullptr si la boîte est occupée trop longtemps.
Case* prendreUneCase() {
    if (cases == nullptr || verrou == nullptr) return nullptr;
    if (xSemaphoreTake(verrou, pdMS_TO_TICKS(20)) != pdTRUE) return nullptr;
    Case* laCase = &cases[prochainNumero % nombreDeCases];
    laCase->numero = 0;   // invalide tant qu'elle n'est pas remplie
    return laCase;
}

void validerLaCase(Case* laCase, size_t taille) {
    laCase->taille = (uint16_t)taille;
    laCase->numero = prochainNumero++;
    xSemaphoreGive(verrou);
}

// ─────────────────────────────── Réponses du serveur ───────────────────────────────

bool accesAutorise() {
    if (!motDePasseDuWifiAChanger()) return true;
    leServeur->send(403, "text/plain", "Change d'abord le mot de passe du Wi-Fi");
    return false;
}

void envoyerLaPage() {
    leServeur->sendHeader("Content-Encoding", "gzip");
    leServeur->sendHeader("Cache-Control", "no-cache");
    leServeur->send_P(200, "text/html; charset=utf-8", (const char*)PAGE_WEB_GZ, TAILLE_PAGE_WEB_GZ);
}

// Bibliothèque de carte Leaflet (gardée un jour par le navigateur).
void envoyerUnFichierCompresse(const char* type, const uint8_t* octets, size_t taille) {
    leServeur->sendHeader("Content-Encoding", "gzip");
    leServeur->sendHeader("Cache-Control", "max-age=86400");
    leServeur->send_P(200, type, (const char*)octets, taille);
}

void envoyerLAcces() {
    JsonDocument d;
    d["changer"] = motDePasseDuWifiAChanger();
    d["wifi"]    = NOM_DU_WIFI_DU_MODULE;
    d["fw"]      = VERSION_DU_FIRMWARE;
    d["bt"]      = LIAISON_BLUETOOTH;
    String texte;
    serializeJson(d, texte);
    leServeur->sendHeader("Cache-Control", "no-store");
    leServeur->send(200, "application/json", texte);
}

void changerLeMotDePasse() {
    String explication;
    const bool reussi = changerLeMotDePasseDuWifi(leServeur->arg("actuel"), leServeur->arg("nouveau"), explication);
    leServeur->send(reussi ? 200 : 400, "text/plain; charset=utf-8", explication);
}

void releverLesMessages() {
    if (!accesAutorise()) return;
    const uint32_t depuis = strtoul(leServeur->arg("depuis").c_str(), nullptr, 10);
    if (depuis == 0 || !pageWebConnectee()) etatAEnvoyer = true;   // page (re)chargée ou revenue : tout l'état
    dernierReleveMs = millis();

    String reponse;
    reponse.reserve(TAILLE_MAXIMUM_D_UN_RELEVE + 1200);
    bool perdus = false, plus = false;
    uint32_t dernier = 0;
    if (xSemaphoreTake(verrou, pdMS_TO_TICKS(500)) != pdTRUE) {
        leServeur->send(503, "text/plain", "Occupé");
        return;
    }
    const uint32_t plusAncien = prochainNumero > nombreDeCases ? prochainNumero - nombreDeCases : 1;
    dernier = prochainNumero - 1;
    reponse = "{\"m\":[";
    if (depuis >= prochainNumero) {   // le module a redémarré pendant que la page était ouverte
        perdus = true;
        etatAEnvoyer = true;
    } else if (depuis != 0) {
        uint32_t numero = depuis + 1;
        if (numero < plusAncien) { perdus = true; numero = plusAncien; }
        bool premier = true;
        for (; numero < prochainNumero; numero++) {
            if (reponse.length() >= TAILLE_MAXIMUM_D_UN_RELEVE) { plus = true; break; }
            const Case& laCase = cases[numero % nombreDeCases];
            if (laCase.numero != numero) continue;
            if (!premier) reponse += ',';
            premier = false;
            reponse.concat(laCase.texte, laCase.taille);
        }
        dernier = numero - 1;
    }
    xSemaphoreGive(verrou);
    reponse += "],\"n\":";
    reponse += dernier;
    reponse += ",\"perdus\":";
    reponse += perdus ? 1 : 0;
    reponse += ",\"plus\":";
    reponse += plus ? 1 : 0;
    reponse += '}';
    leServeur->sendHeader("Cache-Control", "no-store");
    leServeur->send(200, "application/json", reponse);
}

void recevoirUneCommande() {
    if (!accesAutorise()) return;
    dernierReleveMs = millis();
    const String commande = leServeur->arg("c");
    if (commande.length() == 0) { leServeur->send(400, "text/plain", "Commande vide"); return; }
    if (!commandeRecueDeLaPageWeb(commande.c_str())) { leServeur->send(503, "text/plain", "Module occupé, réessayer"); return; }
    leServeur->send(200, "text/plain", "OK");
}

} // namespace

// ─────────────────────────────── API publique ───────────────────────────────

void ajouterLaPageWeb(WebServer& serveur) {
    leServeur = &serveur;
    serveur.on("/", HTTP_GET, envoyerLaPage);
    serveur.on("/index.html", HTTP_GET, envoyerLaPage);
    serveur.on("/leaflet.js", HTTP_GET, []() { envoyerUnFichierCompresse("application/javascript", LEAFLET_JS_GZ, TAILLE_LEAFLET_JS_GZ); });
    serveur.on("/leaflet.css", HTTP_GET, []() { envoyerUnFichierCompresse("text/css", LEAFLET_CSS_GZ, TAILLE_LEAFLET_CSS_GZ); });
    serveur.on("/api/acces", HTTP_GET, envoyerLAcces);
    serveur.on("/api/motdepasse", HTTP_POST, changerLeMotDePasse);
    serveur.on("/api/messages", HTTP_GET, releverLesMessages);
    serveur.on("/api/cmd", HTTP_POST, recevoirUneCommande);
}

bool pageWebConnectee() {
    const uint32_t releve = dernierReleveMs;
    return releve != 0 && millis() - releve < PAGE_ABSENTE_APRES_MS;
}

bool pageWebAReinitialiser() {
    if (!etatAEnvoyer) return false;
    etatAEnvoyer = false;
    return true;
}

void deposerPourLaPageWeb(JsonDocument& message) {
    if (!pageWebConnectee()) return;
    const size_t taille = measureJson(message);
    if (taille == 0 || taille >= TAILLE_D_UNE_CASE) return;
    Case* laCase = prendreUneCase();
    if (laCase == nullptr) return;
    const size_t ecrits = serializeJson(message, laCase->texte, TAILLE_D_UNE_CASE);
    validerLaCase(laCase, ecrits);
}

void deposerUneLigneDuJournalPourLaPageWeb(const char* ligne) {
    if (!pageWebConnectee() || ligne == nullptr) return;
    Case* laCase = prendreUneCase();
    if (laCase == nullptr) return;
    // {"t":"log","l":"..."} : les guillemets, barres obliques inverses et caractères de contrôle sont échappés.
    size_t n = strlcpy(laCase->texte, "{\"t\":\"log\",\"l\":\"", TAILLE_D_UNE_CASE);
    for (const char* c = ligne; *c != '\0' && n < TAILLE_D_UNE_CASE - 8; c++) {
        const unsigned char octet = (unsigned char)*c;
        if (octet == '"' || octet == '\\') { laCase->texte[n++] = '\\'; laCase->texte[n++] = (char)octet; }
        else if (octet == '\n' || octet == '\r') { if (c[1] != '\0') { laCase->texte[n++] = ' '; } }
        else if (octet < 0x20) laCase->texte[n++] = ' ';
        else laCase->texte[n++] = (char)octet;
    }
    laCase->texte[n++] = '"';
    laCase->texte[n++] = '}';
    laCase->texte[n] = '\0';
    validerLaCase(laCase, n);
}

bool demarrerModulePageWeb() {
    verrou = xSemaphoreCreateMutex();
    nombreDeCases = NOMBRE_DE_CASES_EN_PSRAM;
    cases = (Case*)ps_calloc(nombreDeCases, sizeof(Case));
    if (cases == nullptr) {   // sans PSRAM : petite boîte
        nombreDeCases = NOMBRE_DE_CASES_SANS_PSRAM;
        cases = (Case*)calloc(nombreDeCases, sizeof(Case));
    }
    if (verrou == nullptr || cases == nullptr) return false;
    ecrireDansLeJournal("[PAGE WEB] Prête : Wi-Fi « %s », page http://%s", NOM_DU_WIFI_DU_MODULE, ADRESSE_DE_LA_PAGE_WEB);
    return true;
}
