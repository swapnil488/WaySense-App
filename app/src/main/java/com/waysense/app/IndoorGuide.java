package com.waysense.app;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Follows one {@link IndoorRouter.Route} as the user walks and says what to do: turns ahead,
 * "turn left now", which way to face when off course, re-planning when lost, arrival.
 * Positions and headings are in the map frame; heading angles are atan2(hz, hx), so a positive
 * change means turning right. Plain Java.
 */
final class IndoorGuide {

    static final float TURN_MIN_DEG = 30f;       // smaller bends aren't announced
    static final float ANNOUNCE_M = 2.5f;        // "In 2 metres, turn left"
    static final float TURN_NOW_M = 0.5f;        // "Turn left now" (plus how far the user walks while it is said)
    static final float SPEECH_S = 1.0f;          // saying it and reacting takes about a second
    static final float ARRIVE_M = 0.7f;
    static final float OFF_ROUTE_M = 1.5f;
    static final long OFF_ROUTE_MS = 2000;
    static final float CUE_DEG = 35f;
    static final float CUE_OFF_DEG = 20f;        // ...when already 40 cm or more off the line
    static final long CUE_GAP_MS = 4000;
    static final float LOOK_AHEAD_M = 1.2f;

    static final class Turn {
        final float atM;          // distance along the route
        final float deg;          // + right, - left
        Turn(float atM, float deg) { this.atM = atM; this.deg = deg; }
    }

    final String placeName;
    final List<float[]> pts;
    final float[] cum;
    final List<Turn> turns = new ArrayList<>();
    private int nextTurn;
    private boolean announced, turnedNow;
    private float progress;
    private long offSince = -1, lastCueAt, quietUntil;
    private float speed = 0.6f, lastX = Float.NaN, lastZ;
    private long lastAt;
    boolean arrived, needsReplan;
    boolean belt;                                // belt connected: small heading errors go to haptics, not speech
    float steerDeg;                              // + = should turn right (for the belt), 0 when not guiding
    float[] target;                              // the point on the route being walked to (map frame)
    static final float BELT_CUE_DEG = 60f;       // with the belt, speak only big heading errors

    IndoorGuide(IndoorRouter.Route route, String placeName) {
        this.placeName = placeName;
        pts = route.points;
        cum = new float[pts.size()];
        for (int i = 1; i < pts.size(); i++) cum[i] = cum[i - 1] + IndoorRouter.dist(pts.get(i - 1), pts.get(i));
        for (int i = 1; i + 1 < pts.size(); i++) {
            float a1 = segAng(i - 1), a2 = segAng(i);
            float d = (float) Math.toDegrees(IndoorMap.wrapRad(a2 - a1));
            if (Math.abs(d) < TURN_MIN_DEG || cum[i] < 0.5f) continue;
            if (!turns.isEmpty() && cum[i] - turns.get(turns.size() - 1).atM < 0.8f) {
                Turn last = turns.remove(turns.size() - 1);        // two bends close together = one turn
                d += last.deg;
                if (Math.abs(d) >= TURN_MIN_DEG) turns.add(new Turn(last.atM, d));
                continue;
            }
            turns.add(new Turn(cum[i], d));
        }
    }

    float lengthM() { return cum[cum.length - 1]; }

    /** First sentence when the route starts. */
    String intro(float headingAng, long now) {
        String first = turns.isEmpty() ? "Go straight." : "";
        float d = (float) Math.toDegrees(IndoorMap.wrapRad(segAng(0) - headingAng));
        String face = Math.abs(d) < CUE_DEG ? "" : turnWords(d) + " first. ";
        lastCueAt = now;                                         // the facing hint was just given
        quietUntil = now + 3000;
        if (!turns.isEmpty() && turns.get(0).atM - progress <= ANNOUNCE_M) announced = true;
        return String.format(Locale.US, "Route to %s, %s. %s%s", placeName, metres(lengthM()), face,
                first.isEmpty() ? nextText() : first).trim();
    }

    /** The next instruction, for "repeat". */
    String nextText() {
        if (nextTurn < turns.size()) {
            Turn t = turns.get(nextTurn);
            return String.format(Locale.US, "In %s, %s.", metres(Math.max(0.5f, t.atM - progress)), turnPhrase(t.deg));
        }
        return String.format(Locale.US, "%s to %s.", capital(metres(Math.max(0.5f, lengthM() - progress))), placeName);
    }

    /** Call with every new position; returns what to say (maybe nothing). */
    List<String> update(float x, float z, float headingAng, long now) {
        List<String> say = new ArrayList<>();
        steerDeg = 0;
        if (arrived || needsReplan) return say;
        if (!Float.isNaN(lastX) && now > lastAt) {
            float v = (float) Math.hypot(x - lastX, z - lastZ) / ((now - lastAt) / 1000f);
            speed += 0.15f * (Math.min(1.5f, v) - speed);
        }
        lastX = x; lastZ = z; lastAt = now;
        float[] pr = project(x, z);
        float along = pr[0], off = pr[1];
        // never jump far ahead or back along the route (other branches can pass close by)
        if (along > progress - 1.0f && along < progress + 3.0f) progress = Math.max(progress, along);
        if (IndoorRouter.dist(new float[]{x, z}, pts.get(pts.size() - 1)) < ARRIVE_M
                || progress > lengthM() - 0.3f && off < ARRIVE_M) {
            arrived = true;
            say.add("You have arrived at " + placeName + ".");
            return say;
        }
        if (off > OFF_ROUTE_M) {
            if (offSince < 0) offSince = now;
            else if (now - offSince > OFF_ROUTE_MS) {
                needsReplan = true;
                say.add("Off the route. Finding the way again.");
                return say;
            }
        } else {
            offSince = -1;
        }
        while (nextTurn < turns.size() && progress > turns.get(nextTurn).atM + (turnedNow ? 0f : 0.5f)) {
            nextTurn++;
            announced = turnedNow = false;
        }
        if (nextTurn < turns.size()) {
            Turn t = turns.get(nextTurn);
            float to = t.atM - progress;
            float nowAt = TURN_NOW_M + Math.max(0.2f, speed) * SPEECH_S;
            if (!turnedNow && to <= nowAt && (now >= quietUntil || to <= TURN_NOW_M)) {
                turnedNow = announced = true;
                say.add(capital(turnPhrase(t.deg)) + " now.");
                quietUntil = now + 2500;
                return say;                          // no belt nudges until the turn has been made (steerDeg 0)
            }
            if (!announced && to <= ANNOUNCE_M && to > nowAt + 0.4f) {
                announced = true;
                say.add(String.format(Locale.US, "In %s, %s.", metres(to), turnPhrase(t.deg)));
                return say;
            }
        }
        // facing away from the way ahead: the belt nudges; speech for bigger errors
        target = pointAt(Math.min(lengthM(), progress + LOOK_AHEAD_M));
        float want = IndoorMap.ang(target[0] - x, target[1] - z);
        float d = (float) Math.toDegrees(IndoorMap.wrapRad(want - headingAng));
        if (IndoorRouter.dist(target, new float[]{x, z}) > 0.3f) steerDeg = d;
        if (now >= quietUntil && now - lastCueAt > CUE_GAP_MS && off < 0.8f * OFF_ROUTE_M) {   // far off: the re-plan speaks
            float limit = belt ? BELT_CUE_DEG : off > 0.4f ? CUE_OFF_DEG : CUE_DEG;
            if (Math.abs(d) > limit && IndoorRouter.dist(target, new float[]{x, z}) > 0.4f) {
                lastCueAt = now;
                say.add(turnWords(d) + ".");
            }
        }
        return say;
    }

    float[] project(float x, float z) {
        float best = Float.MAX_VALUE, bestAlong = 0;
        for (int i = 0; i + 1 < pts.size(); i++) {
            float[] a = pts.get(i), b = pts.get(i + 1);
            float dx = b[0] - a[0], dz = b[1] - a[1];
            float len2 = dx * dx + dz * dz;
            float t = len2 < 1e-9f ? 0 : Math.max(0, Math.min(1, ((x - a[0]) * dx + (z - a[1]) * dz) / len2));
            float px = a[0] + t * dx, pz = a[1] + t * dz;
            float d = (float) Math.hypot(x - px, z - pz);
            // prefer the stretch near the current progress when two are about as close
            float along = cum[i] + t * (cum[i + 1] - cum[i]);
            float score = d + (along < progress - 1f || along > progress + 3f ? 0.5f : 0f);
            if (score < best) { best = score; bestAlong = along; }
        }
        float[] p = pointAt(bestAlong);
        return new float[]{bestAlong, (float) Math.hypot(x - p[0], z - p[1])};
    }

    float[] pointAt(float along) {
        for (int i = 0; i + 1 < pts.size(); i++) {
            if (along <= cum[i + 1]) {
                float t = cum[i + 1] - cum[i] < 1e-6f ? 0 : (along - cum[i]) / (cum[i + 1] - cum[i]);
                float[] a = pts.get(i), b = pts.get(i + 1);
                return new float[]{a[0] + t * (b[0] - a[0]), a[1] + t * (b[1] - a[1])};
            }
        }
        return pts.get(pts.size() - 1);
    }

    private float segAng(int i) {
        float[] a = pts.get(i), b = pts.get(i + 1);
        return IndoorMap.ang(b[0] - a[0], b[1] - a[1]);
    }

    static String turnPhrase(float deg) {
        float a = Math.abs(deg);
        String side = deg > 0 ? "right" : "left";
        if (a > 150) return "turn around";
        if (a < 55) return "bear " + side;
        return "turn " + side;
    }

    static String turnWords(float deg) {
        float a = Math.abs(deg);
        String side = deg > 0 ? "right" : "left";
        if (a > 135) return "Turn around";
        if (a > 70) return "Turn " + side;
        return "Turn slightly " + side;
    }

    static String metres(float m) {
        if (m < 1.25f) return "1 metre";
        if (m < 10) {
            float r = Math.round(m * 2) / 2f;
            return (r == Math.floor(r) ? String.valueOf((int) r) : String.valueOf(r)) + " metres";
        }
        return Math.round(m) + " metres";
    }

    private static String capital(String s) { return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1); }
}
