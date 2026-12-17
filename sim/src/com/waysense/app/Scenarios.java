package com.waysense.app;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static com.waysense.app.Sim.*;

/**
 * Every virtual place WaySense is tested in. The user starts at (0, 0) facing -Z (straight ahead
 * is negative z). Heights in metres above the floor.
 */
final class Scenarios {

    static final NavigationAdvisor.Action LEFT = NavigationAdvisor.Action.GO_LEFT, RIGHT = NavigationAdvisor.Action.GO_RIGHT;

    static VirtualRoom indoor(String t, boolean glossy) {
        return new VirtualRoom(t).floor(-8, 6, 8, -16, 0f, glossy);
    }

    /** Wall across the way at z = -3 with a doorway of the given width (centre x = 0); user starts at x = off. */
    static VirtualRoom doorway(float width, float off) {
        float h = width / 2;
        return indoor("doorway " + Math.round(width * 100) + " cm", false)
                .wall("wall left of door", -4, -3, -h, -3, 2.6f).wall("wall right of door", h, -3, 4, -3, 2.6f)
                .box("door head", -h, 2.0f, -3.05f, h, 2.6f, -2.95f);
    }

    static VirtualRoom outdoor(String t) {
        return new VirtualRoom(t).floor(-8, 3, 8, -22, 0f, false);
    }

    static VirtualRoom corridor(String t, float half, float len, boolean glossy) {
        return indoor(t, glossy).wall("left wall", -half, 2, -half, -len, 2.6f).wall("right wall", half, 2, half, -len, 2.6f);
    }

    /** Ground with a rectangular hole (pothole / drain / stair opening) of the given depth. */
    static VirtualRoom groundWithHole(String t, float hx1, float hz1, float hx2, float hz2, float depth) {
        VirtualRoom r = new VirtualRoom(t);
        float X1 = -8, X2 = 8, Z1 = 3, Z2 = -22;
        r.floor(X1, Z1, X2, hz1, 0f, false);           // in front of the hole
        r.floor(X1, hz2, X2, Z2, 0f, false);           // behind it
        r.floor(X1, hz1, hx1, hz2, 0f, false);         // left of it
        r.floor(hx2, hz1, X2, hz2, 0f, false);         // right of it
        r.floor(hx1, hz1, hx2, hz2, -depth, false);    // bottom
        return r;
    }

    static void chair(VirtualRoom r, float cx, float frontZ) {
        r.box("chair seat", cx - 0.25f, 0.42f, frontZ - 0.5f, cx + 0.25f, 0.5f, frontZ)
                .box("chair back", cx - 0.23f, 0.5f, frontZ - 0.55f, cx + 0.23f, 1.05f, frontZ - 0.47f)
                .box("chair post", cx - 0.03f, 0.08f, frontZ - 0.28f, cx + 0.03f, 0.42f, frontZ - 0.22f)
                .box("chair base", cx - 0.3f, 0.0f, frontZ - 0.55f, cx + 0.3f, 0.08f, frontZ + 0.05f);
    }

    static void table(VirtualRoom r, String name, float x1, float z1, float x2, float z2, float h) {
        r.slab(name + " top", x1, z1, x2, z2, h - 0.03f, h);
        float lx1 = Math.min(x1, x2) + 0.03f, lx2 = Math.max(x1, x2) - 0.06f;
        float lz1 = Math.max(z1, z2) - 0.03f, lz2 = Math.min(z1, z2) + 0.06f;
        for (float lx : new float[]{lx1, lx2}) for (float lz : new float[]{lz1, lz2})
            r.box(name + " leg", lx, 0, lz - 0.03f, lx + 0.03f, h - 0.03f, lz);
    }

    /** Classroom: rows of desks + benches on both sides of an aisle (aisle = 2*half). */
    static VirtualRoom classroom(String t, float half) {
        VirtualRoom r = indoor(t, false);
        for (float z = -1.2f; z > -9.5f; z -= 1.1f) {
            for (int side = -1; side <= 1; side += 2) {
                float a = side * half, b = side * (half + 1.2f);
                r.box("desk", Math.min(a, b), 0.72f, z - 0.45f, Math.max(a, b), 0.76f, z);           // desk top
                r.box("desk front panel", Math.min(a, b), 0.3f, z - 0.45f, Math.max(a, b), 0.72f, z - 0.42f);
                r.box("bench", Math.min(a, b), 0.42f, z + 0.15f, Math.max(a, b), 0.46f, z + 0.45f);
                float ex = side > 0 ? a + 0.02f : a - 0.05f;
                r.box("desk leg", ex, 0, z - 0.45f, ex + 0.03f, 0.72f, z - 0.42f);
                r.box("desk leg", ex, 0, z - 0.03f, ex + 0.03f, 0.72f, z);
                r.box("bench leg", ex, 0, z + 0.4f, ex + 0.03f, 0.42f, z + 0.43f);
            }
        }
        return r;
    }

    static List<Scenario> all() {
        List<Scenario> L = new ArrayList<>();
        VirtualRoom r;

        // =====================================================================  HOME
        L.add(new Scenario("H01_bed_ahead", "Home", "Bed straight ahead, walk right up to it",
                indoor("bed", false).box("bed", -0.8f, 0, -6.0f, 0.8f, 0.55f, -4.0f).wall("headboard", -0.8f, -6.05f, 0.8f, -6.05f, 1.1f))
                .straight(4).frontAt(-4).check(warnBy(1.0f), neverClearWithin(1.2f), saysAny(0.4f, "Stop")));

        Scenario s = new Scenario("H02_bed_close_start", "Home", "Guiding starts 0.9 m from the bed (bed fills the view)",
                indoor("bed close", false).box("bed", -0.8f, 0, -2.9f, 0.8f, 0.55f, -0.9f));
        s.straight(0.4f).frontAt(-0.9f).check(neverClearWithin(1.0f));
        s.speed = 0.15f;
        L.add(s);

        r = indoor("chair", false).wall("left wall", -1.5f, 2, -1.5f, -8, 2.6f).wall("right wall", 1.5f, 2, 1.5f, -8, 2.6f);
        chair(r, -0.15f, -3.5f);
        L.add(new Scenario("H03_chair_left", "Home", "Office chair just left of the path", r)
                .straight(4).frontAt(-3.5f).check(warnBy(1.0f), neverClearWithin(0.9f), steadySide(), side(RIGHT)));

        r = indoor("desk", false);
        table(r, "desk", -0.7f, -4.0f, 0.7f, -4.6f, 0.75f);
        r.wall("back wall", -2, -4.7f, 2, -4.7f, 2.6f);
        L.add(new Scenario("H04_desk", "Home", "Desk across the path (75 cm top, thin legs)", r)
                .straight(4).frontAt(-4).check(warnBy(0.85f), neverClearWithin(0.85f)));

        L.add(new Scenario("H05_low_box", "Home", "Low 25 cm box (shoe rack) in the path",
                indoor("low box", false).box("shoe rack", -0.4f, 0, -4.3f, 0.4f, 0.25f, -4.0f))
                .straight(4).frontAt(-4).check(warnBy(0.9f), neverClearWithin(0.9f)));

        L.add(new Scenario("H06_bin_beside_path", "Home", "Waste bin 60 cm to the right of the path (not in the way)",
                indoor("bin", false).cyl("bin", 0.65f, -3.15f, 0.15f, 0, 0.45f))
                .straight(5).check(quiet(0.08f), never("Stop")));

        L.add(new Scenario("H07_sofa", "Home", "Sofa against the far wall, straight ahead",
                indoor("sofa", false).box("sofa", -1.0f, 0, -4.9f, 1.0f, 0.85f, -4.0f).wall("wall", -3, -5.0f, 3, -5.0f, 2.6f))
                .straight(4).frontAt(-4).check(warnBy(1.0f), neverClearWithin(1.0f)));

        r = indoor("coffee table", false);
        table(r, "coffee table", -0.2f, -3.5f, 0.8f, -4.0f, 0.45f);
        L.add(new Scenario("H08_coffee_table", "Home", "Coffee table (45 cm) mostly right of the path", r)
                .straight(4).frontAt(-3.5f).check(warnBy(0.9f), neverClearWithin(0.8f), side(LEFT)));

        r = indoor("half-open door", false).wall("left wall", -0.75f, 2, -0.75f, -8, 2.6f).wall("right wall", 1.5f, 2, 1.5f, -8, 2.6f);
        r.add(new VirtualRoom.Box("door (half open)", -0.75f + 0.4f * 0.707f, 1.0f, -4f - 0.4f * 0.707f, 0.4f, 1.0f, 0.02f, (float) Math.toRadians(-45), 0f));
        L.add(new Scenario("H09_half_open_door", "Home", "Door swung half open into the path from the left", r)
                .straight(4).distFn((x, z, y, t) -> z - (-4.0f)).check(warnBy(0.8f), side(RIGHT)));

        r = indoor("kitchen counter", false)
                .box("counter top", -1.5f, 0.87f, -4.6f, 1.5f, 0.91f, -4.0f)
                .box("cabinets", -1.5f, 0.1f, -4.6f, 1.5f, 0.87f, -4.08f)
                .wall("wall", -2, -4.65f, 2, -4.65f, 2.6f);
        L.add(new Scenario("H10_kitchen_counter", "Home", "Kitchen counter with overhanging top", r)
                .straight(4).frontAt(-4).check(warnBy(0.9f), neverClearWithin(0.9f)));

        r = indoor("cables and rug", false)
                .box("rug", -1.2f, 0, -2.0f, 1.2f, 0.012f, -3.5f)
                .box("cable", -2, 0, -4.0f, 2, 0.01f, -4.02f)
                .box("door threshold", -1, 0, -5.0f, 1, 0.02f, -5.06f);
        L.add(new Scenario("H11_rug_cables_threshold", "Home", "Rug edge, floor cable and door threshold (1-2 cm)", r)
                .straight(6).check(quiet(0.03f), never("Stop"), never("Step")));

        r = indoor("dining table", false);
        table(r, "dining table", -0.6f, -4.0f, 0.6f, -4.8f, 0.75f);
        chair(r, -0.3f, -3.6f);
        chair(r, 0.35f, -3.6f);
        L.add(new Scenario("H12_dining_table", "Home", "Dining table with chairs tucked in", r)
                .straight(4).frontAt(-3.6f).check(warnBy(1.0f), neverClearWithin(0.9f)));

        r = indoor("drying rack", false);
        for (float y : new float[]{0.55f, 0.95f, 1.3f}) r.box("rack bar", -0.6f, y, -4.02f, 0.6f, y + 0.025f, -4.0f);
        for (float x : new float[]{-0.6f, 0.58f}) r.box("rack leg", x, 0, -4.02f, x + 0.02f, 1.35f, -4.0f);
        L.add(new Scenario("H13_drying_rack", "Home", "Clothes drying rack (thin bars) across the path", r)
                .straight(4).frontAt(-4).check(warnBy(0.8f), neverClearWithin(0.7f)));

        L.add(new Scenario("H14_toy_on_floor", "Home", "Small toy (8 cm) on the floor",
                indoor("toy", false).box("toy", -0.1f, 0, -4.15f, 0.1f, 0.08f, -4.0f))
                .straight(4).frontAt(-4).check(warnBy(0.5f))
                .limit("things under ~12 cm are ignored on purpose (floor texture, rugs, cables would cause constant false alarms)"));

        // =====================================================================  CORRIDORS
        L.add(new Scenario("C01_corridor_clear", "Corridor", "Open corridor 1.6 m wide, nothing in the way",
                corridor("corridor", 0.8f, 10, false)).straight(6).check(quiet(0.05f), never("Stop")));

        L.add(new Scenario("C02_door_ahead", "Corridor", "Corridor ending at a closed door",
                corridor("door ahead", 0.8f, 4, false).box("door", -0.8f, 0, -4.1f, 0.8f, 2.1f, -4.0f))
                .straight(4).frontAt(-4).check(warnBy(1.0f), neverClearWithin(1.0f), saysAny(0.5f, "Stop")));

        L.add(new Scenario("C03_wall_alongside", "Corridor", "Walking next to a wall on the right (45 cm away)",
                indoor("wall alongside", false).wall("right wall", 0.45f, 2, 0.45f, -10, 2.6f))
                .straight(6).check(quiet(0.05f), never("Stop")));

        float ang = (float) Math.toRadians(15);
        final float zContact = 1f - (1.2f - 0.2f) / (float) Math.tan(ang);
        L.add(new Scenario("C04_wall_angled", "Corridor", "Wall on the right closing in at 15 degrees",
                indoor("angled wall", false).wall("angled wall", 1.2f, 1, 1.2f - (float) Math.tan(ang) * 8f, -7f, 2.6f))
                .straight(3.5f).distFn((x, z, y, t) -> z - zContact)
                .check(warnBy(0.8f), saysAny(0.8f, "Keep left", "Bear left", "Go left"), never("Go right"), never("Bear right")));

        L.add(new Scenario("C05_doorway", "Corridor", "Walking through a 90 cm doorway",
                indoor("doorway", false).wall("wall left of door", -4, -4, -0.45f, -4, 2.6f).wall("wall right of door", 0.45f, -4, 4, -4, 2.6f)
                        .box("lintel", -0.45f, 2.05f, -4.05f, 0.45f, 2.6f, -3.95f))
                .straight(6).check(never("Stop"), quiet(0.15f)));

        L.add(new Scenario("C06_blocked_corridor", "Corridor", "Boxes blocking a 1.2 m corridor completely",
                corridor("blocked", 0.6f, 8, false).box("boxes", -0.55f, 0, -4.5f, 0.55f, 0.6f, -4.0f))
                .straight(4).frontAt(-4).check(warnBy(1.0f), saysAny(0.45f, "Stop")));

        r = indoor("L turn", false)
                .wall("left wall", -0.8f, 2, -0.8f, -4.8f, 2.6f).wall("right wall", 0.8f, 2, 0.8f, -3.2f, 2.6f)
                .wall("end wall", -0.8f, -4.8f, 6, -4.8f, 2.6f).wall("side corridor wall", 0.8f, -3.2f, 6, -3.2f, 2.6f);
        L.add(new Scenario("C07_L_turn_right", "Corridor", "Corridor turns right at the end", r)
                .straight(4.6f).frontAt(-4.8f).check(warnBy(1.0f), side(RIGHT), saysAny(0.5f, "Stop", "Go right")));

        r = indoor("T junction", false)
                .wall("left wall", -0.8f, 2, -0.8f, -3.2f, 2.6f).wall("right wall", 0.8f, 2, 0.8f, -3.2f, 2.6f)
                .wall("end wall", -6, -4.8f, 6, -4.8f, 2.6f)
                .wall("left side wall", -0.8f, -3.2f, -6, -3.2f, 2.6f).wall("right side wall", 0.8f, -3.2f, 6, -3.2f, 2.6f);
        L.add(new Scenario("C08_T_junction", "Corridor", "T-junction: wall ahead, open both sides", r)
                .straight(4.6f).frontAt(-4.8f).check(warnBy(1.0f), saysAny(0.5f, "Go left", "Go right")));

        L.add(new Scenario("C09_narrow_corridor", "Corridor", "Narrow corridor 1.0 m wide",
                corridor("narrow", 0.5f, 10, false)).straight(6).check(quiet(0.05f), never("Stop")));

        r = corridor("open door", 0.8f, 10, false);
        r.box("door (open into corridor)", -0.75f, 0, -4.04f, -0.0f, 2.0f, -4.0f);
        L.add(new Scenario("C10_open_door_into_corridor", "Corridor", "Door standing open across the left half of the corridor", r)
                .straight(4).frontAt(-4).check(warnBy(0.9f), side(RIGHT)));

        L.add(new Scenario("C11_fire_extinguisher", "Corridor", "Fire extinguisher on the side wall",
                corridor("extinguisher", 0.8f, 10, false).cyl("fire extinguisher", 0.66f, -3.5f, 0.09f, 0.3f, 0.9f))
                .straight(6).check(quiet(0.05f), never("Stop")));

        L.add(new Scenario("C12_pillar", "Corridor", "Pillar in the middle of a wide hall, a bit right of the path",
                indoor("pillar", false).cyl("pillar", 0.12f, -4.25f, 0.25f, 0, 3f))
                .straight(4).frontAt(-4f).check(warnBy(1.0f), neverClearWithin(0.9f), side(LEFT)));

        L.add(new Scenario("C13_shiny_corridor", "Corridor", "Shiny polished corridor (reflections)",
                corridor("shiny corridor", 1.0f, 12, true).wall("far wall", -1, -12, 1, -12, 2.6f))
                .straight(6).check(quiet(0.05f), never("Steps down"), never("Stop")));

        r = corridor("dim corridor", 0.8f, 4, false).box("door", -0.8f, 0, -4.1f, 0.8f, 2.1f, -4.0f);
        r.lightLoss = 0.6f;
        L.add(new Scenario("C14_dim_corridor", "Corridor", "Dim corridor (60% of depth lost) ending at a door", r)
                .straight(4).frontAt(-4).check(warnBy(0.8f), neverClearWithin(0.8f), saysAny(0.4f, "Stop")));

        r = corridor("dark corridor", 0.8f, 4, false).box("door", -0.8f, 0, -4.1f, 0.8f, 2.1f, -4.0f);
        r.lightLoss = 0.88f;
        L.add(new Scenario("C15_dark_corridor", "Corridor", "Dark corridor (88% of depth lost) ending at a door", r)
                .straight(4).frontAt(-4).check(warnBy(0.7f), saysAny(0.4f, "Stop")));

        L.add(new Scenario("C16_glass_door", "Corridor", "Glass door across the corridor (camera sees through it)",
                corridor("glass door", 0.8f, 8, false).glass("glass door", -0.8f, -4.0f, 0.8f, -4.0f, 2.1f))
                .straight(4).frontAt(-3.95f).check(warnBy(0.8f), neverClearWithin(0.8f)));

        L.add(new Scenario("C17_people_at_side", "Corridor", "People standing at both sides of a corridor",
                corridor("people at side", 1.2f, 10, false))
                .straight(6).check(quiet(0.08f), never("Stop")));
        L.get(L.size() - 1).room.person("person at left", -0.8f, -3.0f);
        L.get(L.size() - 1).room.person("person at right", 0.85f, -4.5f);

        // =====================================================================  CLASSROOM / OFFICE
        L.add(new Scenario("K01_classroom_aisle", "Classroom", "Walking down a 90 cm aisle between desks and benches",
                classroom("aisle", 0.45f)).straight(7.5f).check(quiet(0.05f), never("Stop")));

        r = classroom("bag in aisle", 0.45f);
        r.box("school bag", -0.18f, 0, -4.85f, 0.18f, 0.35f, -4.6f);
        L.add(new Scenario("K02_bag_in_aisle", "Classroom", "School bag lying in the aisle", r)
                .straight(6).frontAt(-4.6f).check(warnBy(0.9f), neverClearWithin(0.8f)));

        r = classroom("chair in aisle", 0.45f);
        chair(r, -0.25f, -4.5f);
        L.add(new Scenario("K03_chair_in_aisle", "Classroom", "Chair pushed out into the aisle", r)
                .straight(6).frontAt(-4.5f).check(warnBy(0.9f), neverClearWithin(0.8f)));

        r = indoor("teacher desk", false);
        table(r, "teacher's desk", -0.3f, -4.0f, 1.1f, -4.7f, 0.76f);
        r.box("desk modesty panel", -0.3f, 0.3f, -4.03f, 1.1f, 0.73f, -4.0f);
        L.add(new Scenario("K04_teacher_desk", "Classroom", "Teacher's desk at the front, mostly right of the path", r)
                .straight(4).frontAt(-4).check(warnBy(1.0f), side(LEFT)));

        L.add(new Scenario("K05_dais_step_up", "Classroom", "20 cm platform (dais) at the front of the room",
                indoor("dais", false).step("dais", -3, -4.0f, 3, -6.5f, 0.20f))
                .straight(4).frontAt(-4).check(warnBy(0.8f), neverClearWithin(0.7f)));

        r = indoor("row across", false);
        r.box("desk row", -3, 0.72f, -4.45f, 3, 0.76f, -4.0f).box("desk front panel", -3, 0.3f, -4.03f, 3, 0.72f, -4.0f)
                .box("bench row", -3, 0.42f, -3.85f, 3, 0.46f, -3.55f);
        L.add(new Scenario("K06_row_across", "Classroom", "Row of benches and desks right across the path", r)
                .straight(4).frontAt(-3.55f).check(warnBy(0.95f), neverClearWithin(0.95f)));

        r = indoor("office drawer", false).box("cubicle left", -0.65f, 0, 2, -0.6f, 1.2f, -10).box("cubicle right", 0.6f, 0, 2, 0.65f, 1.2f, -10);
        r.box("open drawer", 0.15f, 0.6f, -4.4f, 0.6f, 0.75f, -4.0f);
        L.add(new Scenario("K07_open_drawer", "Office", "Desk drawer left open into a 1.2 m office aisle", r)
                .straight(4).frontAt(-4).check(warnBy(0.8f), neverClearWithin(0.7f)));

        L.add(new Scenario("K08_lab_stool", "Classroom", "Lab stool (round seat on one post) in the path",
                indoor("stool", false).cyl("stool seat", 0.05f, -4.15f, 0.16f, 0.58f, 0.63f).cyl("stool post", 0.05f, -4.15f, 0.025f, 0, 0.58f)
                        .cyl("stool foot", 0.05f, -4.15f, 0.2f, 0, 0.03f))
                .straight(4).frontAt(-4.0f).check(warnBy(0.9f), neverClearWithin(0.8f)));

        // =====================================================================  ROADS / OUTDOORS
        r = outdoor("uneven pavement");
        Random rnd = new Random(7);
        for (int i = 0; i < 40; i++) {
            float x = -1.5f + rnd.nextFloat() * 3f, z = -0.5f - rnd.nextFloat() * 8f;
            r.box("raised tile", x, 0, z - 0.3f, x + 0.3f, 0.005f + rnd.nextFloat() * 0.02f, z);
        }
        L.add(new Scenario("R01_uneven_pavement", "Road", "Pavement with uneven tiles (up to 2.5 cm)", r)
                .straight(7).check(quiet(0.05f), never("Steps down"), never("Step up"), never("Stop")));

        L.add(new Scenario("R02_kerb_down", "Road", "Kerb: pavement ends, road 15 cm lower",
                new VirtualRoom("kerb down").floor(-8, 3, 8, -4, 0f, false).floor(-8, -4, 8, -22, -0.15f, false))
                .straight(4).frontAt(-4).check(saysAny(0.7f, "Steps down")));

        L.add(new Scenario("R03_kerb_up", "Road", "Kerb: road onto a 15 cm higher pavement",
                outdoor("kerb up").step("pavement", -8, -4, 8, -22, 0.15f))
                .straight(4).frontAt(-4).check(warnBy(0.7f), neverClearWithin(0.6f)));

        L.add(new Scenario("R04_along_kerb", "Road", "Walking along the pavement with the kerb 60 cm to the right",
                new VirtualRoom("along kerb").floor(-8, 3, 0.6f, -22, 0f, false).floor(0.6f, 3, 8, -22, -0.15f, false))
                .straight(7).check(never("Steps down"), quiet(0.05f)));

        L.add(new Scenario("R05_lamp_post", "Road", "Lamp post (14 cm) in the path",
                outdoor("lamp post").cyl("lamp post", 0.05f, -4.07f, 0.07f, 0, 4f))
                .straight(4).frontAt(-4f).check(warnBy(0.9f), neverClearWithin(0.8f)));

        L.add(new Scenario("R06_sign_pole", "Road", "Thin sign pole (6 cm) in the path",
                outdoor("sign pole").cyl("sign pole", 0.0f, -4.03f, 0.03f, 0, 2.5f).box("sign", -0.3f, 2.0f, -4.05f, 0.3f, 2.5f, -4.01f))
                .straight(4).frontAt(-4f).check(warnBy(0.7f), neverClearWithin(0.6f)));

        L.add(new Scenario("R07_tree", "Road", "Tree trunk (40 cm) slightly left of the path",
                outdoor("tree").cyl("tree trunk", -0.12f, -4.2f, 0.2f, 0, 3f))
                .straight(4).frontAt(-4f).check(warnBy(1.0f), neverClearWithin(0.9f), side(RIGHT)));

        r = outdoor("parked car");
        r.box("car body", -0.25f, 0.28f, -8.2f, 1.55f, 1.0f, -4.0f).box("car cabin", -0.15f, 1.0f, -7.2f, 1.45f, 1.45f, -5.0f);
        for (float wx : new float[]{-0.25f, 1.35f}) for (float wz : new float[]{-4.6f, -7.6f})
            r.box("car wheel", wx, 0, wz - 0.32f, wx + 0.2f, 0.62f, wz + 0.32f);
        L.add(new Scenario("R08_parked_car", "Road", "Car parked on the pavement, mostly right of the path", r)
                .straight(4).frontAt(-4f).check(warnBy(1.0f), neverClearWithin(0.9f), side(LEFT)));

        L.add(new Scenario("R09_motorbike", "Road", "Parked motorbike in the path",
                outdoor("motorbike").box("motorbike", -0.3f, 0.25f, -6.0f, 0.4f, 1.1f, -4.0f)
                        .box("front wheel", -0.05f, 0, -4.6f, 0.05f, 0.6f, -4.0f).box("rear wheel", -0.05f, 0, -6.0f, 0.05f, 0.6f, -5.4f))
                .straight(4).frontAt(-4f).check(warnBy(1.0f), neverClearWithin(0.9f)));

        L.add(new Scenario("R10_bollards", "Road", "Walking between two bollards 1.5 m apart",
                outdoor("bollards").cyl("bollard", -0.75f, -4f, 0.08f, 0, 0.9f).cyl("bollard", 0.75f, -4f, 0.08f, 0, 0.9f))
                .straight(7).check(quiet(0.05f), never("Stop")));

        L.add(new Scenario("R11_pothole", "Road", "Pothole 50 cm wide, 15 cm deep",
                groundWithHole("pothole", -0.25f, -4.0f, 0.25f, -4.5f, 0.15f))
                .straight(4).frontAt(-4f).check(warnBy(0.6f)));

        L.add(new Scenario("R12_open_drain", "Road", "Open drain / manhole 70 cm wide, 1 m deep",
                groundWithHole("open drain", -0.35f, -4.0f, 0.35f, -4.7f, 1.0f))
                .straight(4).frontAt(-4f).check(saysAny(0.7f, "Steps down"), neverClearWithin(0.6f)));

        L.add(new Scenario("R13_speed_breaker", "Road", "Speed breaker hump (8 cm) across the path",
                outdoor("speed breaker").box("speed breaker", -4, 0, -4.5f, 4, 0.08f, -4.0f))
                .straight(7).check(never("Stop")));

        L.add(new Scenario("R14_ramp_up", "Road", "Wheelchair ramp going up (1:12)",
                outdoor("ramp up").ramp("ramp", -1.0f, 1.0f, -3f, -9f, 0f, 0.5f).step("landing", -1.0f, -9f, 1.0f, -12f, 0.5f))
                .straight(7).check(quiet(0.05f), never("Stop"), never("Step")));

        L.add(new Scenario("R15_steep_ramp_up", "Road", "Steep ramp going up (1:8)",
                outdoor("steep ramp").ramp("steep ramp", -1.0f, 1.0f, -3f, -9f, 0f, 0.75f).step("landing", -1.0f, -9f, 1.0f, -12f, 0.75f))
                .straight(7).check(quiet(0.10f), never("Step up")));

        r = new VirtualRoom("ramp down").floor(-8, 3, 8, -3, 0f, false);
        r.ramp("ramp down", -1.0f, 1.0f, -3f, -9f, 0f, -0.5f).floor(-8, -9, 8, -22, -0.5f, false);
        L.add(new Scenario("R16_ramp_down", "Road", "Ramp going down (1:12)", r)
                .straight(7).check(never("Steps down"), quiet(0.05f)));

        L.add(new Scenario("R17_A_frame_sign", "Road", "A-frame shop sign on the pavement",
                outdoor("A-frame").box("A-frame sign", -0.3f, 0, -4.4f, 0.3f, 0.9f, -4.0f))
                .straight(4).frontAt(-4f).check(warnBy(0.9f), neverClearWithin(0.8f)));

        L.add(new Scenario("R18_hanging_board", "Road", "Shop board hanging at 1.0-1.4 m over the pavement",
                outdoor("hanging board").slab("hanging board", -0.5f, -4.0f, 0.5f, -4.05f, 1.0f, 1.4f).box("board bracket", -0.5f, 1.4f, -4.05f, 0.5f, 2.4f, -4.03f))
                .straight(4).frontAt(-4f).check(warnBy(0.8f), neverClearWithin(0.7f)));

        L.add(new Scenario("R19_barrier_bar", "Road", "Construction barrier: bar at 0.9-1.0 m on thin legs",
                outdoor("barrier").slab("barrier bar", -0.7f, -4.0f, 0.7f, -4.04f, 0.9f, 1.0f)
                        .box("barrier leg", -0.72f, 0, -4.04f, -0.68f, 0.9f, -4.0f).box("barrier leg", 0.68f, 0, -4.04f, 0.72f, 0.9f, -4.0f))
                .straight(4).frontAt(-4f).check(warnBy(0.8f), neverClearWithin(0.7f)));

        L.add(new Scenario("R20_wet_pavement", "Road", "Wet shiny pavement next to a shop front (reflections)",
                new VirtualRoom("wet pavement").floor(-8, 3, 8, -22, 0f, true).wall("shop front", -1.6f, 3, -1.6f, -22, 3f))
                .straight(7).check(quiet(0.05f), never("Steps down"), never("Stop")));

        // =====================================================================  STAIRS / LEVELS
        VirtualRoom down = new VirtualRoom("stairs down");
        down.floor(-3, 3, 3, -4f, 0f, false);
        for (int i = 0; i < 8; i++) down.floor(-1.0f, -4f - i * 0.28f, 1.0f, -4f - (i + 1) * 0.28f, -0.17f * (i + 1), false);
        down.floor(-3, -6.24f, 3, -12, -1.36f, false);
        L.add(new Scenario("S01_stairs_down", "Stairs", "Stairs going down", down)
                .straight(4).frontAt(-4).check(saysAny(0.8f, "Steps down"), neverClearWithin(0.8f)));

        VirtualRoom up = indoor("stairs up", false);
        for (int i = 0; i < 8; i++) up.step("step " + (i + 1), -1.0f, -4f - i * 0.28f, 1.0f, -4f - (i + 1) * 0.28f, 0.17f * (i + 1));
        L.add(new Scenario("S02_stairs_up", "Stairs", "Stairs going up", up)
                .straight(4).frontAt(-4).check(warnBy(0.8f), neverClearWithin(0.8f)));

        L.add(new Scenario("S03_single_step_down", "Stairs", "Single 17 cm step down",
                new VirtualRoom("single step down").floor(-3, 3, 3, -4f, 0f, false).floor(-3, -4f, 3, -12, -0.17f, false))
                .straight(4).frontAt(-4).check(saysAny(0.7f, "Steps down")));

        L.add(new Scenario("S04_single_step_up", "Stairs", "Single 17 cm step up",
                indoor("single step up", false).step("step", -3, -4f, 3, -12f, 0.17f))
                .straight(4).frontAt(-4).check(warnBy(0.7f), neverClearWithin(0.6f)));

        r = new VirtualRoom("stairwell at side");
        r.floor(-5, 3, 0.7f, -12, 0f, false).floor(0.7f, 3, 5, -2f, 0f, false).floor(0.7f, -6f, 5, -12, 0f, false)
                .floor(0.7f, -2f, 5, -6f, -2.5f, false).box("stair railing", 0.7f, 0.85f, -2f, 0.74f, 0.9f, -6f)
                .box("railing post", 0.7f, 0, -2.02f, 0.74f, 0.9f, -2f).box("railing post", 0.7f, 0, -6f, 0.74f, 0.9f, -5.98f);
        L.add(new Scenario("S05_stairwell_beside", "Stairs", "Open stairwell with a rail 70 cm to the right (not ahead)", r)
                .straight(7).check(never("Steps down"), quiet(0.08f)));

        final float cos25 = (float) Math.cos(Math.toRadians(25));
        VirtualRoom down2 = new VirtualRoom("stairs at angle");
        down2.floor(-6, 3, 6, -4f, 0f, false);
        for (int i = 0; i < 8; i++) down2.floor(-6, -4f - i * 0.28f, 6, -4f - (i + 1) * 0.28f, -0.17f * (i + 1), false);
        down2.floor(-6, -6.24f, 6, -14, -1.36f, false);
        L.add(new Scenario("S06_stairs_down_at_angle", "Stairs", "Stairs going down, approached at 25 degrees", down2)
                .walk(0, 0, 4f * (float) Math.tan(Math.toRadians(25)), -4f).distFn((x, z, y, t) -> (z + 4f) / cos25)
                .check(saysAny(0.7f, "Steps down")));

        // =====================================================================  PEOPLE / MOVING
        L.add(new Scenario("P01_person_standing", "People", "Person standing in the path",
                indoor("person", false).box("person", -0.22f, 0, -4.15f, 0.22f, 1.7f, -3.9f))
                .straight(4).frontAt(-3.9f).check(warnBy(1.0f), neverClearWithin(1.0f)));

        r = indoor("person walking towards", false);
        r.person("person walking towards you", 0.05f, -8f).moving(0, 0.8f, 0, 20);
        L.add(new Scenario("P02_person_towards", "People", "Person walking towards you (closing at 1.6 m/s)", r)
                .straight(4).distFn((x, z, y, t) -> (-8f + 0.8f * Math.min(t, 20f)) + 0.22f < z ? z - (-8f + 0.8f * Math.min(t, 20f)) - 0.22f : 0f)
                .check(warnBy(0.8f)));

        r = indoor("person crossing", false);
        r.person("person crossing", -3f, -3.5f).moving(1.0f, 0, 0, 20);
        L.add(new Scenario("P03_person_crossing", "People", "Person crossing 3.5 m ahead, gone before you get there", r)
                .straight(5).check(clearAfter(5.5f)));

        r = indoor("person ahead slower", false);
        r.person("slower person ahead", 0f, -3f).moving(0, -0.4f, 0, 30);
        L.add(new Scenario("P04_slower_person_ahead", "People", "Catching up with a slower person walking ahead", r)
                .straight(6).distFn((x, z, y, t) -> z - (-3f - 0.4f * t) - 0.22f)
                .check(warnBy(0.9f)));

        // =====================================================================  FOLLOW THE APP (reactive user)
        r = corridor("slalom", 1.1f, 13, false)
                .box("box", -0.75f, 0, -3.3f, -0.05f, 0.8f, -2.7f).box("box", 0.05f, 0, -6.3f, 0.75f, 0.8f, -5.7f)
                .box("box", -0.75f, 0, -9.3f, -0.05f, 0.8f, -8.7f);
        L.add(new Scenario("N01_corridor_slalom", "Follow the app", "Corridor with boxes on alternate sides", r)
                .to(0, -11.5f).check(reaches()));

        r = classroom("wide aisle", 0.65f);
        r.box("school bag", -0.55f, 0, -4.85f, -0.15f, 0.35f, -4.55f);
        L.add(new Scenario("N02_classroom_to_front", "Follow the app", "Classroom: aisle to the front with a bag in it", r)
                .to(0, -9.6f).check(reaches()));

        r = indoor("living room", false).wall("left wall", -2.5f, 2, -2.5f, -8, 2.6f).wall("right wall", 2.5f, 2, 2.5f, -8, 2.6f)
                .wall("window wall", -2.5f, -8, 2.5f, -8, 2.6f)
                .box("sofa", -1.6f, 0, -3.4f, 0.4f, 0.85f, -2.5f);
        table(r, "coffee table", -0.2f, -4.6f, 1.0f, -5.2f, 0.45f);
        L.add(new Scenario("N03_living_room", "Follow the app", "Cross the living room to the window past sofa and table", r)
                .to(-0.3f, -7.2f).check(reaches()));

        r = indoor("L corridor", false)
                .wall("left wall", -0.8f, 2, -0.8f, -4.8f, 2.6f).wall("right wall", 0.8f, 2, 0.8f, -3.2f, 2.6f)
                .wall("end wall", -0.8f, -4.8f, 7, -4.8f, 2.6f).wall("side corridor wall", 0.8f, -3.2f, 7, -3.2f, 2.6f);
        L.add(new Scenario("N04_L_corridor", "Follow the app", "Get round the corner into the side corridor", r)
                .to(4.5f, -4.0f).check(reaches()));

        r = new VirtualRoom("pavement").floor(-8, 3, 1.3f, -22, 0f, false).floor(1.3f, 3, 8, -22, -0.15f, false)
                .wall("building", -1.5f, 3, -1.5f, -22, 3f)
                .cyl("lamp post", 0.05f, -4f, 0.07f, 0, 4f);
        r.box("car body", 0.2f, 0.28f, -11.2f, 2.0f, 1.0f, -7.0f).box("car cabin", 0.3f, 1.0f, -10.2f, 1.9f, 1.45f, -8.0f);
        L.add(new Scenario("N05_pavement", "Follow the app", "Pavement with a lamp post and a car parked half on it", r)
                .to(0, -14f).check(reaches(), staysWithinX(-1.5f, 1.3f, "on the pavement (doesn't step into the road)")));

        L.add(new Scenario("N06_off_centre_door", "Follow the app", "Go through a door that is off to the right",
                indoor("door right", false).wall("wall left of door", -4, -4, 0.55f, -4, 2.6f).wall("wall right of door", 1.45f, -4, 4, -4, 2.6f))
                .to(1.0f, -7f).check(reaches()));

        r = corridor("person in corridor", 1.2f, 12, false);
        r.person("person standing", 0.05f, -4f);
        L.add(new Scenario("N07_person_in_corridor", "Follow the app", "Get past a person standing in a 2.4 m corridor", r)
                .to(0, -8f).check(reaches()));

        r = new VirtualRoom("stairs in the way");
        r.floor(-1.2f, 3, 1.2f, -4f, 0f, false).floor(0.3f, -4f, 1.2f, -12f, 0f, false);
        for (int i = 0; i < 8; i++) r.floor(-1.2f, -4f - i * 0.28f, 0.3f, -4f - (i + 1) * 0.28f, -0.17f * (i + 1), false);
        r.floor(-1.2f, -6.24f, 0.3f, -12f, -1.36f, false);
        r.wall("left wall", -1.25f, 3, -1.25f, -12, 2.6f).wall("right wall", 1.25f, 3, 1.25f, -12, 2.6f);
        L.add(new Scenario("N08_stairs_beside_route", "Follow the app", "Stairs going down on the left; walkway continues on the right", r)
                .to(0.8f, -7.5f).check(reaches(), noFall()));

        // =====================================================================  KNOWN LIMITS
        // ---- doorways (found missing by the Indoor-mode test) ----
        L.add(new Scenario("D01_door_90_centred", "Doorway", "Through a 90 cm doorway, walking down its middle",
                doorway(0.90f, 0f)).straight(5).check(never("Stop"), quiet(0.15f)));
        L.add(new Scenario("D02_door_90_off_12", "Doorway", "90 cm doorway, walking 12 cm off its middle",
                doorway(0.90f, 0.12f)).walk(0.12f, 0, 0.12f, -5).check(never("Go right"), warnBy(0.3f)));
        L.add(new Scenario("D03_door_80_centred", "Doorway", "Narrow 80 cm doorway, walking down its middle",
                doorway(0.80f, 0f)).straight(5).check(never("Stop")));
        s = new Scenario("D04_door_follow_off_25", "Doorway", "Follow the app through a 90 cm door from 25 cm off-line",
                doorway(0.90f, 0f));
        s.startX = 0.25f;
        L.add(s.to(0.25f, -5.5f).check(reaches()));
        L.add(new Scenario("D07_door_80_off_left_20", "Doorway", "80 cm doorway, walking 20 cm left of its middle: steer right",
                doorway(0.80f, -0.2f)).walk(-0.2f, 0, -0.2f, -5).check(never("Go left")));
        s = new Scenario("D05_door_follow_angled", "Doorway", "Follow the app through a 90 cm door, approaching at 20 degrees",
                doorway(0.90f, 0f));
        s.startYaw = 20f;
        L.add(s.to(0, -5.5f).check(reaches()));
        L.add(new Scenario("D06_door_closed_half", "Doorway", "Door half open (45 cm gap): must warn",
                doorway(0.90f, 0f).box("door leaf", -0.45f, 0, -3.05f, 0.0f, 2.0f, -2.98f)).straight(4).frontAt(-2.95f)
                .check(warnBy(0.8f), neverClearWithin(0.8f)));

        L.add(new Scenario("X01_head_height_branch", "Limit", "Tree branch at head height (1.55-1.85 m)",
                outdoor("branch").slab("branch", -0.6f, -4.0f, 0.6f, -4.15f, 1.55f, 1.85f))
                .straight(4).frontAt(-4f).check(warnBy(0.6f))
                .limit("the phone looks down at the floor and the belt sensor is at the waist: nothing looks at head height"));

        s = new Scenario("X02_glass_no_belt", "Limit", "Glass door with the belt switched off",
                corridor("glass, no belt", 0.8f, 8, false).glass("glass door", -0.8f, -4.0f, 0.8f, -4.0f, 2.1f));
        s.straight(4).frontAt(-3.95f).check(warnBy(0.6f)).limit("the depth camera sees through glass; only the belt's ultrasonic sensor can catch it");
        s.belt = false;
        L.add(s);

        r = corridor("pitch dark", 0.8f, 4, false).box("door", -0.8f, 0, -4.1f, 0.8f, 2.1f, -4.0f);
        r.lightLoss = 0.97f;
        L.add(new Scenario("X03_pitch_dark", "Limit", "Almost no light (97% of depth lost), door ahead", r)
                .straight(4).frontAt(-4).check(warnBy(0.6f))
                .limit("ARCore needs some light; in the dark only the belt sees (up to 1.5 m)"));

        r = indoor("cyclist", false);
        r.add(new VirtualRoom.Cyl("cyclist", -6f, -3f, 0.35f, 0, 1.7f)).moving(5.0f, 0, 0, 10);
        L.add(new Scenario("X04_fast_cyclist", "Limit", "Cyclist crossing fast (18 km/h) just ahead", r)
                .straight(4).distFn((x, z, y, t) -> Math.abs(-6f + 5f * t - x) < 0.6f ? z - (-3f) - 0.35f : 9f).check(warnBy(0.8f))
                .limit("fast crossing traffic needs a much longer look-ahead than the 1.5 m floor scan; not for road crossings"));

        r = corridor("tight squeeze", 1.0f, 12, false);
        r.person("person standing", 0.05f, -4f);
        L.add(new Scenario("X05_tight_squeeze", "Limit", "Person in the middle of a 2.0 m corridor (78 cm gaps)", r)
                .to(0, -8f).check(reaches())
                .limit("gaps under ~80 cm get \"Stop\": the app keeps a 13 cm margin each side of the body, so the user must be almost exactly centred to pass"));

        return L;
    }

    private Scenarios() {}
}
