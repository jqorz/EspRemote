/* ESP RainMaker node exposing four independent switches on an ESP32-C3.
 *
 * Based on the official "switch" example of esp-rainmaker. Each channel is a
 * standard RainMaker Switch device with a Name and a Power parameter, so any
 * RainMaker phone app can render it.
 */

#include <string.h>
#include <stdlib.h>
#include <inttypes.h>
#include <freertos/FreeRTOS.h>
#include <freertos/task.h>
#include <esp_log.h>
#include <esp_event.h>
#include <nvs_flash.h>

#include <esp_rmaker_core.h>
#include <esp_rmaker_standard_types.h>
#include <esp_rmaker_standard_params.h>
#include <esp_rmaker_standard_devices.h>
#include <esp_rmaker_schedule.h>
#include <esp_rmaker_scenes.h>
#include <esp_rmaker_console.h>
#include <esp_rmaker_ota.h>

#include <esp_rmaker_common_events.h>

#include <app_network.h>

#include "app_priv.h"

#if defined(CONFIG_ESP_RMAKER_SELF_CLAIM) && defined(CONFIG_ESP_RMAKER_ENABLE_CHALLENGE_RESPONSE)
#warning "Self claiming with challenge response only works for a node that already holds a certificate: a fresh node stops at node init."
#endif

static const char *TAG = "app_main";

static esp_rmaker_device_t *s_switch[APP_CHANNEL_COUNT];

/* Index of the channel a device belongs to, or -1. */
static int device_channel(const esp_rmaker_device_t *device)
{
    for (int i = 0; i < APP_CHANNEL_COUNT; i++) {
        if (device == s_switch[i]) {
            return i;
        }
    }
    return -1;
}

/* Callback for parameter writes coming from the cloud. */
static esp_err_t write_cb(const esp_rmaker_device_t *device, const esp_rmaker_param_t *param,
                         const esp_rmaker_param_val_t val, void *priv_data, esp_rmaker_write_ctx_t *ctx)
{
    int channel = device_channel(device);

    if (channel < 0 || strcmp(esp_rmaker_param_get_name(param), ESP_RMAKER_DEF_POWER_NAME) != 0) {
        return ESP_OK;
    }
    if (ctx) {
        ESP_LOGI(TAG, "Received write request via : %s", esp_rmaker_device_cb_src_to_str(ctx->src));
    }
    ESP_LOGI(TAG, "Received value = %s for Switch%d - %s", val.val.b ? "true" : "false",
             channel + 1, esp_rmaker_param_get_name(param));
    app_driver_set_state(channel, val.val.b);
    esp_rmaker_param_update(param, val);
    return ESP_OK;
}

void app_switch_toggle(int channel)
{
    esp_rmaker_param_t *param;

    if (channel < 0 || channel >= APP_CHANNEL_COUNT) {
        return;
    }
    bool state = app_driver_set_state(channel, !app_driver_get_state(channel));
    ESP_LOGI(TAG, "Button pressed: Switch%d is now %s", channel + 1, state ? "ON" : "OFF");

    /* The devices do not exist yet when the button is pressed during boot. */
    if (s_switch[channel]) {
        param = esp_rmaker_device_get_param_by_name(s_switch[channel], ESP_RMAKER_DEF_POWER_NAME);
        if (param) {
            esp_rmaker_param_update_and_report(param, esp_rmaker_bool(state));
        }
    }
}

/* The provisioning payload carries the proof of possession. Print it on its
 * own, for apps where it is typed in instead of scanning the QR code. */
static void log_pop(const char *payload)
{
    const char *pop = strstr(payload, "\"pop\":\"");
    const char *end;

    if (!pop) {
        return;
    }
    pop += strlen("\"pop\":\"");
    end = strchr(pop, '"');
    if (end) {
        ESP_LOGI(TAG, "Proof of possession (PoP) to enter in the phone app: %.*s", (int)(end - pop), pop);
    }
}

/* Event handler for RainMaker, network and OTA events. */
static void event_handler(void *arg, esp_event_base_t event_base, int32_t event_id, void *event_data)
{
    if (event_base == RMAKER_EVENT) {
        switch (event_id) {
            case RMAKER_EVENT_INIT_DONE:
                ESP_LOGI(TAG, "RainMaker Initialised.");
                break;
            case RMAKER_EVENT_CLAIM_STARTED:
                ESP_LOGI(TAG, "RainMaker Claim Started.");
                break;
            case RMAKER_EVENT_CLAIM_SUCCESSFUL:
                ESP_LOGI(TAG, "RainMaker Claim Successful.");
                break;
            case RMAKER_EVENT_CLAIM_FAILED:
                ESP_LOGI(TAG, "RainMaker Claim Failed.");
                break;
            default:
                ESP_LOGW(TAG, "Unhandled RainMaker Event: %" PRId32, event_id);
                break;
        }
    } else if (event_base == RMAKER_COMMON_EVENT) {
        switch (event_id) {
            case RMAKER_EVENT_REBOOT:
                ESP_LOGI(TAG, "Rebooting in %d seconds.", *((uint8_t *)event_data));
                break;
            case RMAKER_EVENT_WIFI_RESET:
                ESP_LOGI(TAG, "Wi-Fi credentials reset.");
                break;
            case RMAKER_EVENT_FACTORY_RESET:
                ESP_LOGI(TAG, "Node reset to factory defaults.");
                break;
            case RMAKER_MQTT_EVENT_CONNECTED:
                ESP_LOGI(TAG, "MQTT Connected.");
                app_driver_set_cloud_connected(true);
                break;
            case RMAKER_MQTT_EVENT_DISCONNECTED:
                ESP_LOGI(TAG, "MQTT Disconnected.");
                app_driver_set_cloud_connected(false);
                break;
            default:
                ESP_LOGW(TAG, "Unhandled RainMaker Common Event: %" PRId32, event_id);
                break;
        }
    } else if (event_base == APP_NETWORK_EVENT) {
        switch (event_id) {
            case APP_NETWORK_EVENT_QR_DISPLAY:
                log_pop((const char *)event_data);
                break;
            case APP_NETWORK_EVENT_PROV_TIMEOUT:
                ESP_LOGI(TAG, "Provisioning Timed Out. Please reboot.");
                break;
            case APP_NETWORK_EVENT_PROV_RESTART:
                ESP_LOGI(TAG, "Provisioning has restarted due to failures.");
                break;
            case APP_NETWORK_EVENT_PROV_CRED_MISMATCH:
                ESP_LOGI(TAG, "Wi-Fi credentials were rejected. Please provision again.");
                break;
            default:
                ESP_LOGW(TAG, "Unhandled Network Event: %" PRId32, event_id);
                break;
        }
    } else if (event_base == RMAKER_OTA_EVENT) {
        switch (event_id) {
            case RMAKER_OTA_EVENT_STARTING:
                ESP_LOGI(TAG, "Starting OTA.");
                break;
            case RMAKER_OTA_EVENT_IN_PROGRESS:
                ESP_LOGI(TAG, "OTA is in progress.");
                break;
            case RMAKER_OTA_EVENT_SUCCESSFUL:
                ESP_LOGI(TAG, "OTA successful.");
                break;
            case RMAKER_OTA_EVENT_FAILED:
                ESP_LOGI(TAG, "OTA Failed.");
                break;
            case RMAKER_OTA_EVENT_REJECTED:
                ESP_LOGI(TAG, "OTA Rejected.");
                break;
            case RMAKER_OTA_EVENT_DELAYED:
                ESP_LOGI(TAG, "OTA Delayed.");
                break;
            case RMAKER_OTA_EVENT_REQ_FOR_REBOOT:
                ESP_LOGI(TAG, "Firmware image downloaded. Please reboot your device to apply the upgrade.");
                break;
            default:
                ESP_LOGW(TAG, "Unhandled OTA Event: %" PRId32, event_id);
                break;
        }
    } else {
        ESP_LOGW(TAG, "Invalid event received!");
    }
}

/* One standard Switch device per channel. "SwitchN" is the key used in the
 * cloud JSON; the Name parameter is what the user sees and can change. */
static esp_err_t create_switches(esp_rmaker_node_t *node)
{
    for (int i = 0; i < APP_CHANNEL_COUNT; i++) {
        char name[16];
        char label[16];
        esp_rmaker_param_t *power_param;

        snprintf(name, sizeof(name), "Switch%d", i + 1);
        snprintf(label, sizeof(label), "Switch %d", i + 1);

        s_switch[i] = esp_rmaker_device_create(name, ESP_RMAKER_DEVICE_SWITCH, NULL);
        if (!s_switch[i]) {
            ESP_LOGE(TAG, "Could not create device %s", name);
            return ESP_FAIL;
        }
        esp_rmaker_device_add_cb(s_switch[i], write_cb, NULL);

        /* The name parameter lets the user give the channel a friendly name. */
        esp_rmaker_device_add_param(s_switch[i], esp_rmaker_name_param_create(ESP_RMAKER_DEF_NAME_PARAM, label));

        /* All outputs start switched off. */
        power_param = esp_rmaker_power_param_create(ESP_RMAKER_DEF_POWER_NAME, false);
        esp_rmaker_device_add_param(s_switch[i], power_param);
        esp_rmaker_device_assign_primary_param(s_switch[i], power_param);

        if (esp_rmaker_node_add_device(node, s_switch[i]) != ESP_OK) {
            ESP_LOGE(TAG, "Could not add device %s to the node", name);
            return ESP_FAIL;
        }
    }
    return ESP_OK;
}

void app_main(void)
{
    /* Initialize the hardware drivers. */
    esp_rmaker_console_init();
    app_driver_init();

    /* Initialize NVS. */
    esp_err_t err = nvs_flash_init();
    if (err == ESP_ERR_NVS_NO_FREE_PAGES || err == ESP_ERR_NVS_NEW_VERSION_FOUND) {
        ESP_ERROR_CHECK(nvs_flash_erase());
        err = nvs_flash_init();
    }
    ESP_ERROR_CHECK(err);

    /* Initialize Wi-Fi. This has to happen before esp_rmaker_node_init(). */
    app_network_init();

    /* Register an event handler to catch RainMaker events. */
    ESP_ERROR_CHECK(esp_event_handler_register(RMAKER_EVENT, ESP_EVENT_ANY_ID, &event_handler, NULL));
    ESP_ERROR_CHECK(esp_event_handler_register(RMAKER_COMMON_EVENT, ESP_EVENT_ANY_ID, &event_handler, NULL));
    ESP_ERROR_CHECK(esp_event_handler_register(APP_NETWORK_EVENT, ESP_EVENT_ANY_ID, &event_handler, NULL));
    ESP_ERROR_CHECK(esp_event_handler_register(RMAKER_OTA_EVENT, ESP_EVENT_ANY_ID, &event_handler, NULL));

    /* Initialize the ESP RainMaker Agent. */
    esp_rmaker_config_t rainmaker_cfg = {
        .enable_time_sync = false,
    };
    esp_rmaker_node_t *node = esp_rmaker_node_init(&rainmaker_cfg, CONFIG_APP_NODE_NAME, CONFIG_APP_NODE_TYPE);
    if (!node) {
        ESP_LOGE(TAG, "Could not initialise node. Aborting!!!");
        vTaskDelay(5000 / portTICK_PERIOD_MS);
        abort();
    }
    ESP_ERROR_CHECK(create_switches(node));

    /* Enable OTA, the timezone service (needed by schedules), schedules and scenes. */
    esp_rmaker_ota_enable_default();
    esp_rmaker_timezone_service_enable();
    esp_rmaker_schedule_enable();
    esp_rmaker_scenes_enable();

    /* Start the ESP RainMaker Agent. */
    esp_rmaker_start();

    /* Tell the phone app that this node is a switch. */
    err = app_network_set_custom_mfg_data(MFG_DATA_DEVICE_TYPE_SWITCH, MFG_DATA_DEVICE_SUBTYPE_SWITCH);
    if (err != ESP_OK) {
        ESP_LOGW(TAG, "Could not set the manufacturing data for BLE advertisements");
    }

    /* Start Wi-Fi. An unprovisioned node starts BLE provisioning, a provisioned
     * one connects to the network. Returns once the network is up. */
    char *service_name = app_network_get_device_service_name();
    ESP_LOGI(TAG, "Provisioning device name: %s", service_name ? service_name : "(unknown)");
    free(service_name);

    err = app_network_start(POP_TYPE_RANDOM);
    if (err != ESP_OK) {
        ESP_LOGE(TAG, "Could not start Wifi. Aborting!!!");
        vTaskDelay(5000 / portTICK_PERIOD_MS);
        abort();
    }
}
