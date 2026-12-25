#pragma once
// Tous les réglages de l'exemple.

#define NOM_DU_PROJET "Exemple FOTA"
#define FW_VERSION    "1.0.0"          // à augmenter à chaque version : l'appli l'affiche

// Clé demandée par l'appli avant une mise à jour. Changez-la dans vos projets.
#define CLE_OTA "cle-ota-a-changer"

// Wi-Fi de la box (facultatif) : l'appli trouve alors l'appareil sur le réseau, sans Bluetooth.
// Laisser vide pour n'utiliser que le Bluetooth (+ le Wi-Fi temporaire de l'ESP32).
#define WIFI_NOM ""
#define WIFI_MDP ""

#ifndef LED_BROCHE
#define LED_BROCHE 2
#endif

#define PRIORITE_LED 1
#define PILE_LED     2048
