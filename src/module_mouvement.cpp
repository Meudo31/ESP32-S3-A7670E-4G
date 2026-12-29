#include <Preferences.h>
#include <Wire.h>
#include <math.h>

#include "configuration.h"
#include "module_alertes_sms.h"
#include "module_carte.h"
#include "module_carte_sd.h"
#include "module_gps.h"
#include "module_horloge.h"
#include "module_journal.h"
#include "module_mouvement.h"
#include "module_systeme.h"

namespace {

// ─────────────────────────────── Réglages ───────────────────────────────

const uint32_t PERIODE_DE_LECTURE_MS      = 20;      // 50 lectures par seconde
const float    GRAVITE                    = 9.81f;   // m/s²
const float    CONFIANCE_DU_GYROSCOPE     = 0.98f;   // filtre complémentaire (≈ 1 s de constante de temps)
const float    VITESSE_MINIMUM_ROULAGE    = 10.0f;   // km/h : au-dessus, l'angle se recale par la vitesse
const float    ANGLE_DE_CHUTE             = 60.0f;   // degrés par rapport à la verticale
const uint32_t DUREE_AVANT_ALERTE_CHUTE   = 5000;    // ms couchée avant le SMS
const float    VITESSE_MAXIMUM_CHUTE      = 5.0f;    // km/h
const float    SEUIL_DE_CHOC              = 4.0f;    // g
const uint32_t PERIODE_D_ENREGISTREMENT   = 100;     // ms (10 lignes par seconde)
const char*    DOSSIER_DES_ENREGISTREMENTS = "/mouvement";

// Registres du MPU6050 (et de ses cousins MPU6500 / MPU9250)
const uint8_t REGISTRE_DIVISEUR      = 0x19;   // SMPLRT_DIV
const uint8_t REGISTRE_CONFIG        = 0x1A;   // filtre passe-bas
const uint8_t REGISTRE_GYRO_CONFIG   = 0x1B;
const uint8_t REGISTRE_ACCEL_CONFIG  = 0x1C;
const uint8_t REGISTRE_DONNEES       = 0x3B;   // 14 octets : accéléro X Y Z, température, gyro X Y Z
const uint8_t REGISTRE_ALIMENTATION  = 0x6B;   // PWR_MGMT_1
const uint8_t REGISTRE_IDENTITE      = 0x75;   // WHO_AM_I
const float   LSB_PAR_G              = 4096.0f;   // échelle ±8 g
const float   LSB_PAR_DEGRE_SECONDE  = 65.5f;     // échelle ±500 °/s

// ─────────────────────────────── Petits calculs de vecteurs ───────────────────────────────

struct Vecteur { float x, y, z; };
Vecteur operator+(Vecteur a, Vecteur b) { return { a.x + b.x, a.y + b.y, a.z + b.z }; }
Vecteur operator-(Vecteur a, Vecteur b) { return { a.x - b.x, a.y - b.y, a.z - b.z }; }
Vecteur operator*(Vecteur a, float k)   { return { a.x * k, a.y * k, a.z * k }; }
float   scalaire(Vecteur a, Vecteur b)  { return a.x * b.x + a.y * b.y + a.z * b.z; }
Vecteur vectoriel(Vecteur a, Vecteur b) { return { a.y * b.z - a.z * b.y, a.z * b.x - a.x * b.z, a.x * b.y - a.y * b.x }; }
float   norme(Vecteur a)                { return sqrtf(scalaire(a, a)); }
Vecteur unitaire(Vecteur a)             { const float n = norme(a); return n > 1e-6f ? a * (1.0f / n) : Vecteur{ 0, 0, 1 }; }
float   degres(float radians)           { return radians * 180.0f / (float)M_PI; }

// ─────────────────────────────── État ───────────────────────────────

EtatDuMouvement   etatActuel = {};
SemaphoreHandle_t verrouDeLEtat = nullptr;
uint8_t           adresseDuCapteur = 0;
bool              capteurMPU6050 = true;   // sinon famille MPU6500 (formule de température différente)

// Repère de la moto, exprimé dans les axes du capteur (gardé en mémoire permanente).
Vecteur haut   = { 0, 0, 1 };   // vers le ciel, moto droite
Vecteur avant  = { 1, 0, 0 };   // sens de la marche
Vecteur droite = { 0, -1, 0 };  // côté droit du pilote
Vecteur derivesDuGyroscope = { 0, 0, 0 };   // °/s mesurés immobile

volatile bool enregistrementActif = false;
volatile bool maximumsAEffacer = false;

// Étalonnage demandé par la commande, fait par la tâche (qui seule lit le capteur).
enum class Etalonnage : uint8_t { AUCUN, DROITE, BEQUILLE };
volatile Etalonnage etalonnageDemande = Etalonnage::AUCUN;
volatile bool       etalonnageTermine = false;
volatile bool       etalonnageReussi = false;
char                explicationDeLEtalonnage[120] = "";

// ─────────────────────────────── Bus I2C ───────────────────────────────

bool ecrireUnRegistre(uint8_t registre, uint8_t valeur) {
    Wire.beginTransmission(adresseDuCapteur);
    Wire.write(registre);
    Wire.write(valeur);
    return Wire.endTransmission() == 0;
}

bool lireDesRegistres(uint8_t adresse, uint8_t registre, uint8_t* octets, size_t nombre) {
    Wire.beginTransmission(adresse);
    Wire.write(registre);
    if (Wire.endTransmission(false) != 0) return false;
    if (Wire.requestFrom(adresse, (uint8_t)nombre) != nombre) return false;
    for (size_t i = 0; i < nombre; i++) octets[i] = Wire.read();
    return true;
}

const char* reconnaitreLeCapteur(uint8_t identite) {
    switch (identite) {
        case 0x68: return "MPU6050";
        case 0x70: return "MPU6500";
        case 0x71: return "MPU9250";
        case 0x73: return "MPU9255";
        case 0x72: return "MPU6050 (clone)";
        case 0x98: return "MPU6050 (clone)";
        default:   return nullptr;
    }
}

bool trouverLeCapteur() {
    for (uint8_t adresse : { (uint8_t)0x68, (uint8_t)0x69 }) {
        uint8_t identite = 0;
        if (!lireDesRegistres(adresse, REGISTRE_IDENTITE, &identite, 1)) continue;
        const char* nom = reconnaitreLeCapteur(identite);
        if (nom == nullptr) {
            ecrireDansLeJournal("[MOUVEMENT] Composant inconnu à l'adresse 0x%02X (identité 0x%02X) : essayé comme un MPU6050.", adresse, identite);
            nom = "MPU6050 (identité inconnue)";
        }
        adresseDuCapteur = adresse;
        capteurMPU6050 = (identite == 0x68 || identite == 0x72 || identite == 0x98 || reconnaitreLeCapteur(identite) == nullptr);
        etatActuel.capteurPresent = true;
        etatActuel.nomDuCapteur = nom;
        etatActuel.adresse = adresse;
        return true;
    }
    return false;
}

bool configurerLeCapteur() {
    bool ok = ecrireUnRegistre(REGISTRE_ALIMENTATION, 0x80);          // remise à zéro
    delay(100);
    ok = ecrireUnRegistre(REGISTRE_ALIMENTATION, 0x01) && ok;          // réveil, horloge du gyroscope X
    delay(10);
    ok = ecrireUnRegistre(REGISTRE_CONFIG, 0x03) && ok;                // passe-bas 44 Hz (vibrations moteur)
    ok = ecrireUnRegistre(REGISTRE_DIVISEUR, 19) && ok;                // 1 kHz / 20 = 50 Hz
    ok = ecrireUnRegistre(REGISTRE_GYRO_CONFIG, 0x08) && ok;           // ±500 °/s
    ok = ecrireUnRegistre(REGISTRE_ACCEL_CONFIG, 0x10) && ok;          // ±8 g
    return ok;
}

struct Mesure { Vecteur acceleration; Vecteur rotation; float temperature; };

bool lireLeCapteur(Mesure& mesure) {
    uint8_t o[14];
    if (!lireDesRegistres(adresseDuCapteur, REGISTRE_DONNEES, o, sizeof(o))) return false;
    auto mot = [&](int i) { return (int16_t)((o[i] << 8) | o[i + 1]); };
    mesure.acceleration = { mot(0) / LSB_PAR_G, mot(2) / LSB_PAR_G, mot(4) / LSB_PAR_G };
    mesure.temperature  = capteurMPU6050 ? mot(6) / 340.0f + 36.53f : mot(6) / 333.87f + 21.0f;
    mesure.rotation     = { mot(8) / LSB_PAR_DEGRE_SECONDE, mot(10) / LSB_PAR_DEGRE_SECONDE, mot(12) / LSB_PAR_DEGRE_SECONDE };
    return true;
}

// ─────────────────────────────── Mémoire permanente ───────────────────────────────

void enregistrerLeRepere() {
    Preferences memoire;
    memoire.begin("mouvement", false);
    memoire.putBytes("haut", &haut, sizeof(haut));
    memoire.putBytes("avant", &avant, sizeof(avant));
    memoire.putBytes("derives", &derivesDuGyroscope, sizeof(derivesDuGyroscope));
    memoire.putBool("vertical", etatActuel.verticaleEtalonnee);
    memoire.putBool("sens", etatActuel.avantEtalonne);
    memoire.putBool("enreg", enregistrementActif);
    memoire.end();
}

void chargerLeRepere() {
    Preferences memoire;
    memoire.begin("mouvement", true);
    if (memoire.getBytesLength("haut") == sizeof(haut)) {
        memoire.getBytes("haut", &haut, sizeof(haut));
        memoire.getBytes("avant", &avant, sizeof(avant));
        memoire.getBytes("derives", &derivesDuGyroscope, sizeof(derivesDuGyroscope));
    }
    etatActuel.verticaleEtalonnee = memoire.getBool("vertical", false);
    etatActuel.avantEtalonne      = memoire.getBool("sens", false);
    enregistrementActif           = memoire.getBool("enreg", false);
    memoire.end();
}

// Avant perpendiculaire au haut, puis droite = avant × haut.
void completerLeRepere() {
    haut  = unitaire(haut);
    avant = unitaire(avant - haut * scalaire(avant, haut));
    droite = vectoriel(avant, haut);
}

// ─────────────────────────────── Étalonnage ───────────────────────────────

// Moyenne sur 1 s, moto immobile. Renvoie false si ça bouge.
bool moyenneImmobile(Vecteur& acceleration, Vecteur& rotation) {
    const int nombre = 50;
    Vecteur sommeA = { 0, 0, 0 }, sommeR = { 0, 0, 0 };
    float minimum = 99, maximum = 0;
    int lues = 0;
    for (int i = 0; i < nombre; i++) {
        Mesure m;
        if (lireLeCapteur(m)) {
            sommeA = sommeA + m.acceleration;
            sommeR = sommeR + m.rotation;
            const float n = norme(m.acceleration);
            minimum = min(minimum, n);
            maximum = max(maximum, n);
            lues++;
        }
        vTaskDelay(pdMS_TO_TICKS(PERIODE_DE_LECTURE_MS));
    }
    if (lues < nombre / 2) { snprintf(explicationDeLEtalonnage, sizeof(explicationDeLEtalonnage), "Capteur illisible"); return false; }
    acceleration = sommeA * (1.0f / lues);
    rotation = sommeR * (1.0f / lues);
    if (maximum - minimum > 0.08f || norme(rotation - derivesDuGyroscope) > 20.0f) {
        snprintf(explicationDeLEtalonnage, sizeof(explicationDeLEtalonnage), "La moto bouge : recommencer moto immobile (moteur coupé)");
        return false;
    }
    if (fabsf(norme(acceleration) - 1.0f) > 0.15f) {
        snprintf(explicationDeLEtalonnage, sizeof(explicationDeLEtalonnage), "Mesure anormale (%.2f g au lieu de 1 g)", norme(acceleration));
        return false;
    }
    return true;
}

void faireLEtalonnage(Etalonnage etape) {
    Vecteur acceleration, rotation;
    etalonnageReussi = false;
    if (moyenneImmobile(acceleration, rotation)) {
        if (etape == Etalonnage::DROITE) {
            haut = unitaire(acceleration);
            derivesDuGyroscope = rotation;
            if (!etatActuel.avantEtalonne) {
                // Sans l'étape 2 : l'axe du capteur le plus horizontal parmi X puis Y sert d'avant.
                avant = fabsf(haut.x) < 0.8f ? Vecteur{ 1, 0, 0 } : Vecteur{ 0, 1, 0 };
            }
            completerLeRepere();
            etatActuel.verticaleEtalonnee = true;
            snprintf(explicationDeLEtalonnage, sizeof(explicationDeLEtalonnage),
                     "Verticale enregistrée%s", etatActuel.avantEtalonne ? "" : ". Étape 2 : moto sur sa béquille latérale");
            etalonnageReussi = true;
        } else if (!etatActuel.verticaleEtalonnee) {
            snprintf(explicationDeLEtalonnage, sizeof(explicationDeLEtalonnage), "Faire d'abord l'étape 1 (moto droite)");
        } else {
            // Moto penchée à gauche : la gravité « monte » vers la droite de la moto.
            const Vecteur g = unitaire(acceleration);
            const Vecteur versLaDroite = g - haut * scalaire(g, haut);
            const float angle = degres(asinf(min(1.0f, norme(versLaDroite))));
            if (angle < 4.0f) {
                snprintf(explicationDeLEtalonnage, sizeof(explicationDeLEtalonnage),
                         "Moto pas assez penchée (%.1f°) : la poser sur la béquille latérale", angle);
            } else {
                droite = unitaire(versLaDroite);
                avant = vectoriel(haut, droite);
                completerLeRepere();
                etatActuel.avantEtalonne = true;
                snprintf(explicationDeLEtalonnage, sizeof(explicationDeLEtalonnage),
                         "Sens de la marche enregistré (béquille : %.1f°)", angle);
                etalonnageReussi = true;
            }
        }
        if (etalonnageReussi) enregistrerLeRepere();
    }
    ecrireDansLeJournal("[MOUVEMENT] Étalonnage %s : %s.", etape == Etalonnage::DROITE ? "moto droite" : "béquille",
                        explicationDeLEtalonnage);
}

// ─────────────────────────────── Enregistrement sur la carte SD ───────────────────────────────

String cheminDeLEnregistrement;
String tamponDEnregistrement;

void enregistrerUneLigne(const EtatDuMouvement& e, float vitesseKmh) {
    if (!carteSDMontee()) return;
    if (cheminDeLEnregistrement.length() == 0) {
        const String dossier = String(DOSSIER_DES_ENREGISTREMENTS) + "/" + (lHeureEstConnue() ? dateDuJourPourNomDeFichier() : String("sans-date"));
        creerUnDossier(dossier.c_str());
        String heure = heurePourLeJournal();
        heure.replace(":", "-");
        cheminDeLEnregistrement = dossier + "/" + heure + ".csv";
        ajouterALaFinDUnFichier(cheminDeLEnregistrement.c_str(),
            "ms;inclinaison;tangage;accel_long_g;accel_totale_g;vitesse_kmh;ax;ay;az;gx;gy;gz\n");
    }
    char ligne[160];
    snprintf(ligne, sizeof(ligne), "%lu;%.1f;%.1f;%.2f;%.2f;%.0f;%.3f;%.3f;%.3f;%.1f;%.1f;%.1f\n",
             (unsigned long)millis(), e.inclinaisonDegres, e.tangageDegres, e.accelerationLongitudinaleG, e.accelerationTotaleG,
             vitesseKmh, e.accelerationBruteG[0], e.accelerationBruteG[1], e.accelerationBruteG[2],
             e.rotationDegresParSeconde[0], e.rotationDegresParSeconde[1], e.rotationDegresParSeconde[2]);
    tamponDEnregistrement += ligne;
    if (tamponDEnregistrement.length() > 4000) {   // une écriture toutes les ~3 s
        ajouterALaFinDUnFichier(cheminDeLEnregistrement.c_str(), tamponDEnregistrement);
        tamponDEnregistrement = "";
    }
}

void viderLEnregistrement() {
    if (tamponDEnregistrement.length() && cheminDeLEnregistrement.length())
        ajouterALaFinDUnFichier(cheminDeLEnregistrement.c_str(), tamponDEnregistrement);
    tamponDEnregistrement = "";
    cheminDeLEnregistrement = "";
}

// ─────────────────────────────── Tâche ───────────────────────────────

void tacheMouvement(void*) {
    float inclinaison = 0, tangage = 0;
    bool  premiereMesure = true;
    uint32_t debutCouchee = 0;
    bool  alerteDeChuteEnvoyee = false;
    float chocAvantLaChute = 0;
    uint32_t dernierEnregistrement = 0, dernierChoc = 0;
    TickType_t reveil = xTaskGetTickCount();

    // Sans étalonnage : la verticale de référence pour la chute = la position moyenne des 2 premières secondes.
    Vecteur sommeDuDemarrage = { 0, 0, 0 };
    int mesuresDuDemarrage = 0;

    for (;;) {
        vTaskDelayUntil(&reveil, pdMS_TO_TICKS(PERIODE_DE_LECTURE_MS));

        if (etalonnageDemande != Etalonnage::AUCUN) {
            const Etalonnage etape = etalonnageDemande;
            faireLEtalonnage(etape);
            etalonnageDemande = Etalonnage::AUCUN;
            etalonnageTermine = true;
            premiereMesure = true;
            reveil = xTaskGetTickCount();
            continue;
        }

        Mesure m;
        if (!lireLeCapteur(m)) {
            xSemaphoreTake(verrouDeLEtat, portMAX_DELAY);
            etatActuel.erreursDeLecture++;
            const uint32_t erreurs = etatActuel.erreursDeLecture;
            xSemaphoreGive(verrouDeLEtat);
            if (erreurs == 1 || erreurs % 500 == 0) ecrireDansLeJournal("[MOUVEMENT] Lecture du capteur impossible (%lu erreurs).", (unsigned long)erreurs);
            if (erreurs % 250 == 0) configurerLeCapteur();   // capteur débranché puis rebranché ?
            continue;
        }

        if (!etatActuel.verticaleEtalonnee && mesuresDuDemarrage < 100) {
            sommeDuDemarrage = sommeDuDemarrage + m.acceleration;
            if (++mesuresDuDemarrage == 100) { haut = unitaire(sommeDuDemarrage); completerLeRepere(); }
        }

        const float dt = PERIODE_DE_LECTURE_MS / 1000.0f;
        const Vecteur rotation = m.rotation - derivesDuGyroscope;   // °/s
        const Vecteur a = m.acceleration;                            // g
        const float totale = norme(a);

        // Angles vus par la gravité seule (justes à l'arrêt ou en ligne droite à vitesse constante).
        const float inclinaisonGravite = degres(atan2f(-scalaire(a, droite), scalaire(a, haut)));
        const float tangageGravite = degres(atan2f(-scalaire(a, avant),
                                     sqrtf(scalaire(a, droite) * scalaire(a, droite) + scalaire(a, haut) * scalaire(a, haut))));

        const PositionGPS gps = positionGPS();
        const float vitesseKmh = (gps.positionValide && millis() - gps.miseAJourMs < 5000) ? gps.vitesseKmh : 0.0f;

        // En roulant : l'angle d'équilibre vient de la vitesse et de la rotation autour de la verticale.
        float inclinaisonDeReference = inclinaisonGravite;
        if (vitesseKmh > VITESSE_MINIMUM_ROULAGE) {
            const float cosinus = max(0.3f, cosf(inclinaison * (float)M_PI / 180.0f));
            // Rotation autour de la verticale du monde (rad/s) ; virage à droite = rotation négative autour du haut.
            const float lacet = -(scalaire(rotation, haut) / cosinus) * (float)M_PI / 180.0f;
            inclinaisonDeReference = degres(atanf((vitesseKmh / 3.6f) * lacet / GRAVITE));
        }

        if (premiereMesure) {
            inclinaison = inclinaisonGravite;
            tangage = tangageGravite;
            premiereMesure = false;
        } else {
            inclinaison = CONFIANCE_DU_GYROSCOPE * (inclinaison + scalaire(rotation, avant) * dt)
                        + (1 - CONFIANCE_DU_GYROSCOPE) * inclinaisonDeReference;
            tangage = CONFIANCE_DU_GYROSCOPE * (tangage + scalaire(rotation, droite) * dt)
                    + (1 - CONFIANCE_DU_GYROSCOPE) * tangageGravite;
        }

        // Accélération dans le sens de la marche, gravité retirée.
        const float longitudinale = scalaire(a, avant) + sinf(tangage * (float)M_PI / 180.0f);

        // ─── Chute et chocs ───
        const float angleALaVerticale = degres(acosf(max(-1.0f, min(1.0f, scalaire(unitaire(a), haut)))));
        const bool  couchee = mesuresDuDemarrage >= 100 || etatActuel.verticaleEtalonnee
                            ? (angleALaVerticale > ANGLE_DE_CHUTE && vitesseKmh < VITESSE_MAXIMUM_CHUTE) : false;
        bool nouveauChoc = false;
        if (totale > SEUIL_DE_CHOC && millis() - dernierChoc > 2000) {
            dernierChoc = millis();
            nouveauChoc = true;
            chocAvantLaChute = max(chocAvantLaChute, totale);
            ecrireDansLeJournal("[MOUVEMENT] Choc de %.1f g (vitesse %.0f km/h).", totale, vitesseKmh);
        }
        if (couchee) {
            if (debutCouchee == 0) debutCouchee = millis();
            if (!alerteDeChuteEnvoyee && millis() - debutCouchee > DUREE_AVANT_ALERTE_CHUTE) {
                alerteDeChuteEnvoyee = true;
                char texte[160];
                if (chocAvantLaChute > 0)
                    snprintf(texte, sizeof(texte), "Moto ESP32 : moto couchee (%.0f deg), choc de %.1f g juste avant.", angleALaVerticale, chocAvantLaChute);
                else
                    snprintf(texte, sizeof(texte), "Moto ESP32 : moto couchee (%.0f deg).", angleALaVerticale);
                ecrireDansLeJournal("[MOUVEMENT] %s", texte);
                envoyerUneAlerteDeChute(texte);
            }
        } else {
            if (debutCouchee && millis() - debutCouchee > 2000) ecrireDansLeJournal("[MOUVEMENT] Moto relevée.");
            debutCouchee = 0;
            alerteDeChuteEnvoyee = false;
            if (millis() - dernierChoc > 30000) chocAvantLaChute = 0;
        }

        // ─── Publication ───
        xSemaphoreTake(verrouDeLEtat, portMAX_DELAY);
        EtatDuMouvement& e = etatActuel;
        if (maximumsAEffacer) {
            maximumsAEffacer = false;
            e.maxGaucheDegres = e.maxDroiteDegres = e.maxAccelerationG = e.maxFreinageG = e.chocMaximumG = 0;
            e.nombreDeChocs = 0;
        }
        e.inclinaisonDegres = inclinaison;
        e.tangageDegres = tangage;
        e.accelerationLongitudinaleG = longitudinale;
        e.accelerationTotaleG = totale;
        e.rotationDegresParSeconde[0] = m.rotation.x; e.rotationDegresParSeconde[1] = m.rotation.y; e.rotationDegresParSeconde[2] = m.rotation.z;
        e.accelerationBruteG[0] = a.x; e.accelerationBruteG[1] = a.y; e.accelerationBruteG[2] = a.z;
        e.temperatureDegres = m.temperature;
        e.couchee = couchee;
        // Les maximums d'angle et d'accélération ne comptent qu'en roulant (pas en manœuvrant la moto à la main).
        if (vitesseKmh > VITESSE_MINIMUM_ROULAGE) {
            if (inclinaison < 0) e.maxGaucheDegres = max(e.maxGaucheDegres, -inclinaison);
            else                 e.maxDroiteDegres = max(e.maxDroiteDegres, inclinaison);
            if (longitudinale > 0) e.maxAccelerationG = max(e.maxAccelerationG, longitudinale);
            else                   e.maxFreinageG = max(e.maxFreinageG, -longitudinale);
        }
        if (nouveauChoc) e.nombreDeChocs++;
        e.chocMaximumG = max(e.chocMaximumG, totale);
        const EtatDuMouvement copie = e;
        xSemaphoreGive(verrouDeLEtat);

        if (enregistrementActif) {
            if (millis() - dernierEnregistrement >= PERIODE_D_ENREGISTREMENT) {
                dernierEnregistrement = millis();
                enregistrerUneLigne(copie, vitesseKmh);
            }
        } else if (cheminDeLEnregistrement.length()) {
            viderLEnregistrement();
        }
    }
}

} // namespace

// ─────────────────────────────── API publique ───────────────────────────────

EtatDuMouvement etatDuMouvement() {
    if (verrouDeLEtat == nullptr) return etatActuel;   // module pas encore démarré
    xSemaphoreTake(verrouDeLEtat, portMAX_DELAY);
    EtatDuMouvement copie = etatActuel;
    xSemaphoreGive(verrouDeLEtat);
    return copie;
}

void decrireLeMouvement(JsonDocument& d) {
    const EtatDuMouvement e = etatDuMouvement();
    d["t"]       = "mouv";
    d["ok"]      = e.capteurPresent ? 1 : 0;
    d["capteur"] = e.nomDuCapteur ? e.nomDuCapteur : "absent";
    d["etal"]    = (e.verticaleEtalonnee ? 1 : 0) + (e.avantEtalonne ? 1 : 0);   // 0, 1 ou 2 étapes faites
    if (!e.capteurPresent) return;
    d["incl"]    = roundf(e.inclinaisonDegres * 10) / 10;
    d["tang"]    = roundf(e.tangageDegres * 10) / 10;
    d["along"]   = roundf(e.accelerationLongitudinaleG * 100) / 100;
    d["atot"]    = roundf(e.accelerationTotaleG * 100) / 100;
    d["mg"]      = roundf(e.maxGaucheDegres * 10) / 10;
    d["md"]      = roundf(e.maxDroiteDegres * 10) / 10;
    d["macc"]    = roundf(e.maxAccelerationG * 100) / 100;
    d["mfrein"]  = roundf(e.maxFreinageG * 100) / 100;
    d["choc"]    = roundf(e.chocMaximumG * 100) / 100;
    d["chocs"]   = e.nombreDeChocs;
    d["couchee"] = e.couchee ? 1 : 0;
    d["temp"]    = roundf(e.temperatureDegres * 10) / 10;
    d["err"]     = e.erreursDeLecture;
    d["enr"]     = enregistrementActif ? 1 : 0;
    JsonArray gyro = d["gyro"].to<JsonArray>();
    JsonArray acc  = d["acc"].to<JsonArray>();
    for (int i = 0; i < 3; i++) {
        gyro.add(roundf(e.rotationDegresParSeconde[i] * 10) / 10);
        acc.add(roundf(e.accelerationBruteG[i] * 100) / 100);
    }
}

bool etalonnerLeMouvement(const String& etape, String& explication) {
    if (!etatActuel.capteurPresent || verrouDeLEtat == nullptr) { explication = "Capteur de mouvement absent"; return false; }
    String choix = etape;
    choix.toLowerCase();
    choix.trim();
    Etalonnage demande;
    if (choix == "droite" || choix == "1" || choix.length() == 0) demande = Etalonnage::DROITE;
    else if (choix == "bequille" || choix == "béquille" || choix == "2") demande = Etalonnage::BEQUILLE;
    else { explication = "Usage : MOUVEMENT_ZERO droite (étape 1) ou bequille (étape 2)"; return false; }
    if (etalonnageDemande != Etalonnage::AUCUN) { explication = "Étalonnage déjà en cours"; return false; }
    etalonnageTermine = false;
    etalonnageDemande = demande;
    // La mesure dure 1 s : on attend son résultat (3 s au plus).
    for (int i = 0; i < 60 && !etalonnageTermine; i++) vTaskDelay(pdMS_TO_TICKS(50));
    if (!etalonnageTermine) { explication = "Étalonnage en cours, voir le journal"; return true; }
    explication = explicationDeLEtalonnage;
    return etalonnageReussi;
}

void effacerLesMaximumsDuMouvement() { maximumsAEffacer = true; }

void activerLEnregistrementDuMouvement(bool actif) {
    enregistrementActif = actif;
    enregistrerLeRepere();
    ecrireDansLeJournal("[MOUVEMENT] Enregistrement sur la carte SD %s.", actif ? "activé" : "coupé");
}

bool enregistrementDuMouvementActif() { return enregistrementActif; }

bool demarrerModuleMouvement() {
    etatActuel.nomDuCapteur = "absent";
    verrouDeLEtat = xSemaphoreCreateMutex();
    if (verrouDeLEtat == nullptr) return false;
    const BrochesDeLaCarte& broches = brochesDeLaCarte();
    Wire.begin(broches.jaugeSDA, broches.jaugeSCL);   // déjà ouvert par le module batterie : sans effet
    if (!trouverLeCapteur()) {
        ecrireDansLeJournal("[MOUVEMENT] Pas de MPU6050 sur le bus I2C (SDA %d, SCL %d, adresses 0x68 et 0x69).",
                            broches.jaugeSDA, broches.jaugeSCL);
        return true;   // capteur optionnel : pas un échec du démarrage
    }
    if (!configurerLeCapteur()) ecrireDansLeJournal("[MOUVEMENT] Réglage du %s incomplet.", etatActuel.nomDuCapteur);
    chargerLeRepere();
    completerLeRepere();
    ecrireDansLeJournal("[MOUVEMENT] %s trouvé (adresse 0x%02X, SDA %d, SCL %d), étalonnage : %s.",
                        etatActuel.nomDuCapteur, adresseDuCapteur, broches.jaugeSDA, broches.jaugeSCL,
                        etatActuel.avantEtalonne ? "complet" : etatActuel.verticaleEtalonnee ? "verticale seulement" : "à faire");
    return creerTacheSurveillee(tacheMouvement, "Mouvement", 4096, PRIORITE_NORMALE, COEUR_TRAITEMENTS);
}
