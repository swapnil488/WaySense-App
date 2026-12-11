// =====================================================================
//  WaySense belt firmware (ESP32 38-pin DevKit, "ESP32 Dev Module")
//  Talks to the WaySense phone app over Bluetooth LE (see PROTOCOL.md).
//
//  Hardware (final wiring guide):
//    Forward HC-SR04: TRIG GPIO25, ECHO GPIO34 (through BSS138 shifter)
//    Floor   HC-SR04: TRIG GPIO26, ECHO GPIO35 (through BSS138 shifter)
//    PCA9546 I2C mux 0x70 on SDA GPIO21 / SCL GPIO22
//    DRV2605L 0x5A on mux channels 0 / 1 / 2 = Left / Centre / Right motor
//
//  Works on its own too: drop-off warning always, and forward-obstacle
//  warning whenever the phone is not guiding.
//
//  Serial Monitor (115200) prints one short line a second:
//    "55/181 f0 P1 c1" = forward cm / floor cm, flags, phones connected,
//                        commands received from the phone in the last second
// =====================================================================
#include <Wire.h>
#include <Preferences.h>
#include <BLE.h>          // ESP32 Arduino core 4.x BLE library

#define FW_VERSION "3"

// ---------------- pins & addresses ----------------
const int TRIG_FWD = 25, ECHO_FWD = 34;
const int TRIG_FLOOR = 26, ECHO_FLOOR = 35;
const uint8_t MUX = 0x70, DRV = 0x5A;
enum { M_LEFT = 0, M_CENTRE = 1, M_RIGHT = 2 };

// ---------------- protocol ----------------
// BLEStream = Nordic UART Service: 6e400001 service, 6e400002 phone writes, 6e400003 we notify
const int NO_ECHO = -1, FAULT = -2;
const int FLAG_DROP = 1, FLAG_NEAR = 2, FLAG_DRIVER_MISSING = 4, FLAG_SENSOR_FAULT = 8, FLAG_STEP = 16,
          FLAG_FWD_BLOCKED = 32,   // forward sensor keeps reading < MIN_VALID_CM (something on it)
          FLAG_FLOOR_UNSEEN = 64;  // floor sensor mostly gets no echo: it can't judge drop-offs
const int MIN_VALID_CM = 20;       // closer readings are the sensor seeing its own mount, clothes or hand
const int MAX_VALID_CM = 400;

// ---------------- settings (phone can change near/drop with "K") ----------------
int nearCm = 100;     // forward obstacle closer than this = near
int dropCm = 30;      // floor this much deeper than normal = drop-off
int stepCm = 25;      // floor this much shallower than normal = step / low obstacle
int baseCm = 0;       // normal floor distance (0 = not calibrated yet)

// ---------------- state ----------------
Preferences prefs;
BLEStream ble;
bool phoneConnected = false;
unsigned long connectedAt = 0;
bool helloSent = false;
String rxLine;
int cmdCount = 0;

int fwdCm = NO_ECHO, floorCm = NO_ECHO;
int flags = 0;
bool driverOk[3] = {false, false, false};
uint8_t level[3] = {255, 255, 255};       // last RTP level written (255 = unknown)

unsigned long lastHeartbeat = 0;           // phone "A"
unsigned long vibrateUntil = 0;            // phone "V"
uint8_t vibrateLevel[3] = {0, 0, 0};
unsigned long testStartedAt = 0;           // "T"
bool testing = false;
bool calibrating = false;                  // "C" from the phone, or first start-up
bool calFromPhone = false;
unsigned long calibrateStarted = 0;
int calSamples[12];
int calN = 0;

// =====================================================================
//  Haptic drivers
// =====================================================================
void muxSelect(uint8_t ch) { Wire.beginTransmission(MUX); Wire.write(1 << ch); Wire.endTransmission(); }
bool present(uint8_t a) { Wire.beginTransmission(a); return Wire.endTransmission() == 0; }
void drvWrite(uint8_t r, uint8_t v) { Wire.beginTransmission(DRV); Wire.write(r); Wire.write(v); Wire.endTransmission(); }
uint8_t drvRead(uint8_t r) {
  Wire.beginTransmission(DRV); Wire.write(r); Wire.endTransmission(false);
  Wire.requestFrom(DRV, (uint8_t)1);
  return Wire.available() ? Wire.read() : 0;
}

// Put one driver in real-time playback (RTP) mode for an ERM coin motor, motor off.
bool initDriver(int m) {
  muxSelect(m); delay(2);
  if (!present(DRV)) return false;
  drvWrite(0x01, 0x00);                        // out of standby
  drvWrite(0x03, 0x01);                        // ERM library
  drvWrite(0x1A, drvRead(0x1A) & 0x7F);        // ERM (not LRA)
  drvWrite(0x1D, drvRead(0x1D) | 0x20);        // ERM open loop
  drvWrite(0x02, 0x00);                        // level 0
  drvWrite(0x01, 0x05);                        // RTP mode
  level[m] = 0;
  return true;
}

void setMotor(int m, uint8_t v) {
  if (!driverOk[m] || level[m] == v) return;
  muxSelect(m);
  drvWrite(0x02, v);
  level[m] = v;
}

void setMotors(uint8_t l, uint8_t c, uint8_t r) { setMotor(M_LEFT, l); setMotor(M_CENTRE, c); setMotor(M_RIGHT, r); }

void checkDrivers() {
  bool missing = false;
  for (int m = 0; m < 3; m++) {
    muxSelect(m); delay(1);
    bool ok = present(DRV);
    if (ok && !driverOk[m]) ok = initDriver(m);   // came back (e.g. loose wire reseated)
    if (!ok) level[m] = 255;
    driverOk[m] = ok;
    if (!ok) missing = true;
  }
  flags = missing ? (flags | FLAG_DRIVER_MISSING) : (flags & ~FLAG_DRIVER_MISSING);
}

// =====================================================================
//  Ultrasonic sensors
// =====================================================================
void notify(const String &line);

int readSensor(int trig, int echo) {
  if (digitalRead(echo) == HIGH) return FAULT;   // should idle LOW
  digitalWrite(trig, LOW);  delayMicroseconds(2);
  digitalWrite(trig, HIGH); delayMicroseconds(10);
  digitalWrite(trig, LOW);
  unsigned long us = pulseIn(echo, HIGH, 25000UL);  // ~4.3 m
  if (us == 0) return NO_ECHO;
  return (int)(us / 58);
}

int sortedMedian(int *v, int n) {
  int t[16];
  for (int i = 0; i < n; i++) t[i] = v[i];
  for (int i = 1; i < n; i++) { int x = t[i], j = i - 1; while (j >= 0 && t[j] > x) { t[j + 1] = t[j]; j--; } t[j + 1] = x; }
  return t[n / 2];
}

// ---------- forward sensor ----------
// Keeps the last 8 raw readings. Readings under 20 cm are not trusted (in the test video the forward
// sensor sat at 3-16 cm for minutes with nothing in front of it); if most recent readings are like
// that, the sensor is reported as blocked instead of shouting "stop" forever.
int fwdRaw[8]; int fwdPos = 0; bool fwdFull = false;
void updateForward(int raw) {
  fwdRaw[fwdPos] = raw; fwdPos = (fwdPos + 1) % 8; if (fwdPos == 0) fwdFull = true;
  int n = fwdFull ? 8 : fwdPos;
  int valid[8], nv = 0, tooClose = 0, faults = 0;
  for (int i = 0; i < n; i++) {
    int r = fwdRaw[i];
    if (r == FAULT) faults++;
    else if (r > 0 && r < MIN_VALID_CM) tooClose++;
    else if (r >= MIN_VALID_CM && r <= MAX_VALID_CM) valid[nv++] = r;
  }
  if (faults > n / 2) { fwdCm = FAULT; flags &= ~(FLAG_NEAR | FLAG_FWD_BLOCKED); return; }
  if (fwdFull && tooClose >= 6) flags |= FLAG_FWD_BLOCKED; else if (tooClose <= 2) flags &= ~FLAG_FWD_BLOCKED;
  // need 3 agreeing readings before reporting something: one stray echo is ignored
  fwdCm = nv >= 3 ? sortedMedian(valid, nv) : NO_ECHO;
  if (fwdCm > 0 && fwdCm < nearCm) flags |= FLAG_NEAR; else flags &= ~FLAG_NEAR;
}

// ---------- floor sensor ----------
// Shiny tiles often bounce the pulse away (no echo) when the sensor looks at the floor at a shallow
// angle. Then the only echoes left come from far walls, which look "deeper than the floor" - in the
// Dec 2026 test videos that alone produced most false drop-offs. So the belt judges drop-offs and
// steps only while it really sees the floor (at least 6 of the last 8 pings answered); otherwise it
// reports FLAG_FLOOR_UNSEEN and stays quiet.
int floorWin[8]; int floorWinPos = 0; bool floorWinFull = false;     // every ping, incl. no echo
int floorRaw[6]; int floorPos = 0; bool floorFull = false;           // valid readings only

void startCalibration(bool fromPhone) {
  calibrating = true; calFromPhone = fromPhone; calibrateStarted = millis(); calN = 0;
}

void finishCalibration(bool ok, int value) {
  calibrating = false;
  if (ok) { baseCm = value; prefs.putInt("base2", value); }
  Serial.printf(ok ? "base %d cm\n" : "calibration failed\n", value);
  if (ok || calFromPhone) notify(ok ? "C,ok," + String(value) + "\n" : String("C,fail\n"));
}

void updateFloor(int raw) {
  bool valid = raw >= MIN_VALID_CM && raw <= MAX_VALID_CM;
  if (raw == FAULT) { floorCm = FAULT; return; }

  if (calibrating) {
    if (valid && calN < 12) calSamples[calN++] = raw;
    if (calN == 12) {
      int med = sortedMedian(calSamples, 12);
      int close = 0;                                   // readings within 15 cm of the median
      for (int i = 0; i < 12; i++) if (abs(calSamples[i] - med) <= 15) close++;
      if (close >= 10 && med >= 50 && med <= 300) finishCalibration(true, med);
      else calN = 0;                                   // too unsteady: keep trying
    }
    if (millis() - calibrateStarted > 8000) finishCalibration(false, 0);
  }

  floorWin[floorWinPos] = valid ? raw : NO_ECHO;
  floorWinPos = (floorWinPos + 1) % 8; if (floorWinPos == 0) floorWinFull = true;
  int answered = 0, wn = floorWinFull ? 8 : floorWinPos;
  for (int i = 0; i < wn; i++) if (floorWin[i] > 0) answered++;
  if (floorWinFull && answered <= 3) {
    flags |= FLAG_FLOOR_UNSEEN;
    flags &= ~(FLAG_DROP | FLAG_STEP);                 // can't judge: say nothing rather than guess
  } else if (answered >= 6) {
    flags &= ~FLAG_FLOOR_UNSEEN;
  }

  if (!valid) { floorCm = raw > 0 && raw < MIN_VALID_CM ? floorCm : NO_ECHO; return; }
  floorRaw[floorPos] = raw; floorPos = (floorPos + 1) % 6; if (floorPos == 0) floorFull = true;
  int n = floorFull ? 6 : floorPos;
  floorCm = sortedMedian(floorRaw, n);
  if (baseCm == 0 || n < 6 || !floorWinFull || answered < 6) { flags &= ~(FLAG_DROP | FLAG_STEP); return; }

  int deeper = 0, shallower = 0, normal = 0;
  for (int i = 0; i < 6; i++) {
    if (floorRaw[i] > baseCm + dropCm) deeper++;
    else if (floorRaw[i] < baseCm - stepCm) shallower++;
    else normal++;
  }
  bool latestDeeper = raw > baseCm + dropCm;
  if (deeper >= 4 && latestDeeper) flags |= FLAG_DROP;
  else if (normal >= 3 || shallower >= 3) flags &= ~FLAG_DROP;
  if (shallower >= 4 && raw < baseCm - stepCm) flags |= FLAG_STEP;
  else if (normal >= 3 || deeper >= 3) flags &= ~FLAG_STEP;
}

// =====================================================================
//  Bluetooth
// =====================================================================
void handleCommand(const char *t);

void notify(const String &line) {
  if (!phoneConnected) return;
  ble.write((const uint8_t *)line.c_str(), line.length());
}

// Collect bytes from the phone into lines and act on each complete line.
void readPhone() {
  while (ble.available()) {
    int c = ble.read();
    if (c < 0) break;
    if (c == '\n' || c == '\r') {
      rxLine.trim();
      if (rxLine.length() > 0) handleCommand(rxLine.c_str());
      rxLine = "";
    } else if (rxLine.length() < 60) {
      rxLine += (char)c;
    }
  }
}

void handleCommand(const char *t) {
  unsigned long now = millis();
  cmdCount++;
  switch (t[0]) {
    case 'A':
      lastHeartbeat = now;
      break;
    case 'V': {
      int l = 0, c = 0, r = 0, ms = 0;
      if (sscanf(t, "V,%d,%d,%d,%d", &l, &c, &r, &ms) == 4) {
        vibrateLevel[0] = constrain(l, 0, 127);
        vibrateLevel[1] = constrain(c, 0, 127);
        vibrateLevel[2] = constrain(r, 0, 127);
        vibrateUntil = now + constrain(ms, 0, 1500);
        lastHeartbeat = now;
      }
      break;
    }
    case 'T':
      testing = true; testStartedAt = now;
      break;
    case 'C':
      startCalibration(true);
      break;
    case 'K': {
      int n = 0, d = 0;
      if (sscanf(t, "K,%d,%d", &n, &d) == 2) {
        nearCm = constrain(n, 30, 300);
        dropCm = constrain(d, 10, 100);
        prefs.putInt("near", nearCm);
        prefs.putInt("drop", dropCm);
      }
      break;
    }
  }
}

// =====================================================================
//  What the motors should do right now (highest priority first)
// =====================================================================
void driveMotors(unsigned long now) {
  // 1. Drop-off: all three, hard and fast. Nothing overrides this.
  if (flags & FLAG_DROP) {
    bool on = (now % 250) < 150;
    uint8_t v = on ? 127 : 0;
    setMotors(v, v, v);
    return;
  }
  // 2. Motor test from the phone: Left, Centre, Right for 0.4 s each.
  if (testing) {
    unsigned long t = now - testStartedAt;
    if (t >= 1800) { testing = false; }
    else {
      int slot = t / 600; bool on = (t % 600) < 400;
      setMotors(on && slot == 0 ? 110 : 0, on && slot == 1 ? 110 : 0, on && slot == 2 ? 110 : 0);
      return;
    }
  }
  // 3. Direction from the phone.
  if ((long)(vibrateUntil - now) > 0) {
    setMotors(vibrateLevel[0], vibrateLevel[1], vibrateLevel[2]);
    return;
  }
  // 4. Step / low obstacle on the floor path: two short centre taps every 1.2 s.
  if (flags & FLAG_STEP) {
    unsigned long p = now % 1200;
    bool on = p < 80 || (p >= 160 && p < 240);
    setMotors(0, on ? 100 : 0, 0);
    return;
  }
  // 5. Forward obstacle, only when the phone isn't guiding: faster pulses when closer.
  bool phoneGuiding = phoneConnected && lastHeartbeat > 0 && now - lastHeartbeat < 2500;
  if (!phoneGuiding && (flags & FLAG_NEAR) && fwdCm > 0) {
    if (fwdCm < 30) { setMotors(0, 100, 0); return; }
    unsigned long period = map(constrain(fwdCm, 30, nearCm), 30, nearCm, 250, 900);
    bool on = (now % period) < 120;
    setMotors(0, on ? 100 : 0, 0);
    return;
  }
  setMotors(0, 0, 0);
}

// =====================================================================
void setup() {
  Serial.begin(115200);
  pinMode(TRIG_FWD, OUTPUT); pinMode(TRIG_FLOOR, OUTPUT);
  digitalWrite(TRIG_FWD, LOW); digitalWrite(TRIG_FLOOR, LOW);
  pinMode(ECHO_FWD, INPUT); pinMode(ECHO_FLOOR, INPUT);

  Wire.begin(21, 22);
  Wire.setClock(100000);
  for (int m = 0; m < 3; m++) driverOk[m] = initDriver(m);
  checkDrivers();

  prefs.begin("waysense", false);
  baseCm = prefs.getInt("base2", 0);          // v1's saved value was unreliable, so it is not reused
  if (baseCm == 0) startCalibration(false);   // first start: learn the normal floor
  nearCm = prefs.getInt("near", nearCm);
  dropCm = prefs.getInt("drop", dropCm);

  ble.onConnect([](const BLEConnInfo &c) {
    Serial.printf("+ %s\n", c.getAddress().toString().c_str());
  });
  ble.onDisconnect([](const BLEConnInfo &c, uint8_t reason) {
    Serial.printf("- %s\n", c.getAddress().toString().c_str());
  });
  BTStatus st = ble.begin("WaySense");   // advertises the UART service as "WaySense"
  if (!st) Serial.printf("BLE start failed: %s\n", st.toString());

  Serial.printf("WaySense fw %s  base %d  drivers %d%d%d\n", FW_VERSION, baseCm, driverOk[0], driverOk[1], driverOk[2]);
}

void loop() {
  static unsigned long lastSensor = 0, lastNotify = 0, lastDriverCheck = 0, lastPrint = 0;
  static bool readFloorNext = false;
  unsigned long now = millis();

  bool connected = ble.isConnected();
  if (connected && !phoneConnected) { connectedAt = now; helloSent = false; rxLine = ""; }
  if (!connected && phoneConnected) { lastHeartbeat = 0; vibrateUntil = 0; testing = false; }
  phoneConnected = connected;
  readPhone();

  // One sensor every 40 ms, alternating, so their echoes never mix.
  if (now - lastSensor >= 40) {
    lastSensor = now;
    if (readFloorNext) {
      updateFloor(readSensor(TRIG_FLOOR, ECHO_FLOOR));
    } else {
      updateForward(readSensor(TRIG_FWD, ECHO_FWD));
    }
    readFloorNext = !readFloorNext;
    bool fault = fwdCm == FAULT || floorCm == FAULT;
    flags = fault ? (flags | FLAG_SENSOR_FAULT) : (flags & ~FLAG_SENSOR_FAULT);
  }

  // Not calibrated yet (wearer kept moving): quietly try again every 10 s.
  if (baseCm == 0 && !calibrating && now - calibrateStarted > 10000) startCalibration(false);

  if (now - lastDriverCheck >= 2000) { lastDriverCheck = now; checkDrivers(); }

  driveMotors(now);

  if (phoneConnected && !helloSent && now - connectedAt > 800) {
    helloSent = true;
    notify(String("H,WaySense,") + FW_VERSION + "\n");
  }
  if (phoneConnected && now - lastNotify >= 200) {
    lastNotify = now;
    notify("S," + String(fwdCm) + "," + String(floorCm) + "," + String(flags) + "," + String(baseCm) + "\n");
  }
  if (now - lastPrint >= 1000) {
    lastPrint = now;
    Serial.printf("%d/%d f%d P%d c%d\n", fwdCm, floorCm, flags, (int)ble.peerCount(), cmdCount);
    cmdCount = 0;
  }
  delay(5);
}
