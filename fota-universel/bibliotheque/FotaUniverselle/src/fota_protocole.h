#pragma once
/* ══════════════════════════════════════════════════════════════════════════════
   CONTRAT COMMUN entre la bibliothèque FotaUniverselle et l'appli « FOTA ESP32 ».
   Identique dans l'appli (android/.../ProtocoleFota.kt). Le même pour TOUS les
   projets : c'est ce qui permet à une seule appli de mettre à jour tous les ESP32.

   Bluetooth (BLE) : un service, trois caractéristiques
     INFO    (lecture)            JSON : nom, version, puce, place libre… (voir fota_info.cpp)
     ORDRE   (écriture + notif.)  texte, réponse notifiée sur la même caractéristique :
               BEGIN <taille> <md5> <clé>   → OK            (début d'un envoi par Bluetooth)
               END                          → DONE          (image vérifiée, redémarrage)
               ABORT                        → OK
               WIFI <clé>                   → WIFI <nom> <mot de passe> <adresse> <port>
               REDEMARRER <clé>             → OK
             toute erreur                   → ERR <raison>
     DONNEES (écriture avec réponse)  morceaux du firmware.bin (au plus MTU-3 et 512 octets)

   Wi-Fi (HTTP, port FOTA_PORT_HTTP) : sur le point d'accès temporaire de l'ESP32 ou sur la box
     GET  /fota/info                                          même JSON que INFO
     GET  /ping                                               « ok »
     POST /fota/firmware?cle=<clé>&md5=<md5>   multipart, champ « firmware »
                                                              200 « DONE » ou 4xx/500 « <raison> »
   Sur la box, l'ESP32 s'annonce en mDNS : _fotaesp32._tcp (TXT nom, version, puce).
   ══════════════════════════════════════════════════════════════════════════════ */

#define FOTA_VERSION_PROTOCOLE 1

#define FOTA_UUID_SERVICE "f0710001-9dc1-4194-bad2-2b90a6f18a99"
#define FOTA_UUID_INFO    "f0710002-9dc1-4194-bad2-2b90a6f18a99"
#define FOTA_UUID_ORDRE   "f0710003-9dc1-4194-bad2-2b90a6f18a99"
#define FOTA_UUID_DONNEES "f0710004-9dc1-4194-bad2-2b90a6f18a99"

#ifndef FOTA_PORT_HTTP
#define FOTA_PORT_HTTP 8032
#endif

#define FOTA_SERVICE_MDNS "fotaesp32"

// Plus gros morceau accepté par Bluetooth (MTU 517 - 3, arrondi).
#define FOTA_MORCEAU_MAX 512
