package com.waysense.app;

import java.util.UUID;

/** Bluetooth protocol shared with the ESP32 firmware. See PROTOCOL.md. */
final class Protocol {
    private Protocol() {}

    static final String DEVICE_NAME = "WaySense";
    static final UUID SERVICE = UUID.fromString("6e400001-b5a3-f393-e0a9-e50e24dcca9e");
    static final UUID RX = UUID.fromString("6e400002-b5a3-f393-e0a9-e50e24dcca9e"); // phone writes
    static final UUID TX = UUID.fromString("6e400003-b5a3-f393-e0a9-e50e24dcca9e"); // ESP32 notifies
    static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");

    static final int FLAG_DROP = 1;
    static final int FLAG_NEAR = 2;
    static final int FLAG_DRIVER_MISSING = 4;
    static final int FLAG_SENSOR_FAULT = 8;
    static final int FLAG_STEP = 16;
    static final int FLAG_FWD_BLOCKED = 32;
    static final int FLAG_FLOOR_UNSEEN = 64;  // floor sensor mostly gets no echo (aimed too flat / shiny floor)   // forward sensor keeps seeing something < 20 cm (its mount, clothes, a hand)

    static final int NO_ECHO = -1;
    static final int FAULT = -2;

    static String heartbeat() { return "A\n"; }
    static String test() { return "T\n"; }
    static String calibrate() { return "C\n"; }

    static String vibrate(int left, int centre, int right, int ms) {
        return "V," + clamp(left) + "," + clamp(centre) + "," + clamp(right) + ","
                + Math.max(0, Math.min(1500, ms)) + "\n";
    }

    static String thresholds(int nearCm, int dropCm) {
        return "K," + nearCm + "," + dropCm + "\n";
    }

    private static int clamp(int v) { return Math.max(0, Math.min(127, v)); }

    /** One "S,fwd,floor,flags,base" line from the ESP32. */
    static final class Status {
        final int forwardCm, floorCm, flags, baseCm;
        final long receivedAt;

        Status(int forwardCm, int floorCm, int flags, int baseCm, long receivedAt) {
            this.forwardCm = forwardCm;
            this.floorCm = floorCm;
            this.flags = flags;
            this.baseCm = baseCm;
            this.receivedAt = receivedAt;
        }

        boolean has(int flag) { return (flags & flag) != 0; }

        static Status parse(String line, long now) {
            String[] p = line.split(",");
            if (p.length < 4 || !"S".equals(p[0])) return null;
            try {
                int base = p.length > 4 ? Integer.parseInt(p[4].trim()) : 0;
                return new Status(Integer.parseInt(p[1].trim()), Integer.parseInt(p[2].trim()),
                        Integer.parseInt(p[3].trim()), base, now);
            } catch (NumberFormatException e) {
                return null;
            }
        }
    }
}
