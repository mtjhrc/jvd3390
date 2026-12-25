# JVD3390

> **Notice:** one-off personal project, **not maintained**. Provided as-is, MIT
> licensed — fork it and change whatever you want.

Android home-screen widgets for Tuya-based weather stations (developed for the
[JVD RB3390.2](https://vlahova.cz/cs/radiem-rizena-meteorologicka-stanice-jvd-rb3390-2)).
The station exposes its sensors through the Tuya cloud; this app
polls them and shows indoor / outdoor temperature and humidity directly on your
home screen. Not affiliated with the station vendor.

## Widgets

Three layouts are available in the system widget picker:

| Variant | Size | Shows |
| --- | --- | --- |
| **Weather Station** | 4x2 landscape | Titled columns: temperature, humidity below, comfort text under indoor |
| **Weather Station (strip)** | 4x1 | Four big numbers only, humidity beneath each temperature |
| **Weather Station (column)** | 2x4 portrait | Stacked rows, titles left, values right-aligned |

- Tap a widget to refresh immediately; otherwise it refreshes on a
  user-configurable interval (WorkManager, 15 min minimum).
- Automatic day/night colors.
- All variants update together after every successful poll.

![JVD3390 strip widget](screenshot.png)

## Setup

1. Create a Tuya IoT cloud project and link your weather station device
   (the station must already work in the Tuya Smart app).
2. Install the app and open it — enter your Tuya **Access ID**, **Access Secret**,
   **Device ID** and API endpoint (EU: `https://openapi.tuyaeu.com`).
3. Pick the refresh interval in minutes and tap **Save**.
4. Long-press your home screen → *Widgets* → add one of the three variants.
