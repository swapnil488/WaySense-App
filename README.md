# WaySense — phone app

Android app for **WaySense**, a wearable haptic wayfinding system for visually impaired users.
The phone, worn on a chest mount and tilted slightly down, runs the camera and object detection.
An ESP32 on the harness reads two ultrasonic sensors and drives three vibration motors
(Left / Centre / Right). They talk over Bluetooth Low Energy.

## What the app does
* **Camera + YOLOv8n** (COCO, 320 px, ONNX Runtime on the phone) splits the view into Left / Centre / Right thirds and scores how blocked each is; nearer and bigger objects count more.
* **Fuses the forward ultrasonic distance** from the belt into the centre score.
* **Guides with vibration:** left motor = move left, right motor = move right, long centre buzz = stop, silence = path clear.
* **Spoken alerts:** "Person ahead. Go left.", "Stop. Chair ahead, under one metre", "Drop-off ahead. Stop.", belt connected / disconnected / not responding, sensor or motor problem, low phone battery.
* **Safety on the belt itself:** drop-off and forward-obstacle feedback run on the ESP32 even if the phone disconnects (see `PROTOCOL.md`).
* Buttons: Start / Pause guiding, Voice on / off, Test motors, Calibrate floor.

## Build
Open in Android Studio, or run `build_apk.bat` on Windows. Output: `app/build/outputs/apk/debug/app-debug.apk`.
AGP 9.5.2, Gradle 9.9.1, compileSdk 36, minSdk 26 (Android 8+), Java 11.

## Files
| File | Role |
|---|---|
| `MainActivity.java` | Screen, permissions, camera, wiring everything together |
| `YoloDetector.java` | YOLOv8n ONNX inference + NMS |
| `NavigationEngine.java` | Left / Centre / Right blockage → CLEAR / LEFT / RIGHT / STOP, vibration timing |
| `BleLink.java` | Finds and stays connected to the ESP32 named `WaySense` |
| `Protocol.java` / `PROTOCOL.md` | Messages shared with the ESP32 firmware |
| `Speaker.java` | Text-to-speech with anti-spam rules |
| `OverlayView.java` | Boxes and blockage bars on the preview |

## ESP32 firmware
`firmware/WaySenseBelt/WaySenseBelt.ino` — open in Arduino IDE, board **ESP32 Dev Module**, Upload Speed **115200**.
Needs the **esp32 by Espressif 4.x** board package (uses the new `BLE.h` / `BLEStream` API; no extra libraries).
It advertises as `WaySense`, reads both ultrasonic sensors, drives the three DRV2605L motors and handles drop-off
and forward-obstacle warnings on its own. The first time it starts it learns the normal floor distance from
10 readings (stand still, looking ahead); **Calibrate floor** in the app redoes this.
