#include <Arduino.h>
#include <FotaUniverselle.h>
#include "config.h"
#include "tache_led.h"

static void tacheLed(void*) {
    pinMode(LED_BROCHE, OUTPUT);
    bool allumee = false;
    for (;;) {
        allumee = !allumee;
        digitalWrite(LED_BROCHE, allumee);
        vTaskDelay(pdMS_TO_TICKS(Fota::enCours() ? 100 : 1000));
    }
}

void demarrerTacheLed() {
    xTaskCreate(tacheLed, "led", PILE_LED, nullptr, PRIORITE_LED, nullptr);
}
