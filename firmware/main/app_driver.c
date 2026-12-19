/* GPIO side of the 4-channel switch: relay outputs, push button and status LED. */

#include <sdkconfig.h>
#include <esp_log.h>
#include <driver/gpio.h>
#include <freertos/FreeRTOS.h>
#include <freertos/timers.h>

#include <iot_button.h>
#include <button_gpio.h>

#include <app_reset.h>

#include "app_priv.h"

static const char *TAG = "app_driver";

/* Hold the push button this many seconds to clear the Wi-Fi credentials /
 * restore factory settings. */
#define WIFI_RESET_BUTTON_TIMEOUT     3
#define FACTORY_RESET_BUTTON_TIMEOUT 10

/* Status LED blink while the cloud connection is down: 0.5 s on, 0.5 s off. */
#define LED_BLINK_PERIOD_MS 500

/* The BOOT button pulls its GPIO to ground when pressed. */
#define BUTTON_ACTIVE_LEVEL 0

typedef struct {
    int gpio;   /* -1 when the channel has no pin assigned */
    bool power;
} app_channel_t;

static app_channel_t s_channel[APP_CHANNEL_COUNT];

static const int s_channel_gpio[APP_CHANNEL_COUNT] = {
    CONFIG_APP_CH1_GPIO,
#if APP_CHANNEL_COUNT > 1
    CONFIG_APP_CH2_GPIO,
#endif
#if APP_CHANNEL_COUNT > 2
    CONFIG_APP_CH3_GPIO,
#endif
#if APP_CHANNEL_COUNT > 3
    CONFIG_APP_CH4_GPIO,
#endif
};

#if CONFIG_APP_LED_MODE_CONNECTION
static TimerHandle_t s_led_timer;
static bool s_cloud_connected;
#endif

/* Drive one channel pin with the level that means its current state. */
static void channel_write(const app_channel_t *ch)
{
    if (ch->gpio < 0) {
        return;
    }
#if CONFIG_APP_OUTPUT_ACTIVE_HIGH
    gpio_set_level(ch->gpio, ch->power);
#else
    gpio_set_level(ch->gpio, !ch->power);
#endif
}

static void config_output(int gpio)
{
    gpio_config_t io_conf = {
        .pin_bit_mask = 1ULL << gpio,
        .mode = GPIO_MODE_OUTPUT,
        .pull_up_en = GPIO_PULLUP_DISABLE,
        .pull_down_en = GPIO_PULLDOWN_DISABLE,
        .intr_type = GPIO_INTR_DISABLE,
    };
    ESP_ERROR_CHECK(gpio_config(&io_conf));
}

#if CONFIG_APP_LED_GPIO >= 0
static void led_write(bool on)
{
#if CONFIG_APP_LED_ACTIVE_HIGH
    gpio_set_level(CONFIG_APP_LED_GPIO, on);
#else
    gpio_set_level(CONFIG_APP_LED_GPIO, !on);
#endif
}
#endif

#if CONFIG_APP_LED_MODE_CONNECTION
static void led_timer_cb(TimerHandle_t timer)
{
    static bool on;

    on = !on;
    led_write(on);
}

static void led_init(void)
{
    /* Start dark until the timer produces the first blink. */
    led_write(false);
    config_output(CONFIG_APP_LED_GPIO);

    s_cloud_connected = false;
    s_led_timer = xTimerCreate("app_led", pdMS_TO_TICKS(LED_BLINK_PERIOD_MS), pdTRUE, NULL, led_timer_cb);
    ESP_ERROR_CHECK(s_led_timer ? ESP_OK : ESP_ERR_NO_MEM);
    xTimerStart(s_led_timer, 0);
}

void app_driver_set_cloud_connected(bool connected)
{
    if (s_cloud_connected == connected) {
        return;
    }
    s_cloud_connected = connected;
    if (connected) {
        xTimerStop(s_led_timer, 0);
        led_write(true);
    } else {
        led_write(false);
        xTimerStart(s_led_timer, 0);
    }
}
#else
void app_driver_set_cloud_connected(bool connected)
{
    (void)connected;
}

#if CONFIG_APP_LED_GPIO >= 0
static void led_init(void)
{
    led_write(false);
    config_output(CONFIG_APP_LED_GPIO);
}

/* Output mode: the LED is on while any channel is on. */
static void led_refresh(void)
{
    bool any_on = false;

    for (int i = 0; i < APP_CHANNEL_COUNT; i++) {
        any_on = any_on || s_channel[i].power;
    }
    led_write(any_on);
}
#else
static void led_init(void)
{
}

static void led_refresh(void)
{
}
#endif
#endif

static void push_btn_cb(void *arg, void *data)
{
#if CONFIG_APP_BUTTON_CHANNEL >= 1
    app_switch_toggle(CONFIG_APP_BUTTON_CHANNEL - 1);
#endif
}

static void button_init(void)
{
#if CONFIG_APP_BUTTON_GPIO >= 0
    button_config_t btn_cfg = {
        .long_press_time = 0,  /* Use the defaults of the button library. */
        .short_press_time = 0,
    };
    button_gpio_config_t gpio_cfg = {
        .gpio_num = CONFIG_APP_BUTTON_GPIO,
        .active_level = BUTTON_ACTIVE_LEVEL,
        .enable_power_save = false,
    };
    button_handle_t btn_handle = NULL;

    if (iot_button_new_gpio_device(&btn_cfg, &gpio_cfg, &btn_handle) == ESP_OK && btn_handle) {
        ESP_LOGI(TAG, "Button on GPIO%d toggles channel %d", CONFIG_APP_BUTTON_GPIO, CONFIG_APP_BUTTON_CHANNEL);
        iot_button_register_cb(btn_handle, BUTTON_SINGLE_CLICK, NULL, push_btn_cb, NULL);
        /* The same button clears the Wi-Fi credentials / does a factory reset when held. */
        app_reset_button_register(btn_handle, WIFI_RESET_BUTTON_TIMEOUT, FACTORY_RESET_BUTTON_TIMEOUT);
    } else {
        ESP_LOGE(TAG, "Could not set up the button on GPIO%d", CONFIG_APP_BUTTON_GPIO);
    }
#endif
}

void app_driver_init(void)
{
    for (int i = 0; i < APP_CHANNEL_COUNT; i++) {
        s_channel[i].gpio = s_channel_gpio[i];
        s_channel[i].power = false;
        /* Write the "off" level before the pin becomes an output, so that
         * active-low modules do not pulse on while booting. */
        channel_write(&s_channel[i]);
        if (s_channel[i].gpio >= 0) {
            config_output(s_channel[i].gpio);
        }
        ESP_LOGI(TAG, "Channel %d on GPIO%d", i + 1, s_channel[i].gpio);
    }
    led_init();
    button_init();
}

bool app_driver_get_state(int channel)
{
    if (channel < 0 || channel >= APP_CHANNEL_COUNT) {
        return false;
    }
    return s_channel[channel].power;
}

bool app_driver_set_state(int channel, bool state)
{
    if (channel < 0 || channel >= APP_CHANNEL_COUNT) {
        return false;
    }
    s_channel[channel].power = state;
    channel_write(&s_channel[channel]);
#if CONFIG_APP_LED_MODE_OUTPUTS
    led_refresh();
#endif
    return state;
}
