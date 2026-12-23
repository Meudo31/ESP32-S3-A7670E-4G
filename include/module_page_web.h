#ifndef MODULE_PAGE_WEB_H
#define MODULE_PAGE_WEB_H

/* ══════════════════════════════════════════════════════════════════════════════
   MODULE PAGE WEB : l'interface du module dans le navigateur du téléphone.
   Remplace l'application Android (version 0.8.0). Le téléphone se connecte au
   Wi-Fi du module (« Moto_ESP32 », point d'accès permanent, sans box ni Internet)
   et ouvre http://192.168.4.1.

   La page parle au module comme le faisait l'appli : elle envoie les mêmes
   commandes texte (« PHOTO », « SMS_ENVOYER num|texte »...) et reçoit les mêmes
   messages JSON (« gps », « bat », « rep »...). Les messages attendent dans une
   boîte aux lettres (en PSRAM) que la page vient relever environ chaque seconde.

     GET  /                      la page (compressée, contenue dans le firmware)
     GET  /leaflet.js, .css      bibliothèque de carte (contenue dans le firmware)
     GET  /tuiles/z/x/y.png      tuile de carte lue dans /cartes/z/x/y.png sur la carte SD
     GET  /api/acces             {"changer":true|false,"wifi":"Moto_ESP32","fw":"0.8.0"}
     POST /api/motdepasse        actuel=...&nouveau=...  (change le mot de passe du Wi-Fi)
     GET  /api/messages?depuis=N {"n":prochain,"perdus":0|1,"plus":0|1,"m":[messages...]}
     POST /api/cmd               c=COMMANDE arguments
     GET  /fichier?chemin=...    fichier de la carte SD (&dl=1 pour le télécharger)
     POST /fichier?chemin=...    envoi d'un fichier vers la carte SD
     POST /firmware              mise à jour du firmware

   Tant que le mot de passe d'origine (12345678) n'a pas été changé, seules la
   page, /api/acces et /api/motdepasse répondent : tout le reste est refusé (403).
   ══════════════════════════════════════════════════════════════════════════════ */

#include <Arduino.h>
#include <ArduinoJson.h>
#include <WebServer.h>

// Ajoute les adresses de la page au serveur web du module Wi-Fi.
void ajouterLaPageWeb(WebServer& serveur);

// true si la page web a relevé ses messages il y a moins de quelques secondes.
bool pageWebConnectee();

// true une seule fois après chaque (re)chargement de la page : il faut lui envoyer tout l'état.
bool pageWebAReinitialiser();

// Dépose un message pour la page (ne fait rien si aucune page n'est ouverte).
void deposerPourLaPageWeb(JsonDocument& message);
void deposerUneLigneDuJournalPourLaPageWeb(const char* ligne);

bool demarrerModulePageWeb();

#endif // MODULE_PAGE_WEB_H
