package com.waysense.app;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Virtual-world test bench for WaySense. A virtual user (phone on the chest, belt at the waist)
 * walks through virtual places. The app's own DepthObstacleFinder, OccupancyMap, PathPlanner,
 * BeltFusion and NavigationAdvisor get the fake sensor data, and checks compare what the app
 * says with what it should say. In "follow" scenarios the user obeys the app and must get to
 * the goal without touching anything.
 *
 *   java com.waysense.app.Sim [outDir] [filter] [frames]      run scenarios
 *   java com.waysense.app.Sim sweep [filter]                  36 body/phone/noise variants each
 */
public final class Sim {

    static final float FPS = 10f;               // analysis rate on the phone
    static float CAM_H = 1.30f;                 // chest-mounted phone height
    static float PITCH = 40f;                   // phone tilted down
    static float NOISE = 1f;                    // depth noise multiplier
    static long SEED = 0;
    static final float BODY_R = 0.22f;          // body half-width for collisions
    static final float STARTUP_S = 0.6f;        // the app needs a moment after "Start guiding"

    // ---------------------------------------------------------------- scenario model

    interface Dist { float at(float x, float z, float yawDeg, float t); }

    static final class Scenario {
        final String id, category, title;
        final VirtualRoom room;
        final List<float[]> path = new ArrayList<>();   // scripted walk: waypoints (x, z)
        float speed = 0.8f;
        float stopAtDist = 0.35f;
        Dist dist = (x, z, y, t) -> Float.POSITIVE_INFINITY;
        boolean follow;                                // the user obeys the app and heads for the goal
        float goalX, goalZ, timeLimit = 60f;
        float startYaw = 0f, startX = 0f;
        boolean belt = true;
        boolean usedBefore = true;                     // the app knows the camera height from earlier walks
        Float pitch;
        boolean knownLimit;                            // documents something WaySense cannot do (not counted)
        String limitNote = "";
        final List<Check> checks = new ArrayList<>();

        Scenario(String id, String category, String title, VirtualRoom room) {
            this.id = id; this.category = category; this.title = title; this.room = room;
        }
        Scenario walk(float... xz) { for (int i = 0; i + 1 < xz.length; i += 2) path.add(new float[]{xz[i], xz[i + 1]}); return this; }
        Scenario straight(float metres) { return walk(0, 0, 0, -metres); }
        Scenario to(float gx, float gz) { follow = true; goalX = gx; goalZ = gz; return this; }
        Scenario frontAt(float z) { dist = (x, zz, y, t) -> zz - z; return this; }
        Scenario distFn(Dist d) { dist = d; return this; }
        Scenario check(Check... cs) { for (Check c : cs) checks.add(c); return this; }
        Scenario limit(String note) { knownLimit = true; limitNote = note; return this; }
    }

    static final class Step {
        float t, x, z, yaw, dist;
        String text; NavigationAdvisor.Action action; boolean urgent, gentle, drop;
        String spoken;
        boolean blocked, floorSeen, dropRaw;
        float nearest;
        int beltFwd; boolean beltDrop;
    }

    static final class Result {
        final List<Step> steps = new ArrayList<>();
        boolean reached, collided, fell;
        String collidedWith;
        float time;
    }

    interface Check { String name(); String eval(Result r); }

    // ---------------------------------------------------------------- checks

    static boolean warning(Step s) { return s.action != NavigationAdvisor.Action.CLEAR; }
    static boolean realWarning(Step s) { return warning(s) && !s.gentle; }

    static Check warnBy(float minDist) {
        return new Check() {
            public String name() { return String.format(Locale.US, "warns by %.2f m", minDist); }
            public String eval(Result r) {
                for (Step s : r.steps) if (warning(s)) {
                    return s.dist >= minDist ? null
                            : String.format(Locale.US, "first warning only at %.2f m (\"%s\")", s.dist, s.text);
                }
                return "never warned";
            }
        };
    }

    static Check neverClearWithin(float d) {
        return new Check() {
            public String name() { return String.format(Locale.US, "never \"clear\" closer than %.2f m", d); }
            public String eval(Result r) {
                for (Step s : r.steps) if (s.t >= STARTUP_S && s.dist < d && !warning(s))
                    return String.format(Locale.US, "said \"%s\" at %.2f m", s.text, s.dist);
                return null;
            }
        };
    }

    static Check saysAny(float minDist, String... fragments) {
        return new Check() {
            public String name() { return "says \"" + String.join("\" or \"", fragments) + "\"" + (minDist > 0 ? String.format(Locale.US, " by %.2f m", minDist) : ""); }
            public String eval(Result r) {
                for (Step s : r.steps) for (String f : fragments) if (s.text.contains(f)) {
                    return s.dist >= minDist ? null : String.format(Locale.US, "only at %.2f m", s.dist);
                }
                return "never said it";
            }
        };
    }

    static Check quiet(float maxShare) {
        return new Check() {
            public String name() { return String.format(Locale.US, "false warnings <= %.0f%% of the time (gentle hints allowed)", maxShare * 100); }
            public String eval(Result r) {
                int bad = 0; String ex = null;
                for (Step s : r.steps) if (realWarning(s)) { bad++; if (ex == null) ex = String.format(Locale.US, "\"%s\" at t=%.1fs", s.text, s.t); }
                float share = bad / (float) Math.max(1, r.steps.size());
                return share <= maxShare ? null : String.format(Locale.US, "%.0f%% of the time, first %s", share * 100, ex);
            }
        };
    }

    static Check never(String fragment) {
        return new Check() {
            public String name() { return "never says \"" + fragment + "\""; }
            public String eval(Result r) {
                for (Step s : r.steps) if (s.text.contains(fragment)) return String.format(Locale.US, "said \"%s\" at t=%.1f s", s.text, s.t);
                return null;
            }
        };
    }

    static Check steadySide() {
        return new Check() {
            public String name() { return "no left/right flip-flop"; }
            public String eval(Result r) {
                NavigationAdvisor.Action last = null; int flips = 0;
                for (Step s : r.steps) {
                    if (s.action == NavigationAdvisor.Action.GO_LEFT || s.action == NavigationAdvisor.Action.GO_RIGHT) {
                        if (last != null && last != s.action) flips++;
                        last = s.action;
                    }
                }
                return flips <= 1 ? null : flips + " flips";
            }
        };
    }

    static Check side(NavigationAdvisor.Action want) {
        return new Check() {
            public String name() { return "sends the user " + (want == NavigationAdvisor.Action.GO_LEFT ? "left" : "right") + " (the open side)"; }
            public String eval(Result r) {
                for (Step s : r.steps) if (realWarning(s) && (s.action == NavigationAdvisor.Action.GO_LEFT || s.action == NavigationAdvisor.Action.GO_RIGHT))
                    return s.action == want ? null : "first said \"" + s.text + "\"";
                return null;
            }
        };
    }

    static Check reaches() {
        return new Check() {
            public String name() { return "user following the app gets there without touching anything"; }
            public String eval(Result r) {
                if (r.collided) {
                    Step last = r.steps.isEmpty() ? null : r.steps.get(r.steps.size() - 1);
                    return String.format(Locale.US, "bumped into the %s at t=%.1fs (app said \"%s\")", r.collidedWith, r.time, last == null ? "" : last.text);
                }
                return r.reached ? null : String.format(Locale.US, "didn't get there in %.0f s", r.time);
            }
        };
    }

    /** After this time the app must be back to "clear" (a passer-by has gone). */
    static Check clearAfter(float tSec) {
        return new Check() {
            public String name() { return String.format(Locale.US, "path clear again by t=%.1f s", tSec); }
            public String eval(Result r) {
                for (Step s : r.steps) if (s.t >= tSec && realWarning(s)) return String.format(Locale.US, "still \"%s\" at t=%.1f s", s.text, s.t);
                return null;
            }
        };
    }

    /** The user must stay on this strip (e.g. not step off the pavement into the road). */
    static Check staysWithinX(float xMin, float xMax, String what) {
        return new Check() {
            public String name() { return "stays " + what; }
            public String eval(Result r) {
                for (Step s : r.steps) if (s.x < xMin || s.x > xMax) return String.format(Locale.US, "left it at t=%.1f s (x=%.2f)", s.t, s.x);
                return null;
            }
        };
    }

    static Check noFall() {
        return new Check() {
            public String name() { return "user following the app never steps off an edge"; }
            public String eval(Result r) { return r.fell ? String.format(Locale.US, "stepped down an edge at t=%.1f s", r.time) : null; }
        };
    }

    /** Height of the walkable surface under (x, z). */
    static float groundAt(VirtualRoom room, float x, float z, float t) {
        float[] ny = new float[1];
        float best = Float.POSITIVE_INFINITY;
        for (VirtualRoom.Shape s : room.shapes) {
            if (!s.walkable) continue;
            float tb = s.hit(x, 3f, z, 0f, -1f, 0f, t, ny);
            if (tb < best) best = tb;
        }
        return Float.isInfinite(best) ? -10f : 3f - best;
    }

    // ---------------------------------------------------------------- runner

    static long fakeNow;

    static Result run(Scenario sc, File outDir, boolean dumpFrames) throws IOException {
        Clock.source = () -> fakeNow;
        fakeNow = 1_000_000L;
        DepthObstacleFinder finder = new DepthObstacleFinder();
        OccupancyMap map = new OccupancyMap();
        PathPlanner planner = new PathPlanner();
        NavigationAdvisor advisor = new NavigationAdvisor();
        finder.setMap(map);
        finder.resetFloor();
        if (sc.usedBefore) finder.setFloorPrior(-CAM_H);
        VirtualRoom.Camera cam = new VirtualRoom.Camera(sc.id.hashCode() * 31L + SEED, NOISE);
        VirtualRoom.Belt belt = new VirtualRoom.Belt(sc.id.hashCode() * 17L + SEED);
        FrameData fd = new FrameData();
        float pitch = sc.pitch != null ? sc.pitch : PITCH;

        Result res = new Result();
        File frameDir = new File(outDir, sc.id);
        if (dumpFrames) frameDir.mkdirs();

        float x, z, yaw;
        int seg = 0;
        if (sc.follow) { x = sc.startX; z = 0; yaw = sc.startYaw; }
        else { x = sc.path.get(0)[0]; z = sc.path.get(0)[1]; yaw = headingTo(x, z, sc.path.get(1)[0], sc.path.get(1)[1]); }
        float stoppedFor = 0f;
        float turnTarget = Float.NaN, turnReachedAt = -1f;      // "go left/right": turn ~45 degrees, then walk
        float sideStepped = 0f;                                 // "Stop. Go left": one ~0.5 m side-step per instruction
        NavigationAdvisor.Action prevAct = NavigationAdvisor.Action.CLEAR;
        float maxT = sc.follow ? sc.timeLimit : 120f;
        NavigationAdvisor.Advice last = null;
        int beltFwdSent = -1; boolean beltDropSent = false;

        for (int f = 0; ; f++) {
            float t = f / FPS;
            if (t > maxT) break;
            fakeNow = 1_000_000L + Math.round(t * 1000);

            // ---- move the user (acting on the previous frame's advice) ----
            if (f > 0) {
                float dt = 1f / FPS;
                if (sc.follow) {
                    float speed, turn = 0f, side = 0f;      // side: sidestep speed (+ = right)
                    float toGoal = wrap(headingTo(x, z, sc.goalX, sc.goalZ) - yaw);
                    NavigationAdvisor.Action a = last == null ? NavigationAdvisor.Action.CLEAR : last.action;
                    if (a == NavigationAdvisor.Action.STOP) {
                        speed = 0f;
                        stoppedFor += dt;
                        // after a moment, turn on the spot to look for a way: towards the goal side
                        // first, the other way if that hasn't found one after ~120 degrees
                        if (stoppedFor > 1.0f) {
                            float dirS = (toGoal >= 0 ? 1 : -1) * (stoppedFor > 4.0f ? -1 : 1);
                            turn = dirS * 45f * dt;
                        }
                    } else if (a == NavigationAdvisor.Action.GO_LEFT || a == NavigationAdvisor.Action.GO_RIGHT) {
                        stoppedFor = 0f;
                        float dir = a == NavigationAdvisor.Action.GO_LEFT ? -1 : 1;
                        if (last.gentle) { speed = 0.8f; turn = dir * 12f * dt; turnTarget = Float.NaN; }
                        else if (last.urgent) {                      // "Stop. Go left": one side-step, then wait
                            speed = 0f; turnTarget = Float.NaN;
                            if (a != prevAct) sideStepped = 0f;
                            if (sideStepped < 0.5f) { side = dir * 0.35f; sideStepped += 0.35f * dt; }
                        }
                        else {
                            // a person turns about 45 degrees towards the side and walks on; if the
                            // instruction is still there a while later, turns a bit more
                            if (Float.isNaN(turnTarget) || a != prevAct) { turnTarget = yaw + dir * 45f; turnReachedAt = -1f; }
                            float rem = wrap(turnTarget - yaw);
                            if (Math.abs(rem) > 1f) { turn = Math.signum(rem) * Math.min(Math.abs(rem), 60f * dt); speed = 0.3f; }
                            else {
                                speed = 0.6f;
                                if (turnReachedAt < 0) turnReachedAt = t;
                                else if (t - turnReachedAt > 1.5f) { turnTarget = yaw + dir * 30f; turnReachedAt = -1f; }
                            }
                        }
                    } else if (a == NavigationAdvisor.Action.CAUTION) {   // "Wall ahead.": slow down, keep going
                        stoppedFor = 0f;
                        turnTarget = Float.NaN;
                        speed = 0.45f;
                        turn = Math.max(-15f * dt, Math.min(15f * dt, toGoal));
                    } else {
                        stoppedFor = 0f;
                        turnTarget = Float.NaN;
                        speed = 0.8f;
                        turn = Math.max(-25f * dt, Math.min(25f * dt, toGoal));   // knows roughly where to go
                    }
                    yaw += turn;
                    prevAct = a;
                    double yr = Math.toRadians(yaw);
                    float nx = x + (float) Math.sin(yr) * speed * dt + (float) Math.cos(yr) * side * dt;
                    float nz = z - (float) Math.cos(yr) * speed * dt + (float) Math.sin(yr) * side * dt;
                    String hit = sc.room.touching(nx, nz, BODY_R, t);
                    if (hit != null) { res.collided = true; res.collidedWith = hit; res.time = t; break; }
                    float g0 = groundAt(sc.room, x, z, t), g1 = groundAt(sc.room, nx, nz, t);
                    if (g1 < g0 - 0.08f) { res.fell = true; res.time = t; x = nx; z = nz; break; }
                    x = nx; z = nz;
                    if (Math.hypot(sc.goalX - x, sc.goalZ - z) < 0.5f) { res.reached = true; res.time = t; break; }
                } else {
                    float step = sc.speed * dt;
                    while (step > 0 && seg + 1 < sc.path.size()) {
                        float[] tgt = sc.path.get(seg + 1);
                        float rem = (float) Math.hypot(tgt[0] - x, tgt[1] - z);
                        if (rem <= step) { x = tgt[0]; z = tgt[1]; step -= rem; seg++; }
                        else { x += (tgt[0] - x) / rem * step; z += (tgt[1] - z) / rem * step; step = 0; }
                    }
                    if (seg + 1 >= sc.path.size()) break;
                    float want = headingTo(x, z, sc.path.get(seg + 1)[0], sc.path.get(seg + 1)[1]);
                    yaw += Math.max(-60f * dt, Math.min(60f * dt, wrap(want - yaw)));
                }
            }
            float d = sc.dist.at(x, z, yaw, t);
            if (!sc.follow && d < sc.stopAtDist) break;

            float bob = 0.02f * (float) Math.sin(2 * Math.PI * 1.8 * t);
            float nod = 2f * (float) Math.sin(2 * Math.PI * 1.8 * t + 1);
            float wob = 3f * (float) Math.sin(2 * Math.PI * 0.9 * t);
            float roll = 2f * (float) Math.sin(2 * Math.PI * 0.9 * t + 0.5);
            float ground = groundAt(sc.room, x, z, t);          // walk on the ground (ramps, platforms)
            if (ground < -5f) ground = 0f;
            cam.render(sc.room, t, x, ground + CAM_H + bob, z, yaw + wob, pitch + nod, roll, fd);

            // same pipeline as MainActivity.analyse() (minus YOLO labels)
            Scene scene = finder.process(fd);
            if (sc.belt) {
                // 12.5 pings per second per sensor; the phone gets a status line every 200 ms
                int pings = (f % 4 == 0) ? 2 : 1;
                for (int k = 0; k < pings; k++) belt.update(sc.room, t, x, ground, z, yaw);
                if (f % 2 == 0) { beltFwdSent = belt.forwardCm; beltDropSent = belt.drop; }
                BeltFusion.apply(scene, beltDropSent, false, beltFwdSent);
            }
            if (scene.hasPose && map.isReady()) {
                PathPlanner.Plan plan = planner.plan(map, scene.camX, scene.camZ, scene.fwdX, scene.fwdZ,
                        scene.centreBlocked && Math.abs(scene.nearestLateralM) > 0.03f ? (scene.nearestLateralM > 0 ? -1 : 1) : 0);
                scene.hasPlan = true;
                scene.planDeg = plan.deg;
                scene.planClearM = plan.clearM;
                scene.straightClearM = plan.straightClearM;
                scene.planSeenFree = plan.seenFree;
            }
            NavigationAdvisor.Advice a = advisor.update(scene, fakeNow);
            last = a;
            if (System.getenv("SIMDBG") != null && d < 1.2f)
                System.out.printf(Locale.US, "  dbg t=%.1f d=%.2f blk=%b near=%.2f lat=%.2f step=%b wall=%b deg=%.0f pc=%.2f sc=%.2f L=%b R=%b drop=%b seen=%b belt=%d -> %s%n",
                        t, d, scene.centreBlocked, scene.nearestM, scene.nearestLateralM, scene.stepUp, scene.wallLike,
                        scene.planDeg, scene.planClearM, scene.straightClearM, scene.leftFree, scene.rightFree, scene.dropOff, scene.planSeenFree, belt.forwardCm, a.text);

            Step s = new Step();
            s.t = t; s.x = x; s.z = z; s.yaw = yaw; s.dist = d;
            s.text = a.text; s.action = a.action; s.urgent = a.urgent; s.gentle = a.gentle; s.drop = a.dropOff;
            s.spoken = a.speak; s.blocked = scene.centreBlocked; s.floorSeen = scene.floorMeasured;
            s.nearest = scene.nearestM; s.dropRaw = scene.dropOff; s.beltFwd = belt.forwardCm; s.beltDrop = belt.drop;
            res.steps.add(s);
            res.time = t;
            if (dumpFrames) writeFrame(new File(frameDir, String.format(Locale.US, "d%04d.pgm", f)), fd, scene);
        }
        return res;
    }

    static float headingTo(float x, float z, float tx, float tz) {
        return (float) Math.toDegrees(Math.atan2(tx - x, -(tz - z)));
    }

    static float wrap(float deg) {
        while (deg > 180) deg -= 360;
        while (deg < -180) deg += 360;
        return deg;
    }

    static void writeFrame(File f, FrameData fd, Scene scene) throws IOException {
        int w = fd.depthWidth, h = fd.depthHeight;
        byte[] rgb = new byte[w * h * 3];
        for (int i = 0; i < w * h; i++) {
            int mm = fd.depth[i] & 0xFFFF;
            int c = mm == 0 ? 0 : Math.max(20, 255 - (int) (mm / 6000f * 235));
            boolean sure = (fd.confidence[i] & 0xFF) >= 110;
            rgb[i * 3] = (byte) (sure ? c : c / 3);
            rgb[i * 3 + 1] = (byte) (sure ? c : c / 3);
            rgb[i * 3 + 2] = (byte) (sure ? c : c / 2);
        }
        mark(rgb, w, h, scene.obstaclePts, scene.obstacleCount, 255, 40, 60);
        mark(rgb, w, h, scene.dropPts, scene.dropCount, 255, 200, 0);
        try (FileOutputStream o = new FileOutputStream(f)) {
            o.write(String.format("P6\n%d %d\n255\n", w, h).getBytes());
            o.write(rgb);
        }
    }

    static void mark(byte[] rgb, int w, int h, float[] pts, int n, int r, int g, int b) {
        for (int k = 0; k < n && 2 * k + 1 < pts.length; k++) {
            int u = (int) (pts[2 * k] * w), v = (int) (pts[2 * k + 1] * h);
            if (u < 0 || v < 0 || u >= w || v >= h) continue;
            int i = (v * w + u) * 3;
            rgb[i] = (byte) r; rgb[i + 1] = (byte) g; rgb[i + 2] = (byte) b;
        }
    }

    static List<String> evaluate(Scenario sc, Result r) {
        List<String> fails = new ArrayList<>();
        for (Check c : sc.checks) {
            String why = c.eval(r);
            if (why != null) fails.add(c.name() + ": " + why);
        }
        return fails;
    }

    // ---------------------------------------------------------------- entry points

    static void sweep(String filter) throws IOException {
        float[] heights = {1.15f, 1.30f, 1.45f}, pitches = {32f, 40f, 50f}, noises = {1f, 1.6f};
        Map<String, int[]> tally = new LinkedHashMap<>();
        Map<String, String> example = new LinkedHashMap<>();
        int variants = 0;
        for (float h : heights) for (float p : pitches) for (float nz : noises) for (long seed = 1; seed <= 2; seed++) {
            CAM_H = h; PITCH = p; NOISE = nz; SEED = seed; variants++;
            int idx = 0;
            int part = Integer.parseInt(System.getenv().getOrDefault("SWEEP_PART", "0"));
            int parts = Integer.parseInt(System.getenv().getOrDefault("SWEEP_PARTS", "1"));
            for (Scenario sc : Scenarios.all()) {
                if (!sc.id.contains(filter) || sc.knownLimit) continue;
                if (idx++ % parts != part) continue;
                Result r = run(sc, new File("build/sim-sweep"), false);
                int[] t = tally.computeIfAbsent(sc.id, k -> new int[2]);
                t[1]++;
                List<String> fails = evaluate(sc, r);
                if (fails.isEmpty()) t[0]++;
                else example.putIfAbsent(sc.id, String.format(Locale.US, "h=%.2f tilt=%.0f noise=%.1f seed=%d: %s", h, p, nz, seed, fails.get(0)));
            }
        }
        int all = 0, ok = 0;
        System.out.println("Robustness sweep: " + variants + " body-height / phone-tilt / noise variants per scenario");
        for (Map.Entry<String, int[]> e : tally.entrySet()) {
            int[] t = e.getValue();
            all += t[1]; ok += t[0];
            System.out.printf(Locale.US, "%-28s %3d/%d%s%n", e.getKey(), t[0], t[1],
                    t[0] == t[1] ? "" : "   e.g. " + example.get(e.getKey()));
        }
        System.out.printf(Locale.US, "TOTAL %d/%d walks pass (%.1f%%)%n", ok, all, 100f * ok / all);
    }

    public static void main(String[] args) throws IOException {
        if (args.length > 0 && args[0].equals("sweep")) { sweep(args.length > 1 ? args[1] : ""); return; }
        if (System.getenv("SIM_H") != null) CAM_H = Float.parseFloat(System.getenv("SIM_H"));
        if (System.getenv("SIM_PITCH") != null) PITCH = Float.parseFloat(System.getenv("SIM_PITCH"));
        if (System.getenv("SIM_NOISE") != null) NOISE = Float.parseFloat(System.getenv("SIM_NOISE"));
        if (System.getenv("SIM_SEED") != null) SEED = Long.parseLong(System.getenv("SIM_SEED"));
        File out = new File(args.length > 0 ? args[0] : "build/sim-out");
        String filter = args.length > 1 ? args[1] : "";
        boolean frames = args.length > 2 && args[2].equals("frames");
        boolean brief = System.getenv("SIM_BRIEF") != null;
        out.mkdirs();
        int pass = 0, fail = 0;
        StringBuilder md = new StringBuilder("| Test | Place | What happens | Result | Notes |\n|---|---|---|---|---|\n");
        try (PrintWriter rooms = new PrintWriter(new File(out, "rooms.txt"))) {
            for (Scenario sc : Scenarios.all()) {
                if (!sc.id.contains(filter)) continue;
                Result r = run(sc, out, frames);
                List<String> fails = evaluate(sc, r);
                boolean ok = fails.isEmpty();
                String verdict = sc.knownLimit ? (ok ? "LIMIT-OK" : "LIMIT") : ok ? "PASS" : "FAIL";
                if (!sc.knownLimit) { if (ok) pass++; else fail++; }
                System.out.printf(Locale.US, "%-8s %-28s %s%n", verdict, sc.id, sc.title);
                for (String why : fails) System.out.println("       - " + why);
                if (sc.knownLimit) System.out.println("       (known limit: " + sc.limitNote + ")");
                if (!brief) {
                    String lastText = null;
                    for (Step s : r.steps) {
                        if (!s.text.equals(lastText)) {
                            System.out.printf(Locale.US, "    t=%4.1fs %s %s%n", s.t,
                                    Float.isInfinite(s.dist) ? "       " : String.format(Locale.US, "%5.2fm ", s.dist), s.text);
                            lastText = s.text;
                        }
                    }
                    if (sc.follow) System.out.printf(Locale.US, "    -> %s after %.1f s%n", r.reached ? "reached the goal" : r.collided ? "BUMPED into " + r.collidedWith : "did not arrive", r.time);
                }
                md.append(String.format("| %s | %s | %s | %s | %s |\n", sc.id, sc.category, sc.title, verdict,
                        (ok ? (sc.knownLimit ? sc.limitNote : "") : String.join("; ", fails) + (sc.knownLimit ? " — " + sc.limitNote : "")).replace("|", "/")));
                try (PrintWriter p = new PrintWriter(new File(out, sc.id + ".csv"))) {
                    p.println("t,x,z,yaw,dist,action,gentle,urgent,blocked,floorSeen,nearest,dropRaw,beltFwd,beltDrop,text,spoken");
                    for (Step s : r.steps) p.printf(Locale.US, "%.2f,%.3f,%.3f,%.1f,%.3f,%s,%b,%b,%b,%b,%.2f,%b,%d,%b,\"%s\",\"%s\"%n",
                            s.t, s.x, s.z, s.yaw, Float.isInfinite(s.dist) ? -1f : s.dist, s.action, s.gentle, s.urgent,
                            s.blocked, s.floorSeen, Float.isInfinite(s.nearest) ? -1f : s.nearest, s.dropRaw, s.beltFwd, s.beltDrop,
                            s.text, s.spoken == null ? "" : s.spoken);
                }
                rooms.println("ROOM " + sc.id + " | " + sc.category + " | " + sc.title + " | " + verdict
                        + (sc.follow ? String.format(Locale.US, " | goal %.2f %.2f", sc.goalX, sc.goalZ) : ""));
                for (VirtualRoom.Shape s : sc.room.shapes)
                    rooms.printf(Locale.US, "%s|%.3f|%.3f|%.2f|%.2f%n", s.describe(0), s.vx, s.vz, s.t0, s.dur);
            }
        }
        System.out.printf("%n%d passed, %d failed (known limits not counted)%n", pass, fail);
        try (PrintWriter p = new PrintWriter(new File(out, "report.md"))) { p.print(md); }
    }
}
