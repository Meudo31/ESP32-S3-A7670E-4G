// Exemple FotaUniverselle : un clignotant FreeRTOS + la mise à jour par l'appli « FOTA ESP32 ».
#include <Arduino.h>
#include <WiFi.h>
#include <FotaUniverselle.h>
#include "config.h"
#include "tache_led.h"

// Nom et version écrits dans le firmware.bin : l'appli les compare avec ceux de l'appareil.
FOTA_IDENTITE(NOM_DU_PROJET, FW_VERSION);

void setup() {
    Serial.begin(115200);
    delay(300);
    Serial.printf("\n%s %s\n", NOM_DU_PROJET, FW_VERSION);

    FotaReglages reglages;
    reglages.cle = CLE_OTA;
    if (strlen(WIFI_NOM) > 0) {
        WiFi.mode(WIFI_STA);
        WiFi.begin(WIFI_NOM, WIFI_MDP);
        reglages.reseauLocal = true;     // l'appli le trouve aussi sur la box
    }
    Fota::demarrer(reglages);

    demarrerTacheLed();
}

void loop() {
    vTaskDelete(nullptr);   // tout se passe dans les tâches
}
