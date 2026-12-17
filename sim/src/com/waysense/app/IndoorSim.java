package com.waysense.app;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/**
 * Indoor mode in a virtual flat. A sighted helper records routes once (poses only, with ARCore
 * drift); then a blind user, who only hears the app, is guided to rooms: in the same session,
 * in a new session found by a wall marker, by "I am at ...", with furniture moved after
 * recording, starting the wrong way round, and with strong veering. The obstacle pipeline runs
 * on rendered depth as in the other tests, and the user reacts to it too.
 *
 *   java -cp build/sim-classes com.waysense.app.IndoorSim [seeds]
 */
public final class IndoorSim {

    // ---------------------------------------------------------------- the flat

    /** Entrance at (0,0) facing -z. Living room, kitchen (east), bathroom (south of kitchen), bedroom (south). */
    static VirtualRoom flat(boolean movedChair) {
        VirtualRoom r = new VirtualRoom(movedChair ? "flat, chair moved" : "flat").floor(-3, 3, 11, -11, 0f, false);
        float H = 2.6f;
        r.wall("west wall", -1.2f, 1.2f, -1.2f, -9.5f, H)
         .wall("north wall", -1.2f, 1.2f, 9.5f, 1.2f, H)
         .wall("east wall", 9.5f, 1.2f, 9.5f, -9.5f, H)
         .wall("south wall", -1.2f, -9.5f, 9.5f, -9.5f, H);
        // living | kitchen: wall x = 5 with a 0.9 m door at z -1.0 .. -1.9
        r.wall("kitchen wall", 5f, 1.2f, 5f, -1.0f, H).wall("kitchen wall", 5f, -1.9f, 5f, -5f, H);
        // living | bedroom: wall z = -5 with a door at x 1.0 .. 1.9
        r.wall("bedroom wall", -1.2f, -5f, 1.0f, -5f, H).wall("bedroom wall", 1.9f, -5f, 5f, -5f, H);
        // kitchen | bathroom: wall z = -5 with a door at x 6.2 .. 7.0
        r.wall("bathroom wall", 5f, -5f, 6.2f, -5f, H).wall("bathroom wall", 7.0f, -5f, 9.5f, -5f, H);
        // bedroom | bathroom
        r.wall("bathroom side wall", 5f, -5f, 5f, -9.5f, H);
        // furniture
        r.box("sofa", -1.15f, 0, -3.4f, -0.4f, 0.85f, -1.2f);
        Scenarios.table(r, "coffee table", 0.7f, -2.0f, 1.7f, -2.7f, 0.45f);
        r.box("TV unit", 3.0f, 0, -4.95f, 4.9f, 0.6f, -4.5f);
        Scenarios.table(r, "dining table", 7.2f, -0.4f, 8.6f, -1.6f, 0.75f);
        r.box("kitchen counter", 8.9f, 0, -4.9f, 9.45f, 0.9f, 1.1f);
        r.box("bed", -1.15f, 0, -9.45f, 0.9f, 0.55f, -7.4f);
        r.box("wardrobe", 3.4f, 0, -9.45f, 4.95f, 2.0f, -8.8f);
        r.box("washbasin", 8.9f, 0.0f, -7.0f, 9.45f, 0.85f, -6.4f);
        if (movedChair) Scenarios.chair(r, 2.6f, -1.15f);          // left in the kitchen route after recording
        return r;
    }

    /** Wall markers: centre (x, z), height, facing direction (unit, into the room). */
    static final float[][] MARKERS = {
            {-1.145f, -0.4f, 0.75f, 1f, 0f},      // 1: west wall beside the entrance, facing east
            {4.945f, -0.4f, 0.75f, -1f, 0f},      // 2: living side of the kitchen wall, near the door
            {2.5f, -4.945f, 0.75f, 0f, 1f},       // 3: bedroom wall, east of the bedroom door, facing north
    };

    // ---------------------------------------------------------------- ARCore-like pose

    /** Reported pose = session transform * drift * true pose. */
    static final class Tracker {
        final float phi, ox, oz;               // where this session's world is
        float dTheta, dX, dZ;                  // drift so far
        float lastX = Float.NaN, lastZ;
        final Random rnd;
        Tracker(long seed, boolean newSession) {
            rnd = new Random(seed);
            phi = newSession ? (float) (rnd.nextFloat() * 2 * Math.PI - Math.PI) : 0f;
            ox = newSession ? rnd.nextFloat() * 6 - 3 : 0f;
            oz = newSession ? rnd.nextFloat() * 6 - 3 : 0f;
        }
        void walked(float x, float z) {
            if (!Float.isNaN(lastX)) {
                float d = (float) Math.hypot(x - lastX, z - lastZ);
                dTheta += (float) Math.toRadians(0.4) * d * (float) rnd.nextGaussian();   // ~0.4 deg per metre
                dX += 0.01f * d * (float) rnd.nextGaussian();                              // ~1 cm per metre
                dZ += 0.01f * d * (float) rnd.nextGaussian();
            }
            lastX = x; lastZ = z;
        }
        float[] pos(float x, float z) {
            float c = (float) Math.cos(dTheta), s = (float) Math.sin(dTheta);
            float x1 = c * x - s * z + dX, z1 = s * x + c * z + dZ;
            float C = (float) Math.cos(phi), S = (float) Math.sin(phi);
            return new float[]{C * x1 - S * z1 + ox, S * x1 + C * z1 + oz};
        }
        float[] dir(float hx, float hz) {
            float a = dTheta + phi;
            float c = (float) Math.cos(a), s = (float) Math.sin(a);
            return new float[]{c * hx - s * hz, s * hx + c * hz};
        }
    }

    // ---------------------------------------------------------------- run plumbing

    static final class Said { final float t; final String text; Said(float t, String text) { this.t = t; this.text = text; } }

    static final class MemStore implements IndoorNavigator.Store {
        List<IndoorMap> saved;
        public List<IndoorMap> load() { return saved; }
        public void save(List<IndoorMap> floors) { saved = new ArrayList<>(floors); }
    }

    static final List<Said> heard = new ArrayList<>();
    static float simT;

    static IndoorNavigator navigator(MemStore store) {
        return new IndoorNavigator((text, important) -> heard.add(new Said(simT, text)), store);
    }

    static void pose(IndoorNavigator nav, Tracker tr, float x, float z, float yawDeg, long now) {
        tr.walked(x, z);
        float[] p = tr.pos(x, z);
        double y = Math.toRadians(yawDeg);
        float[] h = tr.dir((float) Math.sin(y), (float) -Math.cos(y));
        nav.onPose(true, p[0], p[1], h[0], h[1], now);
    }

    /** Markers the camera can see now (close, in view, facing us, not hidden). */
    static void markers(IndoorNavigator nav, Tracker tr, VirtualRoom room, float x, float camY, float z, float yawDeg,
                        float pitchDeg, float t, long now, Random rnd) {
        for (int i = 0; i < MARKERS.length; i++) {
            float[] m = MARKERS[i];
            float dx = m[0] - x, dz = m[1] - z, dy = m[2] - camY;
            float d = (float) Math.hypot(dx, dz);
            if (d > 1.6f || d < 0.3f) continue;                                    // 18 cm picture: detected up to ~1.5 m
            if (-(dx * m[3] + dz * m[4]) / d < 0.5f) continue;                       // seen from the front (within 60 deg)
            float bearing = Sim.wrap(Sim.headingTo(x, z, m[0], m[1]) - yawDeg);
            if (Math.abs(bearing) > 22f) continue;                                   // horizontal field of view
            float below = (float) Math.toDegrees(Math.atan2(-dy, d));
            if (below < pitchDeg - 28f || below > pitchDeg + 28f) continue;          // vertical field of view
            float dist3 = (float) Math.sqrt(d * d + dy * dy);
            float hit = room.cast(x, camY, z, dx / dist3, dy / dist3, dz / dist3, t, false, new float[1], new VirtualRoom.Shape[1]);
            if (hit < dist3 - 0.08f) continue;
            float[] p = tr.pos(m[0] + 0.03f * (float) rnd.nextGaussian(), m[1] + 0.03f * (float) rnd.nextGaussian());
            double na = Math.atan2(m[4], m[3]) + Math.toRadians(3 * rnd.nextGaussian());
            float[] n = tr.dir((float) Math.cos(na), (float) Math.sin(na));
            nav.onMarker(i, p[0], p[1], IndoorMap.ang(n[0], n[1]), now);
        }
    }

    // ---------------------------------------------------------------- recording (sighted helper)

    static IndoorMap record(long seed) {
        MemStore store = new MemStore();
        heard.clear();
        IndoorNavigator nav = navigator(store);
        Tracker tr = new Tracker(seed, false);
        VirtualRoom room = flat(false);
        Random rnd = new Random(seed);
        long[] now = {1_000_000L};
        // route 1: entrance -> kitchen -> bathroom
        helperWalk(nav, tr, room, rnd, now, new float[][]{{0, 0}, {0.2f, -1.45f}, {5.0f, -1.45f}, {6.6f, -1.45f}},
                new String[]{"this is the entrance", null, null, "this is the kitchen"}, true);
        helperWalk(nav, tr, room, rnd, now, new float[][]{{6.6f, -1.45f}, {6.6f, -4.2f}, {6.6f, -5.0f}, {6.6f, -6.8f}},
                new String[]{null, null, null, "this is the bathroom"}, false);
        nav.command("stop recording", now[0]);
        // route 2: entrance -> bedroom (helper walks back to the entrance first, not recording)
        helperWalk(nav, tr, room, rnd, now, new float[][]{{6.6f, -6.8f}, {6.6f, -4.5f}, {6.6f, -1.45f}, {0.2f, -1.45f}, {0, 0}, {0, -0.3f}},
                new String[6], false);
        nav.command("start recording", now[0]);
        helperWalk(nav, tr, room, rnd, now, new float[][]{{0, -0.3f}, {0, -3.8f}, {1.45f, -4.3f}, {1.45f, -5.6f}, {1.2f, -6.8f}},
                new String[]{null, null, null, null, "this is the bedroom"}, false);
        nav.command("stop recording", now[0]);
        // the helper also walks to each marker so it gets saved (they are on the routes, but face sideways)
        return store.saved.get(0);
    }

    static void helperWalk(IndoorNavigator nav, Tracker tr, VirtualRoom room, Random rnd, long[] now, float[][] pts,
                           String[] names, boolean startRecording) {
        if (startRecording) nav.command("start recording", now[0]);
        float x = pts[0][0], z = pts[0][1];
        float yaw = Sim.headingTo(x, z, pts[1][0], pts[1][1]);
        now[0] += 100;
        pose(nav, tr, x, z, yaw, now[0]);
        for (int i = 0; i < pts.length; i++) {
            float tx = pts[i][0], tz = pts[i][1];
            while (Math.hypot(tx - x, tz - z) > 0.05f) {
                float want = Sim.headingTo(x, z, tx, tz);
                yaw += Math.max(-9f, Math.min(9f, Sim.wrap(want - yaw)));
                float step = Math.min(0.09f, (float) Math.hypot(tx - x, tz - z));
                double yr = Math.toRadians(want);
                x += (float) Math.sin(yr) * step + 0.01f * (float) rnd.nextGaussian();
                z -= (float) Math.cos(yr) * step - 0.01f * (float) rnd.nextGaussian();
                now[0] += 100;
                pose(nav, tr, x, z, yaw, now[0]);
                markers(nav, tr, room, x, 1.3f, z, yaw, 40f, 0, now[0], rnd);
                // glance around at markers near the way (people point the phone at them while recording)
                for (int k = 0; k < MARKERS.length; k++) {
                    float[] m = MARKERS[k];
                    if (Math.hypot(m[0] - x, m[1] - z) < 1.3f && nav.map.marker(k) == null)
                        markers(nav, tr, room, x, 1.3f, z, Sim.headingTo(x, z, m[0], m[1]), 25f, 0, now[0], rnd);
                }
            }
            if (names[i] != null) {
                // face along the way in when naming the place (what "I am at" later expects)
                nav.command(names[i], now[0]);
            }
        }
    }

    // ---------------------------------------------------------------- guided walk (blind user)

    static final class Test {
        final String id, title, goal;
        float sx, sz, syaw;
        boolean newSession, movedChair, byPlace;
        String iAmAt;
        float veer = 1.0f;                     // deg/s of slow heading wander
        boolean belt = true;                   // haptic belt worn (route nudges)
        boolean cane = false;                  // long cane model (off: strict, any touch fails - see REPORT)
        float timeLimit = 90f;
        Test(String id, String title, String goal, float sx, float sz, float syaw) {
            this.id = id; this.title = title; this.goal = goal; this.sx = sx; this.sz = sz; this.syaw = syaw;
        }
    }

    static final class Outcome {
        boolean arrived, reachedTrue, collided; String hit; float time, err; int replans; int said; int caneTaps;
        String fail = "";
    }

    static float[] place(String name) {
        switch (name) {
            case "kitchen": return new float[]{6.6f, -1.45f};
            case "bathroom": return new float[]{6.6f, -6.8f};
            case "bedroom": return new float[]{1.2f, -6.8f};
            default: return new float[]{0, 0};
        }
    }

    /** When set, guide() writes a video record (depth frames, per-frame CSV, meta) into this folder. */
    static java.io.File recordDir;

    static Outcome guide(Test T, IndoorMap recorded, long seed, boolean verbose) {
        MemStore store = new MemStore();
        store.saved = new ArrayList<>(List.of(copy(recorded)));
        heard.clear();
        IndoorNavigator nav = navigator(store);
        nav.belt = T.belt;
        if (!T.newSession) nav.tf = IndoorMap.Transform.identity();    // app kept open since recording
        Tracker tr = new Tracker(seed * 7 + 3, T.newSession);
        VirtualRoom room = flat(T.movedChair);
        Random rnd = new Random(seed * 13 + 5);

        Clock.source = () -> Sim.fakeNow;
        DepthObstacleFinder finder = new DepthObstacleFinder();
        OccupancyMap omap = new OccupancyMap();
        PathPlanner planner = new PathPlanner();
        NavigationAdvisor advisor = new NavigationAdvisor();
        finder.setMap(omap);
        finder.resetFloor();
        finder.setFloorPrior(-Sim.CAM_H);
        VirtualRoom.Camera cam = new VirtualRoom.Camera(seed * 31 + T.id.hashCode(), Sim.NOISE);
        VirtualRoom.Belt belt = new VirtualRoom.Belt(seed * 17 + T.id.hashCode());
        FrameData fd = new FrameData();

        Outcome o = new Outcome();
        float x = T.sx, z = T.sz, yaw = T.syaw;
        java.io.PrintWriter csv = null, meta = null;
        if (recordDir != null) {
            new java.io.File(recordDir, "d").mkdirs();
            try {
                csv = new java.io.PrintWriter(new java.io.File(recordDir, "frames.csv"));
                csv.println("f,t,x,z,yaw,action,obstacle,nudge,localised,route");
                meta = new java.io.PrintWriter(new java.io.File(recordDir, "meta.txt"));
                for (VirtualRoom.Shape sh : room.shapes)
                    meta.printf(Locale.US, "SHAPE %s|%.3f|%.3f|%.2f|%.2f%n", sh.describe(0), sh.vx, sh.vz, sh.t0, sh.dur);
                for (IndoorMap.Place pl : recorded.places) meta.printf(Locale.US, "PLACE %s|%.2f|%.2f%n", pl.name, pl.x, pl.z);
                for (List<float[]> pa : recorded.paths) {
                    StringBuilder b = new StringBuilder("PATH");
                    for (float[] v : pa) b.append(String.format(Locale.US, " %.2f %.2f", v[0], v[1]));
                    meta.println(b);
                }
                for (int k = 0; k < MARKERS.length; k++)
                    meta.printf(Locale.US, "MARKER %d %.2f %.2f %.2f %.2f%n", k + 1, MARKERS[k][0], MARKERS[k][1], MARKERS[k][3], MARKERS[k][4]);
                float[] gp = place(T.goal);
                meta.printf(Locale.US, "GOAL %s|%.2f|%.2f%n", T.goal, gp[0], gp[1]);
                meta.printf(Locale.US, "START %.2f %.2f %.1f%n", x, z, yaw);
            } catch (java.io.IOException e) { throw new RuntimeException(e); }
        }
        Object lastGuide = null;
        int routeNo = 0;
        float veerBias = (rnd.nextBoolean() ? 1 : -1) * T.veer * (0.5f + rnd.nextFloat());
        boolean asked = false;
        float askAt = -1;
        int heardIdx = 0;
        List<Said> pending = new ArrayList<>();
        float turnLeft = 0;                      // degrees still to turn (sign = direction)
        float intended = yaw;                    // the heading the user believes they should keep
        boolean waiting = true;                  // stands still until the route is announced
        NavigationAdvisor.Advice last = null;
        NavigationAdvisor.Action prevAct = NavigationAdvisor.Action.CLEAR;
        float stoppedFor = 0, sideStepped = 0, avoidTarget = Float.NaN, avoidAt = -1;
        int beltFwd = -1; boolean beltDrop = false;
        float dt = 1f / Sim.FPS;
        float lastNudge = -10, nudgeDue = -1; int nudgeDir = 0;
        float urgentFor = 0;
        float caneStep = 0;                      // metres still to side-step round what the cane found (+ right)

        for (int f = 0; ; f++) {
            float t = f * dt;
            simT = t;
            Sim.fakeNow = 1_000_000L + Math.round(t * 1000);
            long now = Sim.fakeNow;
            if (t > T.timeLimit) { o.fail = "time out"; break; }

            // ---- what the user hears (after the sentence has been spoken: ~0.9 s) ----
            while (heardIdx < heard.size()) pending.add(heard.get(heardIdx++));
            for (int i = 0; i < pending.size(); i++) {
                Said s = pending.get(i);
                if (t < s.t + 0.9f) continue;
                pending.remove(i--);
                String l = s.text.toLowerCase(Locale.ROOT);
                if (verbose) System.out.printf(Locale.US, "    %5.1fs (%.1f,%.1f) heard@%.1f yaw %.0f int %.0f \"%s\"%n", s.t, x, z, t, yaw, intended, s.text);
                o.said++;
                if (l.startsWith("you have arrived")) { o.arrived = true; }
                else if (l.startsWith("off the route")) { waiting = true; o.replans++; }
                else if (l.startsWith("route to")) {
                    waiting = false;
                    if (l.contains("turn around first")) { turnLeft = 180; intended = yaw + 180; }
                    else if (l.contains("turn slightly left first")) { turnLeft = -25; intended = yaw - 25; }
                    else if (l.contains("turn slightly right first")) { turnLeft = 25; intended = yaw + 25; }
                    else if (l.contains("turn left first")) { turnLeft = -75; intended = yaw - 75; }
                    else if (l.contains("turn right first")) { turnLeft = 75; intended = yaw + 75; }
                }
                else if (l.startsWith("in ")) { /* heads-up only */ }
                else if (l.endsWith("now.")) {
                    if (l.contains("turn around")) { turnLeft = 180; intended = yaw + 180; }
                    else if (l.contains("bear left")) { turnLeft = -45; intended = yaw - 45; }
                    else if (l.contains("bear right")) { turnLeft = 45; intended = yaw + 45; }
                    else if (l.contains("left")) { turnLeft = -90; intended = yaw - 90; }
                    else if (l.contains("right")) { turnLeft = 90; intended = yaw + 90; }
                }
                else if (l.startsWith("turn around")) { turnLeft = 180; intended = yaw + 180; }
                else if (l.startsWith("turn slightly left")) { turnLeft = -25; intended = yaw - 25; }
                else if (l.startsWith("turn slightly right")) { turnLeft = 25; intended = yaw + 25; }
                else if (l.startsWith("turn left")) { turnLeft = -75; intended = yaw - 75; }
                else if (l.startsWith("turn right")) { turnLeft = 75; intended = yaw + 75; }
            }
            if (o.arrived) break;

            // ---- ask for the route once the app knows where we are ----
            if (!asked && f > 5) {
                if (T.iAmAt != null && askAt < 0) { nav.command("I am at the " + T.iAmAt, now); askAt = t; }
                if (nav.tf != null && (askAt < 0 || t - askAt > 1.2f)) {
                    nav.command("take me to the " + T.goal, now);
                    asked = true;
                } else if (t > 8 && nav.tf == null) { o.fail = "never localised"; break; }
            }

            if (nudgeDue >= 0 && t >= nudgeDue) {
                intended += 15f * nudgeDir;
                nudgeDue = -1;
            }
            // ---- move ----
            if (f > 0) {
                float speed = 0, turn = 0, side = 0;
                NavigationAdvisor.Action a = last == null ? NavigationAdvisor.Action.CLEAR : last.action;
                if (waiting) {
                    speed = 0;
                } else if (Math.abs(turnLeft) > 0.5f && Math.abs(turnLeft) > 40) {           // big turn: on the spot
                    turn = Math.signum(turnLeft) * Math.min(Math.abs(turnLeft), 90f * dt);
                    turnLeft -= turn;
                } else if (a == NavigationAdvisor.Action.STOP) {
                    stoppedFor += dt;
                    if (stoppedFor > 1.0f) turn = (stoppedFor > 4f ? -1 : 1) * 45f * dt;     // feel for a way
                    avoidTarget = Float.NaN;
                } else if ((a == NavigationAdvisor.Action.GO_LEFT || a == NavigationAdvisor.Action.GO_RIGHT) && !last.gentle) {
                    stoppedFor = 0;
                    float dir = a == NavigationAdvisor.Action.GO_LEFT ? -1 : 1;
                    if (last.urgent) {
                        if (a != prevAct) { sideStepped = 0; urgentFor = 0; }
                        urgentFor += dt;
                        if (sideStepped < 0.3f) { side = dir * 0.3f; sideStepped += 0.3f * dt; }
                        else if (urgentFor > 2.0f) { turn = dir * 20f * dt; speed = 0.15f; }   // still told: edge that way
                    } else {
                        if (Float.isNaN(avoidTarget) || a != prevAct) { avoidTarget = yaw + dir * 45f; avoidAt = -1; }
                        float rem = Sim.wrap(avoidTarget - yaw);
                        if (Math.abs(rem) > 1f) { turn = Math.signum(rem) * Math.min(Math.abs(rem), 60f * dt); speed = 0.3f; }
                        else {
                            speed = 0.55f;
                            if (avoidAt < 0) avoidAt = t;
                            else if (t - avoidAt > 1.5f) { avoidTarget = yaw + dir * 30f; avoidAt = -1; }
                        }
                    }
                } else {
                    stoppedFor = 0;
                    avoidTarget = Float.NaN;
                    speed = a == NavigationAdvisor.Action.CAUTION ? 0.45f : 0.7f;
                    if (last != null && last.gentle) intended += (a == NavigationAdvisor.Action.GO_LEFT ? -12f : 12f) * dt;
                    turnLeft = 0;
                    // back onto the heading they mean to keep (after a dodge, or a small turn cue)
                    float back = Sim.wrap(intended - yaw);
                    turn += Math.max(-30f * dt, Math.min(30f * dt, back));
                    float v = veerBias * dt + 1.5f * (float) Math.sqrt(dt) * (float) rnd.nextGaussian();
                    turn += v;
                    intended += v;                                                            // veering feels like straight
                }
                prevAct = a;
                if (T.cane && caneStep != 0) {                                               // stepping round it
                    float k = Math.signum(caneStep) * Math.min(Math.abs(caneStep), 0.3f * dt);
                    side = k / dt; caneStep -= k; speed = 0; turn = 0;
                    if (Math.abs(caneStep) < 0.005f) caneStep = 0;
                } else if (T.cane && speed > 0 && caneHits(room, x, z, yaw, t, 0f)) {
                    o.caneTaps++;                                                           // tap: sweep, step to the open side
                    double yr0 = Math.toRadians(yaw);
                    float rx0 = (float) Math.cos(yr0), rz0 = (float) Math.sin(yr0);
                    boolean l = !caneHits(room, x - rx0 * 0.35f, z - rz0 * 0.35f, yaw, t, 0f)
                            && room.touching(x - rx0 * 0.35f, z - rz0 * 0.35f, Sim.BODY_R, t) == null;
                    boolean r = !caneHits(room, x + rx0 * 0.35f, z + rz0 * 0.35f, yaw, t, 0f)
                            && room.touching(x + rx0 * 0.35f, z + rz0 * 0.35f, Sim.BODY_R, t) == null;
                    float pref = Sim.wrap(intended - yaw) >= 0 ? 1 : -1;
                    if (pref > 0 ? r : !l && r) caneStep = 0.35f;
                    else if (l) caneStep = -0.35f;
                    else { intended += pref * 90f; }                                        // blocked across: turn towards the way
                    speed = 0; side = 0; turn = 0;
                }
                yaw += turn;
                double yr = Math.toRadians(yaw);
                float nx = x + (float) Math.sin(yr) * speed * dt + (float) Math.cos(yr) * side * dt;
                float nz = z - (float) Math.cos(yr) * speed * dt + (float) Math.sin(yr) * side * dt;
                String hit = room.touching(nx, nz, Sim.BODY_R, t);
                if (hit != null) { o.collided = true; o.hit = hit; o.fail = "bumped " + hit; o.time = t; break; }
                x = nx; z = nz;
            }

            // ---- sense ----
            float bob = 0.02f * (float) Math.sin(2 * Math.PI * 1.8 * t);
            float nod = 2f * (float) Math.sin(2 * Math.PI * 1.8 * t + 1);
            float wob = 3f * (float) Math.sin(2 * Math.PI * 0.9 * t);
            cam.render(room, t, x, Sim.CAM_H + bob, z, yaw + wob, Sim.PITCH + nod, 0, fd);
            Scene scene = finder.process(fd);
            int pings = (f % 4 == 0) ? 2 : 1;
            for (int k = 0; k < pings; k++) belt.update(room, t, x, 0, z, yaw);
            if (f % 2 == 0) { beltFwd = belt.forwardCm; beltDrop = belt.drop; }
            BeltFusion.apply(scene, beltDrop, false, beltFwd);
            float[] goal = nav.goalDir();                 // session world -> the room's true frame (one world on the phone)
            if (goal != null) {
                float a = -(tr.phi + tr.dTheta), c = (float) Math.cos(a), sn = (float) Math.sin(a);
                goal = new float[]{c * goal[0] - sn * goal[1], sn * goal[0] + c * goal[1]};
            }
            if (goal != null) planner.setGoal(goal[0], goal[1]); else planner.setGoal(Float.NaN, Float.NaN);
            if (scene.hasPose && omap.isReady()) {
                PathPlanner.Plan plan = planner.plan(omap, scene.camX, scene.camZ, scene.fwdX, scene.fwdZ,
                        scene.centreBlocked && Math.abs(scene.nearestLateralM) > 0.03f ? (scene.nearestLateralM > 0 ? -1 : 1) : 0);
                scene.hasPlan = true; scene.planDeg = plan.deg; scene.planClearM = plan.clearM;
                scene.straightClearM = plan.straightClearM; scene.planSeenFree = plan.seenFree;
            }
            last = advisor.update(scene, now);
            if (T.belt && last.action == NavigationAdvisor.Action.CLEAR && t - lastNudge > 0.9f) {
                int st = nav.steer();
                if (st != 0) { lastNudge = t; nudgeDue = t + 0.3f; nudgeDir = st; }
            }
            if (verbose && last.speak != null) System.out.printf(Locale.US, "    %5.1fs (%.1f,%.1f) yaw %.0f [obstacle] %s%n", t, x, z, yaw, last.speak);
            // Indoor mode gets the same pose (through the session's own world frame)
            pose(nav, tr, x, z, yaw + wob, now);
            markers(nav, tr, room, x, Sim.CAM_H, z, yaw + wob, Sim.PITCH, t, now, rnd);
            o.time = t;
            if (csv != null) {
                IndoorGuide gd = nav.guide;
                if (gd != null && gd != lastGuide) {                 // new route (start or re-plan): map frame ~ room frame
                    routeNo++;
                    StringBuilder b = new StringBuilder(String.format(Locale.US, "ROUTE %d %.1f", routeNo, t));
                    for (float[] v : gd.pts) b.append(String.format(Locale.US, " %.2f %.2f", v[0], v[1]));
                    meta.println(b);
                }
                lastGuide = gd;
                try { Sim.writeFrame(new java.io.File(recordDir, String.format(Locale.US, "d/d%04d.pgm", f)), fd, scene); }
                catch (java.io.IOException e) { throw new RuntimeException(e); }
                csv.printf(Locale.US, "%d,%.2f,%.3f,%.3f,%.1f,%s,\"%s\",%d,%b,%d%n", f, t, x, z, yaw, last.action,
                        last.speak == null ? "" : last.speak.replace("\"", "'"), lastNudge == t ? nudgeDir : 0, nav.tf != null,
                        gd == null ? 0 : routeNo);
            }
        }
        if (csv != null) {
            csv.close();
            for (Said sd : heard) meta.printf(Locale.US, "SAID %.2f|%s%n", sd.t, sd.text);
            meta.printf(Locale.US, "END %.2f %.2f %.2f|%s%n", o.time, x, z, o.collided ? "bumped " + o.hit : o.arrived ? "arrived" : o.fail);
            meta.close();
        }
        float[] g = place(T.goal);
        o.err = (float) Math.hypot(g[0] - x, g[1] - z);
        o.reachedTrue = o.arrived && o.err < 1.0f && !o.collided;
        if (o.arrived && !o.reachedTrue && o.fail.isEmpty()) o.fail = String.format(Locale.US, "said arrived %.1f m away", o.err);
        return o;
    }

    /** Cane tip sweep: something within ~0.9 m ahead, across about shoulder width. */
    static boolean caneHits(VirtualRoom room, float x, float z, float yawDeg, float t, float unused) {
        double y = Math.toRadians(yawDeg);
        float fx = (float) Math.sin(y), fz = (float) -Math.cos(y), rx = -fz, rz = fx;
        for (float ahead = 0.45f; ahead <= 0.9f; ahead += 0.15f) {
            for (float lat : new float[]{-0.12f, 0f, 0.12f}) {
                if (room.touching(x + fx * ahead + rx * lat, z + fz * ahead + rz * lat, 0.03f, t) != null) return true;
            }
        }
        return false;
    }

    /** For each test: score all seeds, then record the first passing run (or seed 0 if none pass). */
    static void video(java.io.File out, int seeds) {
        out.mkdirs();
        try (java.io.PrintWriter list = new java.io.PrintWriter(new java.io.File(out, "tests.txt"))) {
            for (Test T : tests()) {
                int ok = 0, pick = -1;
                for (int s = 0; s < seeds; s++) {
                    Outcome o = guide(T, record(100 + s), s, false);
                    if (o.reachedTrue) { ok++; if (pick < 0) pick = s; }
                }
                int s = pick < 0 ? 0 : pick;
                recordDir = new java.io.File(out, T.id);
                Outcome o = guide(T, record(100 + s), s, false);
                recordDir = null;
                list.printf(Locale.US, "%s|%s|%d|%d|%d|%s%n", T.id, T.title, ok, seeds, s, o.reachedTrue ? "PASS" : (o.fail.isEmpty() ? "not arrived" : o.fail));
                System.out.printf(Locale.US, "%-26s %d/%d recorded seed %d %s%n", T.id, ok, seeds, s, o.reachedTrue ? "PASS" : o.fail);
            }
        } catch (java.io.IOException e) { throw new RuntimeException(e); }
    }

    static IndoorMap copy(IndoorMap m) {
        IndoorMap c = new IndoorMap();
        for (IndoorMap.Place p : m.places) c.places.add(new IndoorMap.Place(p.name, p.x, p.z, p.ang));
        for (List<float[]> p : m.paths) { List<float[]> q = new ArrayList<>(); for (float[] v : p) q.add(v.clone()); c.paths.add(q); }
        for (IndoorMap.Marker k : m.markers) c.markers.add(new IndoorMap.Marker(k.id, k.x, k.z, k.ang));
        return c;
    }

    static List<Test> tests() {
        List<Test> L = new ArrayList<>();
        L.add(new Test("I01_entrance_to_kitchen", "Same session: entrance to kitchen (through a door)", "kitchen", 0, 0, 0));
        L.add(new Test("I02_entrance_to_bedroom", "Same session: entrance to bedroom, round the coffee table", "bedroom", 0, -0.2f, 0));
        Test t = new Test("I03_kitchen_to_bedroom", "Same session: kitchen to bedroom (joins two recorded routes)", "bedroom", 6.6f, -1.45f, -90);
        L.add(t);
        t = new Test("I04_marker_to_bathroom", "New session: find marker 1 at the entrance, then go to the bathroom", "bathroom", 0.0f, -0.4f, -90);
        t.newSession = true; L.add(t);
        t = new Test("I05_marker2_to_bedroom", "New session: marker 2 by the kitchen door, then to the bedroom", "bedroom", 4.0f, -0.4f, 90);
        t.newSession = true; L.add(t);
        t = new Test("I06_i_am_at_kitchen", "New session, no marker: \"I am at the kitchen\", then to the bedroom", "bedroom", 6.6f, -1.45f, 90);
        t.newSession = true; t.iAmAt = "kitchen"; L.add(t);
        t = new Test("I07_chair_moved", "A chair left in the route after recording: kitchen still reached", "kitchen", 0, 0, 0);
        t.movedChair = true; L.add(t);
        t = new Test("I08_facing_wrong_way", "Starts facing away from the route: turned round, then to the bedroom", "bedroom", 0, -0.2f, 180);
        L.add(t);
        t = new Test("I09_strong_veer", "User veers strongly (3 deg/s): bathroom still reached", "bathroom", 0, 0, 0);
        t.veer = 3f; L.add(t);
        t = new Test("I11_no_belt", "No belt (voice only): entrance to kitchen", "kitchen", 0, 0, 0);
        t.belt = false; L.add(t);
        t = new Test("I10_bathroom_to_entrance", "Bathroom back to the entrance (route walked in reverse)", "entrance", 6.6f, -6.8f, 0);
        L.add(t);
        return L;
    }

    public static void main(String[] args) {
        if (args.length > 0 && args[0].equals("video")) { video(new java.io.File(args[1]), args.length > 2 ? Integer.parseInt(args[2]) : 6); return; }
        int seeds = args.length > 0 ? Integer.parseInt(args[0]) : 6;
        String only = args.length > 1 ? args[1] : null;
        boolean verbose = System.getenv("SIMV") != null;
        List<Test> tests = tests();
        int pass = 0, total = 0;
        StringBuilder rep = new StringBuilder();
        for (Test T : tests) {
            if (only != null && !T.id.startsWith(only)) continue;
            int ok = 0, taps = 0;
            StringBuilder fails = new StringBuilder();
            float tSum = 0;
            for (int s = 0; s < seeds; s++) {
                IndoorMap rec = record(100 + s);
                if (verbose) System.out.println("  [" + T.id + " seed " + s + "] map: " + rec.places.size() + " places, " + rec.paths.size() + " paths, " + rec.markers.size() + " markers");
                Outcome o = guide(T, rec, s, verbose);
                total++;
                taps += o.caneTaps;
                if (o.reachedTrue) { ok++; pass++; tSum += o.time; }
                else fails.append(String.format(Locale.US, " s%d: %s;", s, o.fail.isEmpty() ? "not arrived" : o.fail));
            }
            String line = String.format(Locale.US, "%-26s %d/%d  avg %3.0fs  %s%s", T.id, ok, seeds, ok > 0 ? tSum / ok : 0, T.title,
                    fails.length() > 0 ? "\n      fails:" + fails : "");
            System.out.println(line);
            rep.append(line).append('\n');
        }
        System.out.printf(Locale.US, "INDOOR TOTAL %d/%d (%.0f%%)%n", pass, total, 100f * pass / Math.max(1, total));
    }
}
