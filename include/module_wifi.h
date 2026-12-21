#ifndef MODULE_WIFI_H
#define MODULE_WIFI_H

/* ══════════════════════════════════════════════════════════════════════════════
   MODULE WI-FI : point d'accès permanent du module (« Moto_ESP32 », WPA2)
   Depuis la version 0.8.0, le module garde son propre Wi-Fi ouvert en permanence :
   le téléphone s'y connecte directement (sans box ni Internet) et la page web
   du module s'ouvre sur http://192.168.4.1 (voir module_page_web.h).

   Mot de passe d'origine : 12345678. La page oblige à le changer à la première
   connexion ; il est gardé dans la mémoire permanente (NVS « wifi »).
   Appui de 10 s sur le bouton : retour au mot de passe d'origine.

   Serveur web sur http://192.168.4.1 :
     GET  /ping                        → "ok"
     GET  /fichier?chemin=/dossier/x   → contenu du fichier (&dl=1 : téléchargement)
     POST /fichier?chemin=/dossier/x   → envoi d'un fichier (multipart, champ « fichier »)
     POST /firmware                    → mise à jour du firmware (multipart), puis redémarrage
     + les adresses de la page web (module_page_web)
   Un petit serveur DNS renvoie tous les noms vers 192.168.4.1 : le téléphone
   affiche « Se connecter au réseau » et ouvre la page tout seul.
   ══════════════════════════════════════════════════════════════════════════════ */

#include <Arduino.h>

// Ouvre le point d'accès Wi-Fi (s'il ne l'est pas déjà) ; renvoie son nom, son mot de passe et son adresse.
bool ouvrirLeWifi(String& nom, String& motDePasse, String& adresse);
void fermerLeWifi();   // sans effet depuis la 0.8.0 : le point d'accès reste ouvert
bool wifiOuvert();
int  telephonesSurLeWifiDuModule();

// Mot de passe du Wi-Fi du module.
bool motDePasseDuWifiCorrect(const char* motDePasse);   // false tant que c'est encore 12345678
bool motDePasseDuWifiAChanger();   // true tant que c'est encore 12345678
bool changerLeMotDePasseDuWifi(const String& actuel, const String& nouveau, String& explication);
void remettreLeMotDePasseDuWifiParDefaut();

bool demarrerModuleWifi();

#endif // MODULE_WIFI_H
