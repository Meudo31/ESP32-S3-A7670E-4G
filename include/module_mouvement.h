#ifndef MODULE_MOUVEMENT_H
#define MODULE_MOUVEMENT_H

/* ══════════════════════════════════════════════════════════════════════════════
   MODULE MOUVEMENT — gyroscope + accéléromètre 6 axes MPU6050 (I2C)
   ──────────────────────────────────────────────────────────────────────────────
   Câblage (carte V2) : sur le bus I2C de la jauge de batterie et de la caméra,
     VCC → 3,3 V   GND → GND   SDA → GPIO 15   SCL → GPIO 16   (AD0 à GND : adresse 0x68)
   Les adresses 0x68 et 0x69 sont essayées. Aussi reconnus : MPU6500, MPU9250, MPU9255.

   La tâche lit le capteur 50 fois par seconde et calcule :
     - l'angle d'inclinaison de la moto (gauche / droite) et le tangage (avant / arrière) ;
     - l'accélération longitudinale (accélération / freinage, en g) et le choc le plus fort ;
     - les maximums depuis le dernier effacement (angle à gauche, à droite, freinage...).
   En virage, l'accéléromètre seul ne voit pas l'angle (la force centrifuge compense
   la pente) : l'angle vient du gyroscope, recalé par la vitesse GPS et la vitesse
   de rotation (angle = atan(vitesse × rotation / g)) en roulant, par la gravité à l'arrêt.

   Étalonnage (le capteur peut être monté dans n'importe quel sens) :
     1. MOUVEMENT_ZERO droite   : moto bien droite (sur une béquille d'atelier ou tenue), immobile ;
     2. MOUVEMENT_ZERO bequille : moto posée sur sa béquille latérale (penchée à gauche), immobile.
   L'étape 1 donne la verticale et les dérives du gyroscope, l'étape 2 le sens de la marche.
   Sans l'étape 2, l'axe X du capteur est pris comme axe avant. Gardé en mémoire permanente.

   Chute : moto couchée (plus de 60° par rapport à la verticale, vitesse < 5 km/h) pendant
   5 s → ligne de journal et SMS au numéro des alertes (alerte « chute », coupable).
   Choc de plus de 4 g : ligne de journal (le SMS ne part que si la moto reste couchée).

   Enregistrement (optionnel, MOUVEMENT_ENREGISTRER 1) : 10 lignes par seconde dans
   /mouvement/<date>/<heure>.csv sur la carte SD.
   ══════════════════════════════════════════════════════════════════════════════ */

#include <Arduino.h>
#include <ArduinoJson.h>

struct EtatDuMouvement {
    bool     capteurPresent;
    const char* nomDuCapteur;        // "MPU6050", "MPU6500"... ou "absent"
    uint8_t  adresse;
    bool     verticaleEtalonnee;     // étape 1 faite
    bool     avantEtalonne;          // étape 2 faite
    float    inclinaisonDegres;      // > 0 : penchée à droite, < 0 : à gauche
    float    tangageDegres;          // > 0 : avant qui monte (wheeling), < 0 : avant qui plonge
    float    accelerationLongitudinaleG;   // > 0 : accélère, < 0 : freine
    float    accelerationTotaleG;    // norme du vecteur mesuré (1 g au repos)
    float    rotationDegresParSeconde[3];  // gyroscope brut, axes du capteur
    float    accelerationBruteG[3];        // accéléromètre brut, axes du capteur
    float    temperatureDegres;
    float    maxGaucheDegres, maxDroiteDegres;   // valeurs positives
    float    maxAccelerationG, maxFreinageG;     // valeurs positives
    float    chocMaximumG;
    bool     couchee;
    uint32_t nombreDeChocs;
    uint32_t erreursDeLecture;
};

EtatDuMouvement etatDuMouvement();
void decrireLeMouvement(JsonDocument& document);   // message {"t":"mouv",...}

// etape = "droite" ou "bequille". Renvoie false (et l'explication) si le capteur bouge ou est absent.
bool etalonnerLeMouvement(const String& etape, String& explication);
void effacerLesMaximumsDuMouvement();
void activerLEnregistrementDuMouvement(bool actif);
bool enregistrementDuMouvementActif();

// À appeler après le module batterie (qui ouvre le bus I2C).
bool demarrerModuleMouvement();

#endif // MODULE_MOUVEMENT_H
