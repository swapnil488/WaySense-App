package com.waysense.app;

import android.graphics.RectF;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Turns camera detections + the forward ultrasonic distance into one simple instruction:
 * CLEAR (no vibration), LEFT, RIGHT or STOP. The camera frame is split into Left / Centre / Right
 * thirds; every object adds "blockage" to the thirds it covers, more when it is nearer (lower in
 * the frame, since the phone is tilted down) and bigger.
 */
final class NavigationEngine {

    enum Action { CLEAR, LEFT, RIGHT, STOP }

    static final class Decision {
        final Action action;
        final float left, centre, right;  // blockage 0..1 per third
        final float urgency;              // 0..1, how close / how blocked the centre is
        final String label;               // main object in the way, or null
        final int forwardCm;              // forward ultrasonic, or -1 if unknown

        Decision(Action action, float left, float centre, float right, float urgency, String label, int forwardCm) {
            this.action = action;
            this.left = left;
            this.centre = centre;
            this.right = right;
            this.urgency = urgency;
            this.label = label;
            this.forwardCm = forwardCm;
        }
    }

    private static final float ENTER_BLOCKED = 0.45f;
    private static final float EXIT_BLOCKED = 0.30f;
    private static final float SIDE_BLOCKED = 0.50f;
    private static final float SIDE_HYSTERESIS = 0.15f;
    private static final int ULTRASONIC_RANGE_CM = 150;
    private static final int STOP_CM = 35;
    private static final long STATUS_FRESH_MS = 1500;
    private static final float SMOOTHING = 0.5f;

    private static final Map<String, Float> CLASS_WEIGHT = new HashMap<>();
    static {
        String[] heavy = {"car", "bus", "truck", "motorcycle", "bicycle", "train"};
        String[] normal = {"person", "chair", "bench", "couch", "dining table", "bed", "potted plant",
                "fire hydrant", "stop sign", "parking meter", "dog", "cow", "horse", "suitcase",
                "refrigerator", "toilet", "tv", "oven", "sink", "umbrella"};
        String[] small = {"cup", "bottle", "cell phone", "book", "remote", "mouse", "keyboard",
                "laptop", "spoon", "fork", "knife", "bowl", "clock", "vase", "scissors", "toothbrush",
                "banana", "apple", "orange", "sandwich", "donut", "cake", "pizza", "hot dog", "carrot",
                "broccoli", "wine glass", "handbag", "tie", "frisbee", "sports ball", "kite"};
        for (String s : heavy) CLASS_WEIGHT.put(s, 1.2f);
        for (String s : normal) CLASS_WEIGHT.put(s, 1.0f);
        for (String s : small) CLASS_WEIGHT.put(s, 0.3f);
    }

    private final float[] smooth = new float[3];
    private List<Detection> previous = java.util.Collections.emptyList();
    private String mainLabel;
    private Protocol.Status status;
    private Action last = Action.CLEAR;
    private long lastPulseAt;

    void onDetections(List<Detection> dets) {
        float[] raw = new float[3];
        float bestCentre = 0f;
        String best = null;
        List<Detection> prev = previous;
        previous = dets;
        for (Detection d : dets) {
            if (isOwnBody(d)) continue;
            // Must also have been seen in the previous frame: one-frame flickers are ignored.
            if (!seenBefore(d, prev)) continue;
            RectF b = d.box;
            Float wObj = CLASS_WEIGHT.get(d.label);
            float weight = wObj == null ? 0.7f : wObj;
            float closeness = clamp((b.bottom - 0.35f) / 0.65f, 0.1f, 1f);
            float size = (float) Math.min(1.0, Math.sqrt(b.width() * b.height()) * 2.0);
            for (int s = 0; s < 3; s++) {
                float lo = s / 3f, hi = (s + 1) / 3f;
                float cover = Math.max(0f, Math.min(b.right, hi) - Math.max(b.left, lo)) * 3f;
                float add = weight * cover * (0.5f + 0.5f * closeness) * size;
                raw[s] += add;
                if (s == 1 && add > bestCentre) {
                    bestCentre = add;
                    best = d.label;
                }
            }
        }
        for (int s = 0; s < 3; s++) {
            smooth[s] = SMOOTHING * smooth[s] + (1 - SMOOTHING) * clamp(raw[s], 0f, 1f);
        }
        mainLabel = best;
    }

    /**
     * The phone looks down, so the wearer's own feet / legs show up as a "person" in the lower part
     * of the frame (seen in the test video). A real person ahead reaches well above the middle.
     */
    static boolean isOwnBody(Detection d) {
        return "person".equals(d.label) && d.box.top > 0.5f;
    }

    private static boolean seenBefore(Detection d, List<Detection> prev) {
        for (Detection p : prev) {
            if (p.cls == d.cls && iou(p.box, d.box) > 0.25f) return true;
        }
        return false;
    }

    private static float iou(RectF a, RectF b) {
        float ix = Math.max(0f, Math.min(a.right, b.right) - Math.max(a.left, b.left));
        float iy = Math.max(0f, Math.min(a.bottom, b.bottom) - Math.max(a.top, b.top));
        float inter = ix * iy;
        float union = a.width() * a.height() + b.width() * b.height() - inter;
        return union <= 0f ? 0f : inter / union;
    }

    void onStatus(Protocol.Status s) { status = s; }

    int forwardCm(long now) {
        if (status == null || now - status.receivedAt > STATUS_FRESH_MS) return -1;
        return status.forwardCm >= 0 ? status.forwardCm : -1;
    }

    Decision decide(long now) {
        float l = smooth[0], c = smooth[1], r = smooth[2];
        int fwd = forwardCm(now);
        if (fwd >= 0 && fwd < ULTRASONIC_RANGE_CM) {
            float near = clamp((ULTRASONIC_RANGE_CM - fwd) / 110f, 0f, 1f);
            c = Math.max(c, 0.35f + 0.65f * near);
        }
        boolean blocked = last == Action.CLEAR ? c > ENTER_BLOCKED : c > EXIT_BLOCKED;
        Action a;
        if (!blocked) {
            a = Action.CLEAR;
        } else if ((fwd >= 0 && fwd < STOP_CM) || Math.min(l, r) > SIDE_BLOCKED) {
            a = Action.STOP;
        } else if (last == Action.LEFT && l < r + SIDE_HYSTERESIS) {
            a = Action.LEFT;
        } else if (last == Action.RIGHT && r < l + SIDE_HYSTERESIS) {
            a = Action.RIGHT;
        } else {
            a = l <= r ? Action.LEFT : Action.RIGHT;
        }
        last = a;
        String label = mainLabel != null ? mainLabel : (fwd >= 0 && fwd < ULTRASONIC_RANGE_CM ? "obstacle" : null);
        return new Decision(a, l, c, r, clamp(c, 0f, 1f), blocked ? label : null, fwd);
    }

    /** The vibration command to send now for this decision, or null if nothing is due yet. */
    String hapticCommand(Decision d, long now) {
        switch (d.action) {
            case LEFT:
            case RIGHT: {
                if (now - lastPulseAt < 800) return null;
                lastPulseAt = now;
                int strength = (int) (60 + 60 * d.urgency);
                return d.action == Action.LEFT ? Protocol.vibrate(strength, 0, 0, 250)
                        : Protocol.vibrate(0, 0, strength, 250);
            }
            case STOP:
                if (now - lastPulseAt < 900) return null;
                lastPulseAt = now;
                return Protocol.vibrate(0, 120, 0, 600);
            default:
                return null;
        }
    }

    private static float clamp(float v, float lo, float hi) { return Math.max(lo, Math.min(hi, v)); }
}
