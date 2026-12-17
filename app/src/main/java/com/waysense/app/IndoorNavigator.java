package com.waysense.app;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Indoor mode. A sighted helper records routes once ("start recording", walk, "this is the
 * kitchen", "stop recording"); afterwards "take me to the kitchen" guides along them.
 *
 * Positions come from ARCore's camera pose (world frame of this session). The saved map has its
 * own frame; printed markers on the walls (or "I am at the kitchen") tell us how the two line up
 * in a new session. Plain Java: storage goes through {@link Store}, speech through {@link Voice},
 * so the simulator can run it as is. All methods are synchronized (pose comes from the analysis
 * thread, markers from the GL thread, voice from the main thread).
 */
final class IndoorNavigator {

    interface Voice { void say(String text, boolean important); }

    interface Store {
        IndoorMap load();
        void save(IndoorMap map);
    }

    static final float POINT_STEP_M = 0.3f;
    static final float JUMP_M = 1.0f;            // pose moved this far between frames: tracking hiccup
    static final float RESNAP_M = 1.0f;
    static final float RESNAP_DEG = 20f;

    private final Voice voice;
    private final Store store;
    IndoorMap map;
    IndoorMap.Transform tf;                      // map -> world; null = we don't know where we are
    boolean recording;
    private List<float[]> curPath;
    private boolean havePose;
    private float wx, wz, wAng;                  // latest camera position / heading, world frame
    private long poseAt;
    IndoorGuide guide;
    private final List<float[]> trail = new ArrayList<>();   // where the user walked on this route: known free
    volatile boolean belt;                                    // haptic belt connected
    static final float STEER_DEG = 15f;
    private long lastLostWarn;
    private final long[] markerSeenAt = new long[16];

    IndoorNavigator(Voice voice, Store store) {
        this.voice = voice;
        this.store = store;
        IndoorMap m = store.load();
        map = m != null ? m : new IndoorMap();
    }

    // ---------------- sensors ----------------

    /** Every analysed frame. fwd is the horizontal forward direction of the camera. */
    synchronized void onPose(boolean tracking, float x, float z, float fwdX, float fwdZ, long now) {
        if (!tracking || fwdX * fwdX + fwdZ * fwdZ < 0.01f) {
            if (havePose && recording) curPath = null;          // start a new piece when tracking returns
            havePose = false;
            if (guide != null && now - lastLostWarn > 8000) {
                lastLostWarn = now;
                voice.say("Lost my position. Stand still and point the camera at the room.", true);
            }
            return;
        }
        float ang = IndoorMap.ang(fwdX, fwdZ);
        if (havePose && Math.hypot(x - wx, z - wz) > JUMP_M && now - poseAt < 1000) {
            if (recording) curPath = null;                       // don't join across a jump
        }
        havePose = true;
        wx = x; wz = z; wAng = ang; poseAt = now;
        if (tf == null) return;
        float[] mp = tf.toMap(x, z);
        float mAng = tf.angToMap(ang);
        if (recording) addPoint(mp);
        if (guide != null) {
            if (trail.isEmpty() || IndoorRouter.dist(trail.get(trail.size() - 1), mp) >= POINT_STEP_M) trail.add(mp.clone());
            guide.belt = belt;
            for (String s : guide.update(mp[0], mp[1], mAng, now)) {
                voice.say(s, s.endsWith("now.") || s.startsWith("You have arrived"));
            }
            if (guide.arrived) guide = null;
            else if (guide.needsReplan) replan(now);
        }
    }

    /**
     * A printed marker in view. (cx, cz): its centre, world frame. facingAng: the horizontal
     * direction its face points (into the room), atan2 form.
     */
    synchronized void onMarker(int id, float cx, float cz, float facingAng, long now) {
        if (id < 0 || id >= markerSeenAt.length) return;
        boolean fresh = now - markerSeenAt[id] > 10_000;
        markerSeenAt[id] = now;
        IndoorMap.Marker m = map.marker(id);
        if (m != null) {
            IndoorMap.Transform est = IndoorMap.Transform.fromPair(m.x, m.z, m.ang, cx, cz, facingAng);
            if (tf == null) {
                tf = est;
                voice.say("Found marker " + (id + 1) + ". I know where we are.", false);
            } else {
                float[] a = tf.toWorld(m.x, m.z);
                float dPos = (float) Math.hypot(a[0] - cx, a[1] - cz);
                float dAng = (float) Math.toDegrees(Math.abs(IndoorMap.wrapRad(est.theta - tf.theta)));
                if (dPos > RESNAP_M || dAng > RESNAP_DEG) tf = est;
                else tf.blend(est, 0.3f);
            }
            return;
        }
        if (tf == null && map.isEmpty() && map.markers.isEmpty()) tf = IndoorMap.Transform.identity();
        if (tf == null) return;                                  // unknown marker, unknown position: ignore
        float[] mp = tf.toMap(cx, cz);
        map.putMarker(id, mp[0], mp[1], tf.angToMap(facingAng));
        store.save(map);
        if (fresh) voice.say("Marker " + (id + 1) + " saved.", false);
    }

    private void addPoint(float[] mp) {
        if (curPath == null) {
            curPath = new ArrayList<>();
            map.paths.add(curPath);
        }
        if (curPath.isEmpty() || IndoorRouter.dist(curPath.get(curPath.size() - 1), mp) >= POINT_STEP_M) {
            curPath.add(new float[]{mp[0], mp[1]});
        }
    }

    // ---------------- voice ----------------

    /** Handles an Indoor-mode phrase; false if it isn't one. */
    synchronized boolean command(String raw, long now) {
        String text = raw.trim();
        String lower = text.toLowerCase(Locale.ROOT).replaceAll("[.!?]+$", "").trim();
        if (lower.matches("(start|begin) (recording|mapping|a route|route)|record( a)?( route)?|map this|new route")) {
            startRecording();
            return true;
        }
        if (lower.matches("(stop|finish|end|save) (recording|mapping|the route|route)|done recording|done")) {
            stopRecording();
            return true;
        }
        String name = after(lower, text, "this is the ", "this is ", "here is the ", "save place ", "save ",
                "add place ", "mark this as ", "mark ", "call this ", "name this ");
        if (name != null && !name.isEmpty()) { savePlace(name); return true; }
        name = after(lower, text, "take me to the ", "take me to ", "navigate to ", "go to the ", "go to ",
                "guide me to ", "directions to ", "how do i get to ", "where is the ", "where is ");
        if (name != null && !name.isEmpty()) { navigateTo(name, now); return true; }
        name = after(lower, text, "i am at the ", "i am at ", "i'm at the ", "i'm at ", "i am in the ",
                "i am in ", "i'm in the ", "i'm in ", "i am near the ", "i'm near the ");
        if (name != null && !name.isEmpty()) { iAmAt(name); return true; }
        if (lower.matches("where am i( now)?")) { whereAmI(); return true; }
        if (lower.matches("(list|what|which|read|tell me)( the| all| saved)* places.*|what places.*|places")) {
            voice.say(map.places.isEmpty() ? "No places saved yet." : "Saved places: " + map.placeList() + ".", true);
            return true;
        }
        name = after(lower, text, "delete ", "remove ", "forget ");
        if (name != null && !name.isEmpty()) {
            if (map.removePlace(name)) { store.save(map); voice.say("Deleted " + IndoorMap.cleanName(name) + ".", true); }
            else voice.say("There is no place called " + IndoorMap.cleanName(name) + ".", true);
            return true;
        }
        if (lower.equals("stop") || lower.startsWith("cancel")) {
            if (recording) stopRecording();
            else if (guide != null) { guide = null; voice.say("Route cancelled.", true); }
            else voice.say("Nothing to stop.", true);
            return true;
        }
        if (lower.startsWith("repeat") || lower.equals("next") || lower.equals("status")) {
            voice.say(status(), true);
            return true;
        }
        return false;
    }

    synchronized boolean knowsPlace(String spoken) {
        String n = stripTo(spoken);
        return map.findPlace(n) != null;
    }

    /** Hold volume up. */
    synchronized String status() {
        if (guide != null) return guide.nextText();
        if (recording) {
            return String.format(Locale.US, "Recording. %d places saved. Say this is the, and a name, or stop recording.", map.places.size());
        }
        if (map.isEmpty()) return "No indoor map yet. Hold volume down and say start recording, then walk the route.";
        if (tf == null) return "I don't know where we are. Point the camera at a marker, or say I am at, and a place.";
        if (!havePose) return "The camera is still finding its position.";
        float[] mp = tf.toMap(wx, wz);
        IndoorMap.Place p = map.nearestPlace(mp[0], mp[1]);
        String near = p == null ? "" : " Nearest place: " + p.name + ", " + IndoorGuide.metres((float) Math.hypot(p.x - mp[0], p.z - mp[1])) + ".";
        return "Ready. Say take me to, and a place." + near;
    }

    private void startRecording() {
        if (recording) { voice.say("Already recording.", true); return; }
        if (tf == null) {
            if (map.isEmpty() && map.markers.isEmpty()) tf = IndoorMap.Transform.identity();
            else {
                voice.say("First I need to know where we are. Point the camera at a marker, or say I am at, and a place.", true);
                return;
            }
        }
        guide = null;
        recording = true;
        curPath = null;
        if (havePose) addPoint(tf.toMap(wx, wz));
        voice.say("Recording. Walk the route at a normal pace. At each place, say this is the, and its name. Say stop recording at the end.", true);
    }

    private void stopRecording() {
        if (!recording) { voice.say("Not recording.", true); return; }
        recording = false;
        if (havePose && tf != null) addPoint(tf.toMap(wx, wz));
        curPath = null;
        map.paths.removeIf(p -> p.size() < 2);
        store.save(map);
        voice.say("Route saved. " + (map.places.isEmpty() ? "No places yet." : "Places: " + map.placeList() + "."), true);
    }

    private void savePlace(String spoken) {
        String name = IndoorMap.cleanName(spoken);
        if (tf == null) {
            if (map.isEmpty() && map.markers.isEmpty()) tf = IndoorMap.Transform.identity();
            else { voice.say("I don't know where we are yet, so I can't save " + name + ". Point the camera at a marker first.", true); return; }
        }
        if (!havePose) { voice.say("The camera is still finding its position. Try again in a moment.", true); return; }
        float[] mp = tf.toMap(wx, wz);
        if (recording) addPoint(mp);
        map.putPlace(name, mp[0], mp[1], tf.angToMap(wAng));
        store.save(map);
        voice.say(recording ? "Saved " + name + "." : "Saved " + name + ". Record a route through here so I can take you to it.", true);
    }

    private void navigateTo(String spoken, long now) {
        String name = stripTo(spoken);
        IndoorMap.Place p = map.findPlace(name);
        if (p == null) {
            voice.say(map.places.isEmpty() ? "No places are saved yet." : "I don't know " + IndoorMap.cleanName(name) + ". Saved places: " + map.placeList() + ".", true);
            return;
        }
        if (recording) stopRecording();
        if (tf == null) { voice.say("I don't know where we are yet. Point the camera at a marker, or say I am at, and a place.", true); return; }
        if (!havePose) { voice.say("The camera is still finding its position. Try again in a moment.", true); return; }
        float[] mp = tf.toMap(wx, wz);
        if (Math.hypot(p.x - mp[0], p.z - mp[1]) < IndoorGuide.ARRIVE_M) { voice.say("You are already at " + p.name + ".", true); return; }
        String[] why = new String[1];
        IndoorRouter.Route r = IndoorRouter.plan(map, mp[0], mp[1], p, why);
        if (r == null) { voice.say(why[0], true); return; }
        guide = new IndoorGuide(r, p.name);
        trail.clear();
        trail.add(mp.clone());
        voice.say(guide.intro(tf.angToMap(wAng), now), true);
    }

    private void replan(long now) {
        IndoorGuide old = guide;
        IndoorMap.Place p = map.findPlace(old.placeName);
        float[] mp = tf.toMap(wx, wz);
        String[] why = new String[1];
        IndoorRouter.Route r = null;
        if (p != null) {
            // the way back is along the user's own trail (walls aren't on the map, so no shortcuts)
            List<float[]> back = new ArrayList<>(trail);
            back.add(mp.clone());
            map.paths.add(back);
            r = IndoorRouter.plan(map, mp[0], mp[1], p, why, IndoorRouter.REJOIN_M);
            map.paths.remove(map.paths.size() - 1);
        }
        if (r == null) {
            guide = null;
            voice.say((why[0] == null ? "Lost the route." : why[0]) + " Go back the way you came, or ask for help.", true);
            return;
        }
        guide = new IndoorGuide(r, p.name);
        voice.say(guide.intro(tf.angToMap(wAng), now), true);
    }

    private void iAmAt(String spoken) {
        IndoorMap.Place p = map.findPlace(spoken);
        if (p == null) { voice.say("I don't know " + IndoorMap.cleanName(spoken) + ". Saved places: " + map.placeList() + ".", true); return; }
        if (!havePose) { voice.say("The camera is still finding its position. Try again in a moment.", true); return; }
        tf = IndoorMap.Transform.fromPair(p.x, p.z, p.ang, wx, wz, wAng);
        voice.say("OK, you are at " + p.name + ". This works best facing the way you faced when it was saved.", true);
    }

    private void whereAmI() {
        if (tf == null || !havePose) { voice.say(status(), true); return; }
        float[] mp = tf.toMap(wx, wz);
        IndoorMap.Place p = map.nearestPlace(mp[0], mp[1]);
        if (p == null) { voice.say("No places saved yet.", true); return; }
        float d = (float) Math.hypot(p.x - mp[0], p.z - mp[1]);
        voice.say(d < 1.0f ? "You are at " + p.name + "." : "Nearest place is " + p.name + ", about " + IndoorGuide.metres(d) + " away.", true);
    }

    synchronized void clear() {
        map = new IndoorMap();
        tf = null;
        guide = null;
        recording = false;
        curPath = null;
        store.save(map);
    }

    synchronized void cancelGuide() { guide = null; }

    /** Direction (world, unit) from the user to the route point ahead, for the obstacle planner; null if not guiding. */
    synchronized float[] goalDir() {
        if (guide == null || guide.target == null || tf == null || !havePose) return null;
        float[] w = tf.toWorld(guide.target[0], guide.target[1]);
        float dx = w[0] - wx, dz = w[1] - wz, n = (float) Math.hypot(dx, dz);
        return n < 0.3f ? null : new float[]{dx / n, dz / n};
    }

    /** Belt nudge for the route: -1 turn left, +1 turn right, 0 on course / not guiding. */
    synchronized int steer() {
        if (guide == null || Math.abs(guide.steerDeg) < STEER_DEG) return 0;
        return guide.steerDeg > 0 ? 1 : -1;
    }

    /** Leaving Indoor mode: save any recording, drop the route. */
    synchronized void leave() {
        guide = null;
        if (recording) {
            recording = false;
            curPath = null;
            map.paths.removeIf(p -> p.size() < 2);
            store.save(map);
            voice.say("Indoor recording saved.", false);
        }
    }

    synchronized boolean isGuiding() { return guide != null; }

    synchronized String summary() {
        int pts = 0;
        for (List<float[]> p : map.paths) pts += p.size();
        float len = pts * POINT_STEP_M;
        return String.format(Locale.US, "%d places (%s), about %.0f m of routes, %d markers. %s",
                map.places.size(), map.places.isEmpty() ? "none" : map.placeList(), len, map.markers.size(),
                tf == null ? "Position not known yet." : "Position known.");
    }

    private static String stripTo(String s) {
        return s.replaceAll("(?i)^(the|my|our) ", "").trim();
    }

    private static String after(String lower, String original, String... prefixes) {
        for (String p : prefixes) {
            if (lower.startsWith(p)) return original.substring(Math.min(original.length(), p.length())).replaceAll("[.!?]+$", "").trim();
        }
        return null;
    }
}
