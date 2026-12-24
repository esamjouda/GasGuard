<img src="docs/logo.png" alt="GasGuard logo" width="110" align="right">

# GasGuard

**Esam Jouda** · Integrated Design Project 2 · UCSI University · Jun 2025 – Jan 2026

An IoT prototype that monitors LPG cylinder usage, detects gas leaks and escalates alerts, with an Android app for live readings, refill estimates and AI-generated usage advice. It was a group engineering project in which I wrote all of the software: the ESP32 firmware, the Android app and the Firebase cloud functions.

**ESP32 (Arduino C++) · Kotlin · Jetpack Compose · Firebase · Node.js · Gemini**

## Features

- **Live monitoring** over Bluetooth Low Energy: cylinder weight, remaining gas, sensor readings and device status.
- **Leak detection** with a local buzzer and LED that works without internet.
- **Remote alerts:** a push notification, then an emergency email if the leak is still unacknowledged after 60 seconds.
- **Consumption tracking:** cooking sessions and refills detected from weight changes, with daily, weekly, monthly and by-day charts.
- **Refill estimate** from recent cooking history, plus Gemini-generated advice with a rule-based fallback.

## Architecture

```mermaid
flowchart LR
    A[Load Cell + HX711] --> C[ESP32]
    B[Gas Sensor] --> C
    C --> D[Buzzer and LED]
    C <-->|BLE| E[Android App]
    C <-->|Wi-Fi| F[Firebase Realtime Database]
    E <--> F
    F --> G[Cloud Functions]
    G -->|Push Notifications| E
    G --> H[Emergency Email]
    E <-->|Firebase AI Logic| I[Gemini]
```

## Quick start

1. Create a Firebase project with Realtime Database, email/password Authentication, Cloud Messaging, Cloud Functions and Firebase AI Logic.
2. Fill in the configuration templates: `firmware/GasGuard_Firmware/secrets.h` (from `secrets.example.h`), `android/local.properties` (from `local.properties.example`) and `cloud/functions/.env` (from `.env.example`), and add your own `google-services.json`.
3. Deploy the cloud functions with Node.js 22: `cd cloud && npm ci --prefix functions && firebase deploy --only functions`.
4. Flash the firmware from the Arduino IDE, then run the app from Android Studio on a phone with BLE.

Step-by-step setup, the technical highlights (sensor filtering, state machine, alert flow) and the repository layout are in **[docs/DETAILS.md](docs/DETAILS.md)**.

## Tests

41 scenarios play the complete firmware on a PC, in a simulated kitchen: short leaks, restarts, Wi-Fi failures, a loose cable, meals on four burners and a random month. 39 pass, and two document known problems. [How it works](firmware/tests/README.md)

```bash
pip install pytest ziglang
pytest firmware/tests
```

## Limitations

- Gas readings are filtered raw ADC values labelled as PPM. There is no calibrated conversion to gas concentration.
- This is an academic prototype, not a certified gas safety device.

## License

MIT, see [LICENSE](LICENSE).
