/* Shared between app_main.c (RainMaker devices) and app_driver.c (GPIO). */

#pragma once

#include <stdbool.h>
#include <esp_err.h>

#ifdef __cplusplus
extern "C" {
#endif

/* Number of switch channels exposed to the cloud (menuconfig). */
#define APP_CHANNEL_COUNT CONFIG_APP_CHANNEL_COUNT

/* Configure the channel outputs, the push button and the status LED. */
void app_driver_init(void);

/* Output state of a channel, as last written to its GPIO. */
bool app_driver_get_state(int channel);

/* Set a channel output (0 based) and return the state that was applied. */
bool app_driver_set_state(int channel, bool state);

/* Status LED: solid while the MQTT connection to the cloud is up, blinking otherwise. */
void app_driver_set_cloud_connected(bool connected);

/* Toggle one channel (0 based) from the push button and report it to the cloud. */
void app_switch_toggle(int channel);

#ifdef __cplusplus
}
#endif
