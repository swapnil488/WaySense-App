# WaySense — phone app

Android app for **WaySense**, a wearable haptic wayfinding system for visually impaired users.
The phone, worn on a chest mount and tilted slightly down, runs the camera and object detection.
An ESP32 on the harness reads two ultrasonic sensors and drives three vibration motors
(Left / Centre / Right). They talk over Bluetooth Low Energy.

## What the app does (v2.0: floor-lane guidance)
Instead of asking "what is that object?", every frame asks **"is the floor in front of me clear, and still there, for the next 1.5 m?"**
* **ARCore Depth** gives a distance for every pixel. Each one becomes a 3D point (metres ahead, sideways, height above the floor ARCore found).
* A **0.7 m wide walking lane, 1.5 m long** is checked on the floor. **Anything** rising 12 cm–2 m out of it blocks the path (wall, desk, chair legs, pillar, person), whether or not the AI has a name for it. Floor **dropping away** in the lane = stairs down / edge. A low, lane-wide block = step up.
* **Recall (v2.3):** as you walk, ARCore keeps track of where the phone is, so every obstacle and every patch of clear floor is written into a 10 cm top-down grid (`OccupancyMap`) that remembers about 15 s, including things that have left the camera view. `PathPlanner` checks headings from 70° left to 70° right for the longest clear 0.6 m walkway (up to 4 m) and sticks to the chosen route unless another is clearly better. That route decides left/right, triggers an early soft **"Bear left/right"** before you reach an obstacle, and says "Stop" only when no way is clear. The mini-map in the top-right corner shows this memory (red = obstacle, green = clear floor, green line = route).
* Side lanes decide the way round: **left motor = go left, right motor = go right, long centre buzz = stop**, all three hard = drop-off, silence = clear.
* The **belt's forward ultrasonic** adds what depth can't see (glass); its **floor sensor** is a second opinion on drop-offs.
* **YOLOv8n** only names the obstacle for the voice ("Chair ahead. Go left.").
* Overlay: the lane drawn on the floor (green = clear, red = blocked), red dots = depth points blocking it, magenta = floor dropping away.
* Phones without ARCore Depth fall back to estimating distance from where detected objects meet the floor (much weaker).
* Spoken alerts, belt connect/disconnect, belt not responding, sensor/motor problems, forward sensor blocked, floor calibration result, low phone battery.

Wear the phone on the chest mount, camera looking ahead and slightly down, and move a little at the start so ARCore can find the floor.

## Build
Open in Android Studio, or run `build_apk.bat` on Windows. Output: `app/build/outputs/apk/debug/app-debug.apk`.
AGP 9.5.2, Gradle 9.9.1, compileSdk 36, minSdk 26 (Android 8+), Java 11.

## Files
| File | Role |
|---|---|
| `MainActivity.java` | Screen, permissions, ARCore session, belt fusion, haptics |
| `YoloDetector.java` | YOLOv8n ONNX inference + NMS |
| `DepthObstacleFinder.java` | Depth map → 3D points → walking-lane obstacles, side lanes, drop-offs |
| `OccupancyMap.java`, `PathPlanner.java` | Remembered floor map and route choice (recall) |
| `DirectionView.java`, `MiniMapView.java` | Big direction symbol and memory mini-map |
| `NavigationAdvisor.java` | Scene → CLEAR / GO_LEFT / GO_RIGHT / STOP with smoothing and speech timing |
| `FrameGrabber.java`, `BackgroundRenderer.java` | ARCore camera image, depth, pose and floor plane |
| `BleLink.java` | Finds and stays connected to the ESP32 named `WaySense` |
| `Protocol.java` / `PROTOCOL.md` | Messages shared with the ESP32 firmware |
| `Speaker.java` | Text-to-speech with anti-spam rules |
| `OverlayView.java` | Lane, depth points and labelled boxes on the camera view |

## ESP32 firmware
`firmware/WaySenseBelt/WaySenseBelt.ino` — open in Arduino IDE, board **ESP32 Dev Module**, Upload Speed **115200**.
Needs the **esp32 by Espressif 4.x** board package (uses the new `BLE.h` / `BLEStream` API; no extra libraries).
It advertises as `WaySense`, reads both ultrasonic sensors, drives the three DRV2605L motors and handles drop-off
and forward-obstacle warnings on its own. The first time it starts it learns the normal floor distance from
10 readings (stand still, looking ahead); **Calibrate floor** in the app redoes this.
