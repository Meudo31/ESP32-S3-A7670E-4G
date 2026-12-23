#ifndef CONFIGURATION_H
#define CONFIGURATION_H

/* ══════════════════════════════════════════════════════════════════════════════
   CONFIGURATION GÉNÉRALE DU MODULE MOTO
   Tous les réglages qu'on peut avoir envie de changer sont rassemblés ici.
   Les broches qui changent entre la carte V1 et la carte V2 sont dans module_carte.cpp.
   ══════════════════════════════════════════════════════════════════════════════ */

#include <Arduino.h>

// ─── Version du firmware (affichée dans l'application). À augmenter à chaque nouvelle version. ───
#define VERSION_DU_FIRMWARE "0.8.2"

// ─── Nom du module dans les fichiers (photos) et en Bluetooth ───
#define NOM_DU_MODULE_DANS_LES_FICHIERS "ESP32-A7670"

// ─── Page web du module (remplace l'application Android depuis la version 0.8.0) ───
// Le module ouvre en permanence son propre Wi-Fi : le téléphone s'y connecte directement (aucune box,
// aucun réseau tiers) et la page s'ouvre sur http://192.168.4.1 (elle s'ouvre souvent toute seule).
// Mot de passe d'origine 12345678 : la page oblige à le changer à la première connexion.
// Appui de 10 s sur le bouton : retour au mot de passe d'origine (en cas d'oubli).
#define NOM_DU_WIFI_DU_MODULE            "Moto_ESP32"
#define MOT_DE_PASSE_WIFI_PAR_DEFAUT     "12345678"
#define ADRESSE_DE_LA_PAGE_WEB           "192.168.4.1"
// Liaison Bluetooth avec l'application Android « Mes modules ESP32 » : 1 = active en plus de la page web
// (depuis la 0.8.2, demande de Meudo : en Bluetooth, le téléphone garde sa 4G et la carte du GPS s'affiche).
// 0 = coupée (la radio et la mémoire vont au Wi-Fi). Wi-Fi et Bluetooth se partagent l'antenne : priorité
// au Bluetooth tant qu'aucun téléphone n'est sur le Wi-Fi du module, priorité au Wi-Fi sinon (module_wifi.cpp).
#define LIAISON_BLUETOOTH                1

// ─── Broches ajoutées par Meudo (identiques sur V1 et V2) ───
#define BROCHE_BANDE_NEOPIXELS           2      // bande de 14 LED WS2812B. Pas 41 (HREF de la caméra V2),
                                                // pas 40 (sortie RI du modem A7670E, d'après le brochage Waveshare).
#define NOMBRE_DE_LED_DE_LA_BANDE       14
#define BROCHE_BOUTON_ANIMATIONS        21      // bouton entre la broche et la masse (GND)

// ─── Bus CAN de la moto : transceiver 3,3 V SN65HVD230 (mettre -1 pour désactiver) ───
// Les deux seuls GPIO encore libres de la carte. TX sur le GPIO 3 (broche lue au démarrage) :
// il est relié à l'entrée CTX du transceiver, qui ne le force donc jamais à un mauvais niveau.
// ⚠️ DÉSACTIVÉ (demande de Meudo, 20/11/2026) : le transceiver n'est pas encore branché.
// Le module CAN ne démarre ni pilote ni tâche ; l'appli affiche le bus comme désactivé.
// Pour le réactiver une fois branché : enlever les « // » des deux lignes suivantes et supprimer les deux lignes à -1.
// #define BROCHE_CAN_TX                 3      // vers CTX du SN65HVD230
// #define BROCHE_CAN_RX                 1      // depuis CRX du SN65HVD230
#define BROCHE_CAN_TX                   -1
#define BROCHE_CAN_RX                   -1

// ─── Broches fixes de la carte Waveshare (identiques sur V1 et V2) ───
#define BROCHE_LED_RGB_DE_LA_CARTE      38
#define BROCHE_CARTE_SD_HORLOGE          5      // SDMMC 1 bit
#define BROCHE_CARTE_SD_COMMANDE         4
#define BROCHE_CARTE_SD_DONNEES          6
#define BROCHE_MODEM_A                  17      // UART du modem (le sens TX/RX est détecté au démarrage)
#define BROCHE_MODEM_B                  18
#define VITESSE_UART_MODEM          115200

// ─── Appels : micro de la carte (relié au modem, pas à l'ESP32) ───
#define GAIN_DU_MICRO_PAR_DEFAUT          3      // AT+CMICGAIN 0..8 ; réglable depuis l'application
#define DELAI_AVANT_DECROCHAGE_AUTOMATIQUE_MS 6000UL   // ~2 sonneries avant de décrocher seul (numéro des alertes)

// ─── Broches facultatives (-1 = non câblée) ───
// Commande d'allumage du modem (PWRKEY). Non documentée : on compte sur l'interrupteur DIP « 4G » sur ON.
#define BROCHE_ALLUMAGE_MODEM           -1
// Mesure de la tension 12 V de la moto par un pont diviseur (ex. 100 kΩ / 22 kΩ) vers une entrée analogique.
#define BROCHE_MESURE_12V               -1
#define RAPPORT_PONT_DIVISEUR_12V       (122.0f / 22.0f)
// Mesure de la présence du 5 V USB par un pont diviseur (ex. 10 kΩ / 10 kΩ).
#define BROCHE_MESURE_USB               -1
#define RAPPORT_PONT_DIVISEUR_USB       2.0f

// ─── Fuseau horaire (France, heure d'été automatique) ───
#define FUSEAU_HORAIRE "CET-1CEST,M3.5.0,M10.5.0/3"

// ─── Répartition des tâches FreeRTOS sur les deux cœurs ───
#define COEUR_COMMUNICATIONS    0       // modem, Bluetooth
#define COEUR_TRAITEMENTS       1       // caméra, carte SD, LED, capteurs

#define PRIORITE_BASSE          1
#define PRIORITE_NORMALE        2
#define PRIORITE_HAUTE          3

// ─── Durées pratiques ───
#define UNE_SECONDE_MS          1000UL
#define UNE_MINUTE_MS           (60UL * UNE_SECONDE_MS)

#endif // CONFIGURATION_H
