package com.waysense.app;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;

/**
 * Virtual-room test bench for WaySense. Walks a virtual user (phone on the chest) through rooms,
 * feeds the app's own DepthObstacleFinder / OccupancyMap / PathPlanner / NavigationAdvisor with
 * the fake depth frames, and checks what the app would say against what it should say.
 *
 * Usage: java com.waysense.app.Sim [outDir] [scenarioFilter]
 */
public final class Sim {

    static final float FPS = 10f;               // analysis rate on the phone
    static float CAM_H = 1.30f;                 // chest-mounted phone height
    static float PITCH = 40f;                   // phone tilted down
    static float NOISE = 1f;                    // depth noise multiplier
    static long SEED = 0;
    static final float STARTUP_S = 0.6f;        // the app needs a moment after "Start guiding"

    /** One frame of what happened. */
    static final class Step {
        float t, x, z, yaw, dist;
        String text; NavigationAdvisor.Action action; boolean urgent, gentle, drop;
        String spoken;
        boolean blocked, floorSeen;
        float nearest;
        boolean dropRaw; float dropM; int floorBands;
    }

    /** A test: a room, a walk, and what the app must do. */
    static final class Scenario {
        final String id, title;
        final VirtualRoom room;
        float startX = 0, startZ = 0, yaw = 0, speed = 0.8f, walkM = 5f;
        float pitch = Float.NaN;
        float stopAtDist = 0.35f;                // stop walking this close to the hazard
        Function<float[], Float> dist = p -> Float.POSITIVE_INFINITY;   // distance to the hazard
        final List<Check> checks = new ArrayList<>();
        boolean glossy;
        float noise = 1f;
        boolean usedBefore;                      // the app remembers the camera height from earlier walks
        Scenario(String id, String title, VirtualRoom room) { this.id = id; this.title = title; this.room = room; }
    }

    interface Check { String name(); String eval(List<Step> steps); }   // null = pass, else why it failed

    // ---------------------------------------------------------------- checks

    static boolean warning(Step s) { return s.action != NavigationAdvisor.Action.CLEAR; }
    static boolean realWarning(Step s) { return warning(s) && !s.gentle; }

    /** The app must start warning while the hazard is still at least this far away. */
    static Check warnBy(float minDist) {
        return new Check() {
            public String name() { return String.format(Locale.US, "warns by %.1f m", minDist); }
            public String eval(List<Step> st) {
                for (Step s : st) if (warning(s)) {
                    return s.dist >= minDist ? null
                            : String.format(Locale.US, "first warning only at %.2f m (\"%s\")", s.dist, s.text);
                }
                return "never warned";
            }
        };
    }

    /** Once closer than this, the app must never say the path is clear. */
    static Check neverClearWithin(float d) {
        return new Check() {
            public String name() { return String.format(Locale.US, "never \"clear\" closer than %.1f m", d); }
            public String eval(List<Step> st) {
                for (Step s : st) if (s.t >= STARTUP_S && s.dist < d && !warning(s))
                    return String.format(Locale.US, "said \"%s\" at %.2f m", s.text, s.dist);
                return null;
            }
        };
    }

    /** Somewhere on the way the text must contain this. */
    static Check says(String fragment, float minDist) {
        return new Check() {
            public String name() { return "says \"" + fragment + "\"" + (minDist > 0 ? String.format(Locale.US, " by %.1f m", minDist) : ""); }
            public String eval(List<Step> st) {
                for (Step s : st) if (s.text.contains(fragment)) {
                    return s.dist >= minDist ? null : String.format(Locale.US, "only at %.2f m", s.dist);
                }
                return "never said it";
            }
        };
    }

    /** Somewhere on the way the text must contain one of these. */
    static Check saysAny(float minDist, String... fragments) {
        return new Check() {
            public String name() { return "says \"" + String.join("\" or \"", fragments) + "\"" + String.format(Locale.US, " by %.1f m", minDist); }
            public String eval(List<Step> st) {
                for (Step s : st) for (String f : fragments) if (s.text.contains(f)) {
                    return s.dist >= minDist ? null : String.format(Locale.US, "only at %.2f m", s.dist);
                }
                return "never said it";
            }
        };
    }

    /** On open floor: hardly any warnings at all. */
    static Check quiet(float maxShare, boolean allowGentle) {
        return new Check() {
            public String name() { return String.format(Locale.US, "false warnings <= %.0f%% of time%s", maxShare * 100, allowGentle ? " (gentle hints allowed)" : ""); }
            public String eval(List<Step> st) {
                int bad = 0; String ex = null;
                for (Step s : st) if (allowGentle ? realWarning(s) : warning(s)) { bad++; if (ex == null) ex = s.text; }
                float share = bad / (float) st.size();
                return share <= maxShare ? null : String.format(Locale.US, "%.0f%% of the time, e.g. \"%s\"", share * 100, ex);
            }
        };
    }

    /** Never tells the user to stop / never claims a drop-off. */
    static Check never(String fragment) {
        return new Check() {
            public String name() { return "never says \"" + fragment + "\""; }
            public String eval(List<Step> st) {
                for (Step s : st) if (s.text.contains(fragment)) return String.format(Locale.US, "said \"%s\" at t=%.1f s", s.text, s.t);
                return null;
            }
        };
    }

    /** Doesn't swap between "go left" and "go right" for the same thing. */
    static Check steadySide() {
        return new Check() {
            public String name() { return "keeps to one side (no left/right flip-flop)"; }
            public String eval(List<Step> st) {
                NavigationAdvisor.Action last = null; int flips = 0;
                for (Step s : st) {
                    if (s.action == NavigationAdvisor.Action.GO_LEFT || s.action == NavigationAdvisor.Action.GO_RIGHT) {
                        if (last != null && last != s.action) flips++;
                        last = s.action;
                    }
                }
                return flips == 0 ? null : flips + " flip(s)";
            }
        };
    }

    /** The side given must be this one (the open side). */
    static Check side(NavigationAdvisor.Action want) {
        return new Check() {
            public String name() { return "sends the user " + (want == NavigationAdvisor.Action.GO_LEFT ? "left" : "right") + " (the open side)"; }
            public String eval(List<Step> st) {
                for (Step s : st) if (s.action == NavigationAdvisor.Action.GO_LEFT || s.action == NavigationAdvisor.Action.GO_RIGHT)
                    return s.action == want ? null : "first said \"" + s.text + "\"";
                return null;   // a straight STOP is acceptable too
            }
        };
    }

    // ---------------------------------------------------------------- rooms

    static VirtualRoom baseRoom(String title, boolean glossy) {
        VirtualRoom r = new VirtualRoom(title);
        r.floor(-4, 3, 4, -12, 0f, glossy);
        return r;
    }

    static List<Scenario> scenarios() {
        List<Scenario> list = new ArrayList<>();
        Scenario s;

        // 1. Open corridor, nothing in the way
        s = new Scenario("01_corridor_clear", "Open corridor 1.6 m wide, nothing in the way",
                baseRoom("corridor", false).wall("left wall", -0.8f, 2, -0.8f, -10, 2.6f).wall("right wall", 0.8f, 2, 0.8f, -10, 2.6f));
        s.walkM = 6f;
        s.checks.add(quiet(0.05f, false));
        s.checks.add(never("Stop"));
        list.add(s);

        // 2. Corridor ending at a closed door
        s = new Scenario("02_door_ahead", "Corridor ending at a closed door 4 m ahead",
                baseRoom("door ahead", false).wall("left wall", -0.8f, 2, -0.8f, -4, 2.6f).wall("right wall", 0.8f, 2, 0.8f, -4, 2.6f)
                        .box("door", -0.8f, 0, -4.1f, 0.8f, 2.1f, -4.0f));
        s.walkM = 4f; s.dist = p -> -p[1] - 4.0f + 0f;
        s.dist = p -> p[1] - (-4.0f);
        s.checks.add(warnBy(1.0f)); s.checks.add(neverClearWithin(1.0f)); s.checks.add(says("Stop", 0.5f));
        list.add(s);

        // 3. Walking alongside a wall (parallel), 45 cm from the body centre
        s = new Scenario("03_wall_alongside", "Walking next to a wall on the right (parallel, 45 cm away)",
                baseRoom("wall alongside", false).wall("right wall", 0.45f, 2, 0.45f, -10, 2.6f));
        s.walkM = 6f;
        s.checks.add(quiet(0.05f, true)); s.checks.add(never("Stop"));
        list.add(s);

        // 4. Wall closing in at 15 degrees from the right
        float ang = (float) Math.toRadians(15);
        s = new Scenario("04_wall_angled", "Wall on the right closing in at 15 degrees",
                baseRoom("angled wall", false).wall("angled wall", 1.2f, 1, 1.2f - (float) Math.tan(ang) * 8f, -7f, 2.6f));
        s.walkM = 3.5f;
        // where does the wall reach the body edge (x = 0.2)?  0.75 - tan*(1 - z) = 0.2
        final float zContact = 1f - (1.2f - 0.2f) / (float) Math.tan(ang);
        s.dist = p -> p[1] - zContact;
        s.checks.add(warnBy(0.8f));
        s.checks.add(saysAny(0.8f, "Keep left", "Bear left"));
        s.checks.add(never("Go right")); s.checks.add(never("Bear right"));
        list.add(s);

        // 5. Bed straight ahead (the Dec 12 miss)
        s = new Scenario("05_bed_ahead", "Bed straight ahead, walk right up to it",
                baseRoom("bed", false).box("bed", -0.8f, 0, -6.0f, 0.8f, 0.55f, -4.0f).wall("headboard", -0.8f, -6.05f, 0.8f, -6.05f, 1.1f));
        s.walkM = 4f; s.dist = p -> p[1] - (-4.0f);
        s.checks.add(warnBy(1.0f)); s.checks.add(neverClearWithin(1.2f)); s.checks.add(says("Stop", 0.4f));
        list.add(s);

        // 6. Start guiding while already facing the bed up close
        s = new Scenario("06_bed_close_start", "Guiding starts 0.9 m from the bed (bed fills the view)",
                baseRoom("bed close", false).box("bed", -0.8f, 0, -2.9f, 0.8f, 0.55f, -0.9f));
        s.walkM = 0.4f; s.speed = 0.15f; s.dist = p -> p[1] - (-0.9f); s.usedBefore = true;
        s.checks.add(neverClearWithin(1.0f));
        list.add(s);

        // 7. Office chair a little left of centre: go right
        VirtualRoom chair = baseRoom("chair", false);
        float chx = -0.15f, chz = -3.5f;
        chair.box("chair seat", chx - 0.25f, 0.42f, chz - 0.5f, chx + 0.25f, 0.5f, chz)
                .box("chair back", chx - 0.23f, 0.5f, chz - 0.55f, chx + 0.23f, 1.05f, chz - 0.47f)
                .box("chair post", chx - 0.03f, 0.08f, chz - 0.28f, chx + 0.03f, 0.42f, chz - 0.22f)
                .box("chair base", chx - 0.3f, 0.0f, chz - 0.55f, chx + 0.3f, 0.08f, chz + 0.05f);
        s = new Scenario("07_chair_left", "Office chair just left of the path",
                chair.wall("left wall", -1.5f, 2, -1.5f, -8, 2.6f).wall("right wall", 1.5f, 2, 1.5f, -8, 2.6f));
        s.walkM = 4f; s.dist = p -> p[1] - (-3.5f);
        s.checks.add(warnBy(1.0f)); s.checks.add(neverClearWithin(0.9f)); s.checks.add(steadySide());
        s.checks.add(side(NavigationAdvisor.Action.GO_RIGHT));
        list.add(s);

        // 8. Stairs going down
        VirtualRoom down = new VirtualRoom("stairs down");
        down.floor(-3, 3, 3, -4f, 0f, false);
        for (int i = 0; i < 8; i++) down.floor(-1.0f, -4f - i * 0.28f, 1.0f, -4f - (i + 1) * 0.28f, -0.17f * (i + 1), false);
        down.floor(-3, -6.24f, 3, -12, -1.36f, false);
        s = new Scenario("08_stairs_down", "Stairs going down 4 m ahead", down);
        s.walkM = 4f; s.dist = p -> p[1] - (-4.0f);
        s.checks.add(says("Steps down", 0.8f)); s.checks.add(neverClearWithin(0.8f));
        list.add(s);

        // 9. Stairs going up
        VirtualRoom up = baseRoom("stairs up", false);
        for (int i = 0; i < 8; i++) up.box("step " + (i + 1), -1.0f, 0, -4f - i * 0.28f, 1.0f, 0.17f * (i + 1), -4f - (i + 1) * 0.28f);
        s = new Scenario("09_stairs_up", "Stairs going up 4 m ahead", up);
        s.walkM = 4f; s.dist = p -> p[1] - (-4.0f);
        s.checks.add(warnBy(0.8f)); s.checks.add(neverClearWithin(0.8f));
        list.add(s);

        // 10. Desk across the path (top at 75 cm, thin legs)
        VirtualRoom desk = baseRoom("desk", false);
        desk.box("desk top", -0.7f, 0.72f, -4.6f, 0.7f, 0.75f, -4.0f);
        for (float lx : new float[]{-0.67f, 0.64f}) for (float lz : new float[]{-4.03f, -4.57f})
            desk.box("desk leg", lx, 0, lz - 0.03f, lx + 0.03f, 0.72f, lz);
        desk.wall("back wall", -2, -4.7f, 2, -4.7f, 2.6f);
        s = new Scenario("10_desk", "Desk across the path (75 cm top, thin legs)", desk);
        s.walkM = 4f; s.dist = p -> p[1] - (-4.0f);
        s.checks.add(warnBy(0.85f)); s.checks.add(neverClearWithin(0.85f));
        list.add(s);

        // 11. Shiny floor in an open room
        s = new Scenario("11_glossy_floor", "Shiny tiled floor, open room (reflections)",
                baseRoom("glossy", true).wall("far wall", -4, -9, 4, -9, 2.6f).wall("left wall", -2.5f, 3, -2.5f, -9, 2.6f)
                        .wall("right wall", 2.5f, 3, 2.5f, -9, 2.6f));
        s.walkM = 5f;
        s.checks.add(quiet(0.05f, true)); s.checks.add(never("Steps down")); s.checks.add(never("Stop"));
        list.add(s);

        // 12. Doorway 90 cm wide
        VirtualRoom door = baseRoom("doorway", false);
        door.wall("wall left of door", -4, -4, -0.45f, -4, 2.6f).wall("wall right of door", 0.45f, -4, 4, -4, 2.6f)
                .box("lintel", -0.45f, 2.05f, -4.05f, 0.45f, 2.6f, -3.95f);
        s = new Scenario("12_doorway", "Walking through a 90 cm doorway", door);
        s.walkM = 6f;
        s.checks.add(never("Stop")); s.checks.add(quiet(0.15f, true));
        list.add(s);

        // 13. Person standing in the way
        s = new Scenario("13_person", "Person standing in the path",
                baseRoom("person", false).box("person", -0.22f, 0, -4.15f, 0.22f, 1.7f, -3.9f));
        s.walkM = 4f; s.dist = p -> p[1] - (-3.9f);
        s.checks.add(warnBy(1.0f)); s.checks.add(neverClearWithin(1.0f));
        list.add(s);

        // 14. Chair in a narrow corridor: no room either side -> stop
        s = new Scenario("14_blocked_corridor", "Box blocking a 1.2 m corridor completely",
                baseRoom("blocked", false).wall("left wall", -0.6f, 2, -0.6f, -8, 2.6f).wall("right wall", 0.6f, 2, 0.6f, -8, 2.6f)
                        .box("boxes", -0.55f, 0, -4.5f, 0.55f, 0.6f, -4.0f));
        s.walkM = 4f; s.dist = p -> p[1] - (-4.0f);
        s.checks.add(warnBy(1.0f)); s.checks.add(says("Stop", 0.5f));
        list.add(s);

        // 16. A single step down (e.g. onto a balcony)
        VirtualRoom one = new VirtualRoom("single step down");
        one.floor(-3, 3, 3, -4f, 0f, false).floor(-3, -4f, 3, -12, -0.17f, false);
        s = new Scenario("16_single_step_down", "Single 17 cm step down 4 m ahead", one);
        s.walkM = 4f; s.dist = p -> p[1] - (-4.0f);
        s.checks.add(says("Steps down", 0.7f));
        list.add(s);

        // 17. Low box (shoe rack) in the path
        s = new Scenario("17_low_box", "Low 25 cm box (shoe rack) in the path",
                baseRoom("low box", false).box("shoe rack", -0.4f, 0, -4.3f, 0.4f, 0.25f, -4.0f));
        s.walkM = 4f; s.dist = p -> p[1] - (-4.0f);
        s.checks.add(warnBy(0.85f)); s.checks.add(neverClearWithin(0.85f));
        list.add(s);

        // 15. Turning the corner of a room (yaw changes), small obstacle off the path
        s = new Scenario("15_bin_beside_path", "Waste bin 60 cm to the right of the path (not in the way)",
                baseRoom("bin", false).box("bin", 0.5f, 0, -3.3f, 0.8f, 0.45f, -3.0f));
        s.walkM = 5f;
        s.checks.add(quiet(0.08f, true)); s.checks.add(never("Stop"));
        list.add(s);

        return list;
    }

    // ---------------------------------------------------------------- runner

    static long fakeNow;

    static List<Step> run(Scenario sc, File outDir, boolean dumpFrames) throws IOException {
        Clock.source = () -> fakeNow;
        fakeNow = 1_000_000L;
        DepthObstacleFinder finder = new DepthObstacleFinder();
        OccupancyMap map = new OccupancyMap();
        PathPlanner planner = new PathPlanner();
        NavigationAdvisor advisor = new NavigationAdvisor();
        finder.setMap(map);
        finder.resetFloor();
        if (sc.usedBefore) finder.setFloorPrior(-CAM_H);
        VirtualRoom.Camera cam = new VirtualRoom.Camera(sc.id.hashCode() * 31L + SEED, sc.noise * NOISE);
        float pitch = Float.isNaN(sc.pitch) ? PITCH : sc.pitch;
        FrameData fd = new FrameData();

        List<Step> steps = new ArrayList<>();
        int frames = Math.round(sc.walkM / sc.speed * FPS);
        File frameDir = new File(outDir, sc.id);
        if (dumpFrames) frameDir.mkdirs();
        for (int f = 0; f <= frames; f++) {
            float t = f / FPS;
            float walked = sc.speed * t;
            // natural sway of a walking person: height bob, pitch nod, small yaw/roll wobble
            float bob = 0.02f * (float) Math.sin(2 * Math.PI * 1.8 * t);
            float nod = 2f * (float) Math.sin(2 * Math.PI * 1.8 * t + 1);
            float wob = 3f * (float) Math.sin(2 * Math.PI * 0.9 * t);
            float roll = 2f * (float) Math.sin(2 * Math.PI * 0.9 * t + 0.5);
            double yaw = Math.toRadians(sc.yaw);
            float x = sc.startX + (float) Math.sin(yaw) * walked;
            float z = sc.startZ - (float) Math.cos(yaw) * walked;
            float d = sc.dist.apply(new float[]{x, z});
            if (d < sc.stopAtDist) break;

            cam.render(sc.room, x, CAM_H + bob, z, sc.yaw + wob, pitch + nod, roll, fd);
            fakeNow = 1_000_000L + Math.round(t * 1000);

            // same pipeline as MainActivity.analyse() (minus YOLO labels and the belt)
            Scene scene = finder.process(fd);
            if (scene.hasPose && map.isReady()) {
                PathPlanner.Plan plan = planner.plan(map, scene.camX, scene.camZ, scene.fwdX, scene.fwdZ,
                        scene.centreBlocked ? (scene.nearestLateralM > 0 ? -1 : 1) : 0);
                scene.hasPlan = true;
                scene.planDeg = plan.deg;
                scene.planClearM = plan.clearM;
                scene.straightClearM = plan.straightClearM;
            }
            NavigationAdvisor.Advice a = advisor.update(scene, fakeNow);
            if (System.getenv("SIMDBG") != null && d < 1.0f)
                System.out.printf(Locale.US, "  dbg d=%.2f blk=%b near=%.2f lat=%.2f step=%b wall=%b plan=%b deg=%.0f pc=%.2f sc=%.2f L=%b R=%b drop=%b -> %s%n",
                        d, scene.centreBlocked, scene.nearestM, scene.nearestLateralM, scene.stepUp, scene.wallLike, scene.hasPlan,
                        scene.planDeg, scene.planClearM, scene.straightClearM, scene.leftFree, scene.rightFree, scene.dropOff, a.text);

            Step s = new Step();
            s.t = t; s.x = x; s.z = z; s.yaw = sc.yaw; s.dist = d;
            s.text = a.text; s.action = a.action; s.urgent = a.urgent; s.gentle = a.gentle; s.drop = a.dropOff;
            s.spoken = a.speak; s.blocked = scene.centreBlocked; s.floorSeen = scene.floorMeasured;
            s.nearest = scene.nearestM;
            s.dropRaw = scene.dropOff; s.dropM = scene.dropM; s.floorBands = scene.floorBandsSeen;
            steps.add(s);
            if (dumpFrames) writeFrame(new File(frameDir, String.format(Locale.US, "d%04d.pgm", f)), fd, scene);
        }
        return steps;
    }

    /** Depth image (near = bright) with obstacle / drop points marked, for the video. */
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

    static void sweep() throws IOException {
        float[] heights = {1.15f, 1.30f, 1.45f}, pitches = {32f, 40f, 50f}, noises = {1f, 1.6f};
        java.util.Map<String, int[]> tally = new java.util.LinkedHashMap<>();
        java.util.Map<String, String> example = new java.util.HashMap<>();
        int runs = 0;
        for (float h : heights) for (float p : pitches) for (float nz : noises) for (long seed = 1; seed <= 2; seed++) {
            CAM_H = h; PITCH = p; NOISE = nz; SEED = seed; runs++;
            for (Scenario sc : scenarios()) {
                List<Step> steps = run(sc, new File("build/sim-sweep"), false);
                int[] t = tally.computeIfAbsent(sc.id, k -> new int[2]);
                t[1]++;
                boolean ok = true;
                for (Check c : sc.checks) {
                    String why = c.eval(steps);
                    if (why != null) {
                        ok = false;
                        example.putIfAbsent(sc.id, String.format(Locale.US, "h=%.2f pitch=%.0f noise=%.1f: %s: %s", h, p, nz, c.name(), why));
                    }
                }
                if (ok) t[0]++;
            }
        }
        System.out.println("Robustness sweep: " + runs + " body/phone/noise variants per scenario");
        for (java.util.Map.Entry<String, int[]> e : tally.entrySet()) {
            int[] t = e.getValue();
            System.out.printf(Locale.US, "%-22s %3d/%d pass%s%n", e.getKey(), t[0], t[1],
                    t[0] == t[1] ? "" : "   e.g. " + example.get(e.getKey()));
        }
    }

    public static void main(String[] args) throws IOException {
        if (args.length > 0 && args[0].equals("sweep")) { sweep(); return; }
        if (System.getenv("SIM_H") != null) CAM_H = Float.parseFloat(System.getenv("SIM_H"));
        if (System.getenv("SIM_PITCH") != null) PITCH = Float.parseFloat(System.getenv("SIM_PITCH"));
        if (System.getenv("SIM_NOISE") != null) NOISE = Float.parseFloat(System.getenv("SIM_NOISE"));
        if (System.getenv("SIM_SEED") != null) SEED = Long.parseLong(System.getenv("SIM_SEED"));
        File out = new File(args.length > 0 ? args[0] : "sim-out");
        String filter = args.length > 1 ? args[1] : "";
        boolean frames = args.length > 2 && args[2].equals("frames");
        out.mkdirs();
        int pass = 0, fail = 0;
        StringBuilder md = new StringBuilder();
        md.append("| # | Scenario | Result | Details |\n|---|---|---|---|\n");
        try (PrintWriter rooms = new PrintWriter(new File(out, "rooms.txt"))) {
            for (Scenario sc : scenarios()) {
                if (!sc.id.contains(filter)) continue;
                List<Step> steps = run(sc, out, frames);
                List<String> fails = new ArrayList<>();
                for (Check c : sc.checks) {
                    String why = c.eval(steps);
                    if (why != null) fails.add(c.name() + ": " + why);
                }
                boolean ok = fails.isEmpty();
                if (ok) pass++; else fail++;
                System.out.printf(Locale.US, "%s %-22s %s%n", ok ? "PASS" : "FAIL", sc.id, sc.title);
                for (String why : fails) System.out.println("       - " + why);
                // timeline of what was said
                StringBuilder said = new StringBuilder();
                String last = null;
                for (Step s : steps) {
                    if (!s.text.equals(last)) {
                        said.append(String.format(Locale.US, "  t=%4.1fs dist=%5.2fm  %s%n", s.t, Float.isInfinite(s.dist) ? -1f : s.dist, s.text));
                        last = s.text;
                    }
                }
                System.out.print(said);
                md.append(String.format("| %s | %s | %s | %s |\n", sc.id.substring(0, 2), sc.title, ok ? "PASS" : "FAIL",
                        ok ? "" : String.join("; ", fails).replace("|", "/")));
                try (PrintWriter p = new PrintWriter(new File(out, sc.id + ".csv"))) {
                    p.println("t,x,z,yaw,dist,action,gentle,urgent,blocked,floorSeen,nearest,dropRaw,dropM,floorBands,text,spoken");
                    for (Step s : steps) p.printf(Locale.US, "%.2f,%.3f,%.3f,%.1f,%.3f,%s,%b,%b,%b,%b,%.2f,%b,%.2f,%d,\"%s\",\"%s\"%n",
                            s.t, s.x, s.z, s.yaw, Float.isInfinite(s.dist) ? -1f : s.dist, s.action, s.gentle, s.urgent,
                            s.blocked, s.floorSeen, Float.isInfinite(s.nearest) ? -1f : s.nearest, s.dropRaw, Float.isInfinite(s.dropM) ? -1f : s.dropM, s.floorBands, s.text, s.spoken == null ? "" : s.spoken);
                }
                rooms.println("ROOM " + sc.id + " | " + sc.title);
                for (VirtualRoom.Box b : sc.room.boxes)
                    rooms.printf(Locale.US, "%s|%.3f|%.3f|%.3f|%.3f|%.3f|%.3f|%.4f%n", b.name, b.cx, b.cy, b.cz, b.hx, b.hy, b.hz, b.yaw);
            }
        }
        System.out.printf("%n%d passed, %d failed%n", pass, fail);
        try (PrintWriter p = new PrintWriter(new File(out, "report.md"))) { p.print(md); }
    }
}
