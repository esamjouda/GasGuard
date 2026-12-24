<img src="logo.png" alt="GasGuard logo" width="120" align="right">

# GasGuard — technical details

This is the full reference. For the overview, see the [README](../README.md).

**IoT LPG Gas Monitoring and Leak Detection**

GasGuard is an IoT prototype that monitors LPG cylinder usage, detects potential gas leaks, and provides estimated refill dates and AI-generated consumption advice through an Android application.

**UCSI University · Integrated Design Project 2 · June 2025 – January 2026**

<br>

## My Contribution

GasGuard was developed as a group engineering project. I, **Esam Jouda**, was responsible for all software development across three components.

- ESP32 firmware, sensor processing, and Bluetooth communication.
- Android application, user interface, consumption analytics, and Gemini integration.
- Firebase Cloud Functions, database integration, and notification system.

## Key Features

- **Live monitoring** — View cylinder weight, remaining gas percentage, sensor readings, and device status over Bluetooth Low Energy (BLE).
- **Leak detection** — Trigger a local buzzer and LED when gas sensor readings exceed the configured threshold.
- **Remote alerts** — Receive push notifications and escalate unacknowledged alerts to an emergency email contact after 60 seconds.
- **Consumption tracking** — Identify cooking sessions and refills from changes in cylinder weight.
- **Usage analytics** — Explore consumption through daily, weekly, monthly, and day-of-week charts.
- **Refill estimation** — Estimate remaining days of gas using recorded consumption history.
- **AI insights** — Generate personalized consumption advice using Gemini through Firebase AI Logic.

## System Architecture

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

The ESP32 handles sensor processing and local alarms independently of internet connectivity. BLE provides live communication with the Android app, while Firebase handles remote alert status, acknowledgements, and cooking session history.

## Technology Stack

| Component | Technologies |
| --- | --- |
| Embedded systems | ESP32, Arduino C++, HX711, LittleFS |
| Communication | Bluetooth Low Energy, Wi-Fi |
| Android | Kotlin, Jetpack Compose, Material 3 |
| Application architecture | MVVM, Hilt, Coroutines, Flow |
| Local storage | Room, DataStore |
| Cloud | Firebase Realtime Database, Authentication, Cloud Functions, Cloud Messaging |
| AI integration | Firebase AI Logic, Gemini 3.8 Flash |
| Backend | Node.js, Nodemailer |

## Technical Highlights

### Sensor processing and state detection

The firmware applies median filtering to load cell readings and trimmed-mean filtering to gas sensor measurements. A finite-state machine uses weight changes and gas readings to distinguish between idle, cooking, refill, and leak states.

Once a minute, the firmware averages the middle 8 of 12 weight readings. A loss of more than 5 g within five minutes that keeps growing indicates cooking, and a loss below 1.5 g within the same period indicates that it has stopped. A drop of more than 30 g within one minute is treated as a moved cylinder and restarts the weight history. The leak alarm starts at a filtered reading of 300 and clears below 270.

The gas sensor processing averages the middle 12 of 20 sorted samples to reduce the influence of outliers. The firmware enables leak detection after a 60-second warm-up period.

[Gas sensor processing](../firmware/GasGuard_Firmware/GasSensor.cpp) · [Scale filtering](../firmware/GasGuard_Firmware/ScaleManager.cpp) · [State machine](../firmware/GasGuard_Firmware/StateMachine.cpp)

### Consumption estimation

The Android dashboard calculates remaining gas using the measured cylinder weight and user-configured cylinder specifications.

```text
Remaining gas (kg) = Measured weight − Empty cylinder weight

Gas level (%) = (Remaining gas / Net capacity) × 100

Estimated days left = Remaining gas / Average daily consumption
```

The dashboard uses up to 14 recent cooking sessions to estimate average daily consumption. Session history is synchronized from Firebase and cached locally using Room.

[View implementation](../android/app/src/main/java/com/example/gasguard/ui/screens/dashboard/HomeViewModel.kt)

### AI-generated usage insights

The Android app integrates Gemini through Firebase AI Logic. When the user selects **Analyze**, the app constructs a prompt using:

- Current cylinder weight and remaining gas percentage.
- Estimated days of gas remaining.
- Recent cooking session durations and consumption.
- Aggregated usage statistics.

Gemini generates advice on consumption patterns, refill timing, and gas-saving practices. The app falls back to rule-based advice if the AI request fails or returns an empty response.

Leak detection and remaining-gas calculations run independently of Gemini.

[View AI implementation](../android/app/src/main/java/com/example/gasguard/domain/usecase/GenerateAiAdviceUseCase.kt)

### Alert escalation

1. The ESP32 detects a gas reading at or above the configured alarm threshold.
2. The buzzer and LED activate, and the firmware publishes `LEAK` to Firebase.
3. A Cloud Function records the alert and sends a push notification through Firebase Cloud Messaging.
4. The user can acknowledge the alert through the Android app to silence the buzzer.
5. If the same alert remains active and unacknowledged after 60 seconds, the function sends an emergency email through Nodemailer.
6. When the sensor reading falls below the clearing threshold, the firmware publishes `SAFE` and the cloud function marks the alert as resolved.

[View cloud functions](../cloud/functions/index.js)

### Firmware tests

41 scenarios play the complete firmware on a PC, in a simulated kitchen with a clock, a scale, a gas sensor, a router and a database. The firmware is compiled without any change; only the ESP32 libraries are replaced by stand-ins. 39 scenarios pass, and two document known problems.

```bash
pip install pytest ziglang
pytest firmware/tests
```

[How the tests work and what they do not show](../firmware/tests/README.md)

## Repository Structure

```text
GasGuard/
├── firmware/
│   ├── GasGuard_Firmware/     # ESP32 firmware
│   │   ├── GasGuard_Firmware.ino
│   │   ├── Config.h
│   │   ├── secrets.example.h
│   │   ├── BleService.cpp
│   │   ├── GasSensor.cpp
│   │   ├── ScaleManager.cpp
│   │   ├── StateMachine.cpp
│   │   └── StorageMgr.cpp
│   └── tests/                 # Firmware scenarios for the PC
│       ├── test_firmware.py       # Builds and plays the scenarios (pytest)
│       ├── scenarios.cpp
│       ├── kitchen.h              # The simulated world
│       ├── break_it.py            # Breaks the firmware on purpose to check the tests
│       └── stubs/             # Stand-ins for the ESP32 libraries
├── android/                   # Kotlin Android application
│   ├── local.properties.example
│   └── app/src/main/
├── cloud/                     # Firebase backend
│   ├── firebase.json
│   └── functions/
│       ├── index.js
│       ├── .env.example
│       └── scripts/           # Sample session data utilities
│           ├── .env.example
│           ├── cooking_sessions.csv
│           ├── inject_with_login.js
│           └── upload_sessions.js
├── docs/
│   └── logo.png
└── LICENSE
```

## Getting Started

### Prerequisites

- ESP32 development board
- Load cell with HX711 amplifier
- Analog gas sensor, buzzer, and status LED
- Arduino IDE with ESP32 board support
- Android Studio with Android SDK 36
- Android device running Android 8.0 (API 26) or later with BLE support
- Node.js 22, npm, and Firebase CLI
- Firebase project and Gmail account for email alerts

### 1. Configure Firebase

Create a Firebase project and configure the following services.

- Realtime Database
- Authentication with Email/Password sign-in
- Firebase Cloud Messaging
- Cloud Functions
- Firebase AI Logic with the Gemini Developer API backend

Create a Firebase Authentication user and register an Android application with the package name `com.example.gasguard`.

### 2. Restore configuration and credentials

The public repository uses `YOUR_...` placeholders in place of project-specific configuration and credentials. Git ignores `secrets.h`, `local.properties`, and both `.env` files.

| File | Required configuration |
| --- | --- |
| `firmware/GasGuard_Firmware/secrets.h` | Copy [`secrets.example.h`](../firmware/GasGuard_Firmware/secrets.example.h) to `secrets.h` in the same directory. Set `FIREBASE_HOST`, `FIREBASE_API_KEY`, `FIREBASE_USER`, and `FIREBASE_PASS`. |
| `android/local.properties` | Copy the three settings from [`android/local.properties.example`](../android/local.properties.example) into this file. Set `gasguard.firebaseDatabaseUrl`, `gasguard.firebaseAuthEmail`, and `gasguard.firebaseAuthPassword`. |
| [`cloud/.firebaserc`](../cloud/.firebaserc) | Replace `YOUR_PROJECT_ID` with your Firebase project ID. |
| `cloud/functions/.env` | Copy [`cloud/functions/.env.example`](../cloud/functions/.env.example) to `cloud/functions/.env`. Set the Realtime Database instance name and Gmail credentials as shown below. |

Use the full Realtime Database URL, including `https://`, for `FIREBASE_HOST` and `gasguard.firebaseDatabaseUrl`. Gradle passes the Android settings to `GasRepository.kt` through `BuildConfig`.

The following files are excluded from the repository and must be supplied locally where required.

| File location | Purpose |
| --- | --- |
| `android/app/google-services.json` | Firebase configuration downloaded for the registered Android application. |
| `cloud/functions/scripts/serviceAccountKey.json` | Firebase Admin SDK service account key, required only by the optional CSV upload script. |

For Cloud Functions, set `DATABASE_INSTANCE` to the instance name only. `index.js` builds the database URL as `https://<DATABASE_INSTANCE>.firebaseio.com` and uses the same instance for all three database triggers. The functions read environment variables without a `functions.config()` fallback.

```env
DATABASE_INSTANCE="YOUR_DATABASE_INSTANCE"
GMAIL_EMAIL="YOUR_GMAIL_ADDRESS"
GMAIL_PASSWORD="YOUR_GMAIL_APP_PASSWORD"
```

Use a Gmail app password for email authentication.

> **Security:** Keep populated credentials and private configuration files out of version control. [`cloud/firebase.json`](../cloud/firebase.json) excludes the entire `scripts/` directory from Cloud Functions deployments, including its `.env` file and service account key.

### 3. Deploy the cloud functions

From the repository root, install the dependencies and deploy the database triggers.

```bash
cd cloud
npm ci --prefix functions
firebase login
firebase deploy --only "functions:gasLeakAlert,functions:acknowledgeAlert,functions:onDeviceCreated"
```

The backend also includes `healthCheck`, its only HTTP endpoint. It reports the function status and whether email is configured. To deploy it separately, run `firebase deploy --only functions:healthCheck` from `cloud/`.

### 4. Upload the firmware

Open [`GasGuard_Firmware.ino`](../firmware/GasGuard_Firmware/GasGuard_Firmware.ino) in Arduino IDE and install the required libraries.

- HX711 (`HX711.h`)
- Firebase Arduino Client Library for ESP8266 and ESP32 (`Firebase_ESP_Client.h`)

The default GPIO assignments are defined in [`Config.h`](../firmware/GasGuard_Firmware/Config.h).

| Component | ESP32 GPIO |
| --- | --- |
| HX711 DOUT | 18 |
| HX711 SCK | 4 |
| Gas sensor | 36 |
| Buzzer | 13 |
| Status LED | 14 |

Review the scale calibration factor and sensor thresholds for your hardware, select the ESP32 board and port, set the partition scheme to **Huge APP** (the firmware does not fit into the default partition), and upload the sketch.

### 5. Run the Android application

1. Open the `android/` directory in Android Studio.
2. Confirm that `google-services.json` is present in `android/app/`.
3. Sync Gradle and run the application on a physical Android device.
4. Grant the requested Bluetooth and notification permissions.
5. Select **Scan for Devices** and connect to the GasGuard device.
6. Enter the empty cylinder weight and net gas capacity, then tare the unloaded scale.
7. Provide the Wi-Fi credentials and emergency email address.
8. Select **Finish & Save** to complete provisioning.

The ESP32 stores the Wi-Fi credentials and restarts. After the warm-up period, the dashboard's **Test Alarm** and **Test LED** controls can be used to check the hardware outputs.

## Sample Session Data

The [`cloud/functions/scripts/`](../cloud/functions/scripts/) directory includes two utilities for populating cooking session history.

| Script | Purpose |
| --- | --- |
| [`inject_with_login.js`](../cloud/functions/scripts/inject_with_login.js) | Generates simulated cooking sessions and uploads them using Firebase email/password authentication. |
| [`upload_sessions.js`](../cloud/functions/scripts/upload_sessions.js) | Imports the included [`cooking_sessions.csv`](../cloud/functions/scripts/cooking_sessions.csv) using the Firebase Admin SDK. |

Copy [`cloud/functions/scripts/.env.example`](../cloud/functions/scripts/.env.example) to `cloud/functions/scripts/.env` and set `FIREBASE_DATABASE_URL` for both scripts.

- For `inject_with_login.js`, also set `FIREBASE_PROJECT_ID`, `FIREBASE_WEB_API_KEY`, `FIREBASE_AUTH_EMAIL`, `FIREBASE_AUTH_PASSWORD`, and `DEVICE_ID` in that file.
- For `upload_sessions.js`, place `serviceAccountKey.json` in `cloud/functions/scripts/` and pass the device ID as a command-line argument.

```bash
cd cloud/functions/scripts

# Generate simulated cooking history
node inject_with_login.js

# Import cooking sessions from CSV
node upload_sessions.js YOUR_DEVICE_ID
```

> **Warning:** The CSV uploader deletes the selected device's existing session history after confirmation. Use a test device ID.

## Limitations

- The firmware reports filtered raw ADC readings, although the application labels them as PPM. The implementation does not include a calibrated conversion to gas concentration.
- Remaining-gas estimates depend on scale calibration, cylinder configuration, and available cooking history.
- Remote notifications and email escalation depend on internet connectivity and Firebase configuration.
- The current firmware was tested in a [PC simulation](../firmware/tests/README.md) and compiled for the ESP32, but not yet run on the device.
- The repository contains no documented detection accuracy, prediction accuracy, or safety certification results.

GasGuard is an academic engineering prototype and should not be relied upon as a certified gas safety device.

## License

Released under the [MIT License](../LICENSE).

Copyright © 2026 Esam Jouda.
