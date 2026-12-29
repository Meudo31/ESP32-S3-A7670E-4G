#ifndef MODULE_CAMERA_H
#define MODULE_CAMERA_H

/* ══════════════════════════════════════════════════════════════════════════════
   MODULE CAMÉRA : prise de photo et enregistrement sur la carte SD.
   Un dossier par jour, et un nom de fichier qui donne la date et l'heure :
        /photos/03-11-2026/03-11-2026_14-05-09_ESP32-A7670.jpg
   La tâche attend une demande (application, ou plus tard SMS), prend la photo,
   l'enregistre et prévient l'application avec le chemin du fichier.

   Économie d'énergie (0.8.3) : la caméra n'est réveillée que le temps de chaque photo
   (environ une demi-seconde de plus par photo). Le reste du temps, le capteur est en veille,
   l'horloge XCLK est coupée et les mémoires d'image sont libérées. Les réglages changés
   pendant la veille sont appliqués à la photo suivante.

   ⚠️ Carte V2 : la caméra utilise GPIO 41 (signal HREF), où est branchée la bande
      NeoPixel. Les deux ne peuvent pas fonctionner ensemble : la caméra reste
      désactivée tant que la bande est sur GPIO 41 (voir configuration.h).
   ══════════════════════════════════════════════════════════════════════════════ */

#include <Arduino.h>
#include <ArduinoJson.h>

#define DOSSIER_DES_PHOTOS "/photos"

bool cameraDisponible();
const char* etatDeLaCamera();   // explication lisible (prête, absente, conflit de broche...)

// Demande une photo. Le résultat arrive dans l'application (événement « photo »).
bool demanderUnePhoto();

// ─── Réglages de l'image (gardés dans la mémoire permanente, appliqués à chaque démarrage) ───
// Noms : taille, qualite, lum, contraste, satur, nettete, debruit, effet, awb, awb_gain, wb_mode,
// aec, aec2, ae_niv, aec_val, agc, agc_gain, gain_max, bpc, wpc, gamma, lenc, dcw, miroir,
// retourne, mire, jeter. Limites et signification : tableau REGLAGES de module_camera.cpp.
// Renvoie false (avec l'explication) si le nom ou la valeur est invalide, ou si le capteur refuse.
bool reglerLaCamera(const char* nom, int valeur, String& explication);
void remettreLesReglagesDeLaCameraParDefaut();
// Message « camera » pour l'application : {"t":"camera","pret":1,"capteur":"OV2640","tmax":13,"r":{...},"ns":[...]}
void decrireLesReglagesDeLaCamera(JsonDocument& document);

bool demarrerModuleCamera();

#endif // MODULE_CAMERA_H
