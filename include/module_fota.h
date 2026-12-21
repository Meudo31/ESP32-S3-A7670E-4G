#ifndef MODULE_FOTA_H
#define MODULE_FOTA_H

/* ══════════════════════════════════════════════════════════════════════════════
   MODULE FOTA : mise à jour du firmware par l'appli « FOTA ESP32 », la même appli
   pour tous les ESP32 (bibliothèque fota-universel/bibliotheque/FotaUniverselle).
   Le téléphone est sur le Wi-Fi « Moto_ESP32 » (ou sur la box pendant une synchro) :
   l'appli trouve le module, vérifie le firmware.bin (puce, projet, version) et l'envoie
   sur le port 8032. Clé OTA demandée par l'appli = mot de passe du Wi-Fi du module
   (refusée tant que c'est encore 12345678, comme pour la page web).
   Le Bluetooth de la bibliothèque n'est pas utilisé : la liaison Bluetooth du module
   est coupée depuis la 0.8.0 (LIAISON_BLUETOOTH), et l'ancienne appli a sa propre
   mise à jour.
   La page web et l'ancienne appli gardent aussi leur propre mise à jour.
   ══════════════════════════════════════════════════════════════════════════════ */

bool demarrerModuleFota();

#endif // MODULE_FOTA_H
