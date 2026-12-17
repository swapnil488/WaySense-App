package com.waysense.app;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Office building check (no rendering): two floors, 20 rooms each along a corridor, a lift on each
 * floor, markers numbered per floor. Records both floors, then asks for a room on the other floor
 * and walks the guidance with an ideal walker: lift first, then the marker on the new floor picks
 * the route up. Also checks fuzzy room names and storage round trip of 40 rooms.
 */
public final class FloorTest {
    static final List<String> said = new ArrayList<>();
    static int fails;

    static void check(boolean ok, String what) {
        System.out.println((ok ? "  ok   " : "  FAIL ") + what);
        if (!ok) fails++;
    }

    public static void main(String[] a) {
        IndoorSim.MemStore store = new IndoorSim.MemStore();
        IndoorNavigator nav = new IndoorNavigator((t, imp) -> said.add(t), store);
        long[] now = {1000};
        // floor names
        nav.command("new floor ground floor", now[0]);
        check(nav.map.name.equals("ground floor"), "first floor named 'ground floor'");
        recordFloor(nav, now, 0, 100);        // rooms 100..119, markers 1,2
        nav.command("new floor first floor", now[0]);
        check(nav.floors.size() == 2 && nav.map.name.equals("first floor"), "second floor added and current");
        // new floor: unknown position until something anchors it; empty map -> recording starts fresh
        recordFloor(nav, now, 10, 200);       // rooms 200..219, markers 11,12
        int rooms = 0;
        for (IndoorMap f : nav.floors) rooms += f.places.size();
        check(rooms == 42, "42 places saved (40 rooms + 2 lifts): " + rooms);

        // storage round trip through a fresh navigator (same store)
        IndoorNavigator nav2 = new IndoorNavigator((t, imp) -> said.add(t), store);
        check(nav2.floors.size() == 2 && nav2.knowsPlace("room 215") && nav2.knowsPlace("room 103"), "reload keeps both floors and rooms");

        // new session on the ground floor at the lobby: marker 1 seen -> ground floor, position known
        said.clear();
        nav2.onPose(true, 5, -12, 0, 1, now[0] += 100);                          // in the corridor, facing back
        nav2.onMarker(0, 5, 4, IndoorMap.ang(0, 1), now[0] += 100);              // marker 1 seen down the corridor
        check(nav2.map.name.equals("ground floor") && nav2.tf != null, "marker 1 -> ground floor, localised");
        // ask for a room upstairs
        nav2.command("take me to room 215", now[0]);
        check(said.stream().anyMatch(s -> s.contains("is on the first floor") && s.contains("lift")), "room 215 upstairs -> 'first, to the lift'");
        boolean atLift = walk(nav2, now, 5, -12);
        check(atLift && said.stream().anyMatch(s -> s.contains("Now go to the first floor")), "arrived at lift, told to go up");
        // upstairs (new world frame), marker 11 seen near the lift
        said.clear();
        float ox = 40, oz = -7;              // ARCore frame is arbitrary after the ride
        nav2.onPose(true, ox, oz, 1, 0, now[0] += 100);
        IndoorMap f1 = nav2.floors.get(1);
        IndoorMap.Marker m11 = f1.marker(10);
        // recorded so the map frame of floor 1 = world shifted by (ox - liftX, oz - liftZ)... place it 1 m ahead
        nav2.onMarker(10, ox + 1, oz, IndoorMap.ang(-1, 0), now[0] += 100);
        check(nav2.map == f1, "marker 11 -> switched to first floor");
        check(said.stream().anyMatch(s -> s.startsWith("Route to room 215")), "route to room 215 resumes on its own");
        // fuzzy name
        said.clear();
        nav2.command("cancel", now[0]);
        nav2.command("take me to rum 210", now[0]);
        check(said.stream().anyMatch(s -> s.startsWith("Route to room 210")), "misheard 'rum 210' -> room 210");
        nav2.command("list floors", now[0]);
        check(said.stream().anyMatch(s -> s.startsWith("2 floors")), "list floors");
        nav2.command("I am on the ground floor", now[0]);
        check(nav2.map.name.equals("ground floor") && nav2.tf == null, "'I am on the ground floor' switches, position unknown until a marker");
        System.out.println(fails == 0 ? "FLOOR TEST: all passed" : "FLOOR TEST: " + fails + " failed");
        if (fails > 0) for (String s : said) System.out.println("    said: " + s);
    }

    /** One floor: corridor along -z from (5,5) to (5,-55); rooms every 3 m alternately left/right; lift at the start. */
    static void recordFloor(IndoorNavigator nav, long[] now, int markerBase, int roomBase) {
        nav.onPose(true, 5, 5, 0, -1, now[0] += 100);
        nav.onMarker(markerBase, 5, 4, IndoorMap.ang(0, 1), now[0] += 100);      // marker at the lobby (saved: map empty)
        nav.command("start recording", now[0]);
        nav.onPose(true, 5, 5, 1, 0, now[0] += 100);
        nav.command("this is the lift", now[0]);
        int room = roomBase;
        for (float z = 5; z >= -55; z -= 0.25f) {
            nav.onPose(true, 5, z, 0, -1, now[0] += 100);
            if (Math.abs(z - (2 - 3 * (room - roomBase))) < 0.13f && room < roomBase + 20) nav.command("this is room " + room++, now[0]);
            if (Math.abs(z + 30) < 0.13f) nav.onMarker(markerBase + 1, 6.5f, -30, IndoorMap.ang(-1, 0), now[0] += 100);
        }
        nav.command("stop recording", now[0]);
    }

    /** Ideal walker following the current route; true when it arrives. */
    static boolean walk(IndoorNavigator nav, long[] now, float x, float z) {
        for (int i = 0; i < 3000 && nav.guide != null; i++) {
            float[] tgt = nav.goalDir();
            if (tgt == null) { nav.onPose(true, x, z, 0, -1, now[0] += 100); continue; }
            x += tgt[0] * 0.08f; z += tgt[1] * 0.08f;
            nav.onPose(true, x, z, tgt[0], tgt[1], now[0] += 100);
        }
        return nav.guide == null;
    }
}
