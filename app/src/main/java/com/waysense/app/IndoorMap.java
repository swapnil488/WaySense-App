package com.waysense.app;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The recorded indoor map: named places and walked paths, in one fixed "map" frame on the floor
 * (x right, z back, metres, like ARCore's world but pinned down). Printed markers on the walls
 * have known poses in this frame, so a later session can find where the map is.
 * Plain Java (no Android) so the virtual-room simulator can test it.
 */
final class IndoorMap {

    static final class Place {
        String name;
        float x, z;
        float ang;          // facing direction when saved (atan2(hz, hx)), for "I am at ..."
        Place(String name, float x, float z, float ang) { this.name = name; this.x = x; this.z = z; this.ang = ang; }
    }

    static final class Marker {
        int id;
        float x, z, ang;    // centre and facing (into the room), map frame
        Marker(int id, float x, float z, float ang) { this.id = id; this.x = x; this.z = z; this.ang = ang; }
    }

    /** 2D rigid transform map -> world: world = R(theta) * map + t. */
    static final class Transform {
        float theta, tx, tz;
        Transform(float theta, float tx, float tz) { this.theta = theta; this.tx = tx; this.tz = tz; }

        static Transform identity() { return new Transform(0, 0, 0); }

        /** From one point seen both in the map and in the world, with its facing direction. */
        static Transform fromPair(float mx, float mz, float mAng, float wx, float wz, float wAng) {
            float th = wrapRad(wAng - mAng);
            float c = (float) Math.cos(th), s = (float) Math.sin(th);
            return new Transform(th, wx - (c * mx - s * mz), wz - (s * mx + c * mz));
        }

        float[] toWorld(float mx, float mz) {
            float c = (float) Math.cos(theta), s = (float) Math.sin(theta);
            return new float[]{c * mx - s * mz + tx, s * mx + c * mz + tz};
        }

        float[] toMap(float wx, float wz) {
            float c = (float) Math.cos(theta), s = (float) Math.sin(theta);
            float dx = wx - tx, dz = wz - tz;
            return new float[]{c * dx + s * dz, -s * dx + c * dz};
        }

        float angToMap(float wAng) { return wrapRad(wAng - theta); }

        float angToWorld(float mAng) { return wrapRad(mAng + theta); }

        /** Blend towards another estimate (a marker seen again). */
        void blend(Transform o, float a) {
            theta = wrapRad(theta + a * wrapRad(o.theta - theta));
            tx += a * (o.tx - tx);
            tz += a * (o.tz - tz);
        }
    }

    String name = "Main floor";                                // one map per floor
    final List<Place> places = new ArrayList<>();
    final List<List<float[]>> paths = new ArrayList<>();      // each point {x, z}
    final List<Marker> markers = new ArrayList<>();

    boolean isEmpty() { return places.isEmpty() && paths.isEmpty(); }

    Marker marker(int id) {
        for (Marker m : markers) if (m.id == id) return m;
        return null;
    }

    void putMarker(int id, float x, float z, float ang) {
        Marker m = marker(id);
        if (m == null) markers.add(new Marker(id, x, z, ang));
        else { m.x = 0.7f * m.x + 0.3f * x; m.z = 0.7f * m.z + 0.3f * z; m.ang = wrapRad(m.ang + 0.3f * wrapRad(ang - m.ang)); }
    }

    /** Adds or moves a place. */
    void putPlace(String name, float x, float z, float ang) {
        Place p = findPlace(name);
        if (p != null && normalize(p.name).equals(normalize(name))) { p.x = x; p.z = z; p.ang = ang; return; }
        places.add(new Place(cleanName(name), x, z, ang));
    }

    boolean removePlace(String name) {
        Place p = findPlace(name);
        return p != null && places.remove(p);
    }

    /** Best match for a spoken name ("the kitchen", "kichen"), or null. */
    Place findPlace(String spoken) {
        String q = normalize(spoken);
        if (q.isEmpty()) return null;
        Place best = null;
        int bestScore = Integer.MAX_VALUE;
        String qDigits = q.replaceAll("[^0-9]+", " ").trim();
        for (Place p : places) {
            String n = normalize(p.name);
            // "room 215" must never match "room 115": numbers have to be exactly the same
            if (!qDigits.equals(n.replaceAll("[^0-9]+", " ").trim())) continue;
            int score;
            if (n.equals(q)) score = 0;
            else if (n.contains(q) || q.contains(n)) score = 1;
            else {
                int d = levenshtein(n, q);
                score = d <= Math.max(1, n.length() / 4) ? 2 + d : Integer.MAX_VALUE;
            }
            if (score < bestScore) { bestScore = score; best = p; }
        }
        return best;
    }

    Place nearestPlace(float x, float z) {
        Place best = null;
        float bd = Float.MAX_VALUE;
        for (Place p : places) {
            float d = (float) Math.hypot(p.x - x, p.z - z);
            if (d < bd) { bd = d; best = p; }
        }
        return best;
    }

    String placeList() {
        if (places.isEmpty()) return "No places saved yet.";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < places.size(); i++) {
            if (i > 0) b.append(i == places.size() - 1 ? " and " : ", ");
            b.append(places.get(i).name);
        }
        return b.toString();
    }

    static String normalize(String s) {
        String t = s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9 ]", " ").trim();
        t = t.replaceAll("^(the|my|our|a) ", "");
        return t.replaceAll("\\s+", " ").trim();
    }

    static String cleanName(String s) {
        String t = s.trim().replaceAll("[.!?]+$", "");
        t = t.replaceAll("(?i)^(the|my|our|a) ", "");
        return t.isEmpty() ? s.trim() : t;
    }

    static int levenshtein(String a, String b) {
        int[] prev = new int[b.length() + 1], cur = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) prev[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            cur[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int c = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                cur[j] = Math.min(Math.min(cur[j - 1] + 1, prev[j] + 1), prev[j - 1] + c);
            }
            int[] t = prev; prev = cur; cur = t;
        }
        return prev[b.length()];
    }

    static float wrapRad(float a) {
        while (a > Math.PI) a -= 2 * Math.PI;
        while (a < -Math.PI) a += 2 * Math.PI;
        return a;
    }

    /** Facing angle (atan2(hz, hx)) of a horizontal heading vector. */
    static float ang(float hx, float hz) { return (float) Math.atan2(hz, hx); }
}
