# WaySense Bluetooth protocol (phone ⇄ ESP32)

Bluetooth Low Energy, Nordic UART Service layout, so generic tools such as **nRF Connect** can talk to the belt too.

| Item | UUID |
|---|---|
| Service | `6E400001-B5A3-F393-E0A9-E50E24DCCA9E` |
| RX — phone writes commands | `6E400002-B5A3-F393-E0A9-E50E24DCCA9E` |
| TX — ESP32 notifies status | `6E400003-B5A3-F393-E0A9-E50E24DCCA9E` |

The ESP32 advertises as **`WaySense`**. All messages are short ASCII lines ending in `\n`.

## ESP32 → phone

| Message | Meaning |
|---|---|
| `H,WaySense,<fw>` | Hello, sent right after the phone subscribes. `<fw>` = firmware version number |
| `S,<fwd>,<floor>,<flags>,<base>` | Status, 5 times a second |
| `C,ok,<cm>` / `C,fail` | Result of a floor calibration started by the phone (`ok` also sent after the automatic one) |

* `<fwd>` / `<floor>`: distance in cm. `-1` = no echo or no trustworthy reading (readings under 20 cm are ignored), `-2` = sensor fault (ECHO stuck high).
* `<base>`: calibrated normal floor distance in cm (0 = not calibrated yet).
* `<flags>` bits: `1` drop-off ahead · `2` forward obstacle near · `4` motor driver missing · `8` sensor fault · `16` step / low obstacle on the floor path · `32` forward sensor blocked (keeps reading under 20 cm) · `64` floor sensor can't see the floor (most pings unanswered: aimed too flat or very shiny floor); drop-off/step are not judged then.

## Phone → ESP32

| Command | Meaning |
|---|---|
| `A` | Heartbeat, about once a second while the phone is guiding. While heartbeats are fresh (< 2.5 s) the ESP32 leaves forward-obstacle feedback to the phone. |
| `V,<l>,<c>,<r>,<ms>` | Vibrate Left/Centre/Right at strength 0–127 for `<ms>` milliseconds (max 1500), then stop. |
| `T` | Test: buzz Left, Centre, Right in turn. |
| `C` | Calibrate the floor: needs 12 steady readings within 8 s (stand still, looking ahead). Saved on the ESP32; answered with `C,ok,<cm>` or `C,fail`. |
| `K,<near>,<drop>` | Thresholds in cm: forward "near" distance, and how much deeper than normal the floor must be to count as a drop-off. |

## Who decides what

* **ESP32 alone (always on, works without the phone):** drop-off ahead (4 of the last 6 floor readings > normal + 30 cm, and only while at least 6 of the last 8 pings were answered; "no echo" never counts, shiny floors cause it) → all three motors pulse hard; this overrides everything. Step / low obstacle → two short centre pulses.
* **ESP32 alone when no phone heartbeat:** forward obstacle closer than `<near>` → centre motor pulses, faster as it gets closer.
* **Phone (when connected):** camera + YOLOv8n + forward distance decide the direction: **left motor = move left, right motor = move right, long centre buzz = stop**. Silence = path clear.

The phone treats the belt's drop-off as a second opinion: when depth clearly sees the floor carrying on along the lane, the belt's drop-off is ignored.
