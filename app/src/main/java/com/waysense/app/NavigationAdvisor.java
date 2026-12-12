package com.waysense.app;

import java.util.ArrayDeque;
import java.util.Iterator;

/**
 * Turns the per-frame {@link Scene} into a walking instruction, and decides when to say it.
 * Only things within {@link #RANGE_M} that overlap the walking lane in front of the user count.
 *
 * Talking: a decision must hold for a while before it is announced, there is a minimum gap
 * between announcements, a persisting hazard is repeated only rarely, and "path clear" is said
 * once after a hazard has really gone.
 */
class NavigationAdvisor {

    public enum Action { CLEAR, GO_LEFT, GO_RIGHT, STOP }

    private static final String DROP = "drop";
    private static final String STEP = "step";
    private static final String BEAR = "bear";       // gentle early turn towards the remembered route
    private static final String WALL_SIDE = "wallside"; // wall beside the user closing in: keep away from it
    private static final float BEAR_RANGE_M = 2.2f;  // start bearing away when straight is blocked this close
    private static final float NO_WAY_M = 0.8f;
    private static final float BEAR_MAX_DEG = 30f;      // a bear is a small detour only
    private static final float BEAR_MIN_CLEAR_M = 3.0f; // ...onto a properly clear way

    public static final float RANGE_M = 1.5f;        // scan the floor this far ahead
    public static final float URGENT_M = 0.6f;
    public static final float HALF_LANE_M = 0.35f;   // walking lane = body width + margin
    public static final float SIDE_LANE_M = 0.70f;  // room needed beside the obstacle to step around it

    // Timing (ms). Slow enough for a person to feel / hear an instruction and act on it before it
    // changes: a new instruction must be steady for most of a second, and then stays for at least
    // MIN_DWELL unless something more dangerous appears.
    // The route planner already keeps the chosen way steady, so these can be shorter than in
    // v2.1/v2.2 (which kept saying "wall ahead" for seconds after the way had cleared).
    private static final long HAZARD_WINDOW = 800;      // hazard must dominate this window...
    private static final float HAZARD_FRACTION = 0.65f; // ...by this share of frames
    private static final long HAZARD_HOLD = 500;        // ...and have been seen for at least this long
    private static final long HAZARD_HOLD_URGENT = 250;
    private static final long HAZARD_WINDOW_FAST = 350;  // window for urgent hazards and drop-offs
    private static final long CLEAR_WINDOW = 900;      // clear must hold this long...
    private static final float CLEAR_FRACTION = 0.75f;
    private static final long MIN_DWELL = 1200;         // an instruction is kept at least this long
    private static final long MIN_GAP = 3000;           // between any two announcements
    private static final long MIN_GAP_URGENT = 1200;
    private static final long REPEAT_HAZARD = 8000;     // re-announce a hazard that is still there

    public static final class Advice {
        public final Action action;
        public final String text;       // what the screen shows
        public final boolean urgent;
        public final String speak;      // null = stay silent this frame
        public final int spokenCount;
        public final boolean dropOff;   // the STOP is for floor dropping away (stairs down, edge)
        public final boolean gentle;    // an early "bear left/right" towards the route, not an obstacle in the lane

        Advice(Action action, String text, boolean urgent, String speak, int spokenCount, boolean dropOff, boolean gentle) {
            this.dropOff = dropOff;
            this.gentle = gentle;
            this.action = action;
            this.text = text;
            this.urgent = urgent;
            this.speak = speak;
            this.spokenCount = spokenCount;
        }
    }

    private static final class Sample {
        final long t;
        final Action action;
        final String cause;
        final boolean urgent;

        Sample(long t, Action action, String cause, boolean urgent) {
            this.t = t;
            this.action = action;
            this.cause = cause;
            this.urgent = urgent;
        }
    }

    private final ArrayDeque<Sample> samples = new ArrayDeque<>();
    private Action stable = Action.CLEAR;
    private String stableCause = "";
    private boolean stableUrgent = false;
    private Action preferredSide = null;
    private long stableSince = -MIN_DWELL;

    private Action lastSpoken = Action.CLEAR;
    private long lastSpokenAt = -REPEAT_HAZARD;
    private int spokenCount = 0;

    public Advice update(Scene scene, long now) {
        Sample raw = decide(scene, now);

        samples.addLast(raw);
        while (!samples.isEmpty() && now - samples.peekFirst().t > CLEAR_WINDOW) samples.removeFirst();

        smooth(raw, now);

        String speak = null;
        long gap = now - lastSpokenAt;
        boolean hazard = stable != Action.CLEAR;
        long minGap = hazard && stableUrgent ? MIN_GAP_URGENT : MIN_GAP;
        if (stable != lastSpoken) {
            if (gap >= minGap) speak = hazard ? textFor(stable, stableCause, stableUrgent) : "Path clear.";
        } else if (hazard && raw.action == stable && gap >= REPEAT_HAZARD) {
            speak = textFor(stable, stableCause, stableUrgent);
        }
        if (speak != null) {
            lastSpoken = stable;
            lastSpokenAt = now;
            spokenCount++;
        }

        String display = hazard ? textFor(stable, stableCause, stableUrgent) : "Path clear";
        return new Advice(stable, display, hazard && stableUrgent, speak, spokenCount,
                stable == Action.STOP && DROP.equals(stableCause),
                BEAR.equals(stableCause) || WALL_SIDE.equals(stableCause));
    }

    private Sample decide(Scene sc, long now) {
        if (sc.dropOff) return new Sample(now, Action.STOP, DROP, sc.dropM < 0.8f);
        // Something remembered right in front but no longer in view (e.g. a chair now below the
        // camera's field of view) still counts as blocking.
        boolean rememberedClose = sc.hasPlan && sc.straightClearM < URGENT_M;
        if (!sc.centreBlocked && !rememberedClose) {
            // Lane clear for now, but the remembered map says straight on runs into something soon
            // and there is a clearly better way: start bearing towards it early and gently.
            // Only a small detour around something passable (e.g. a chair in a corridor), never a
            // big turn: without knowing where the user is going, "most open direction" is not the
            // right way (in the Dec 12 test it kept steering away from a door the user faced).
            if (sc.hasPlan && sc.straightClearM < BEAR_RANGE_M && sc.straightClearM > NO_WAY_M
                    && Math.abs(sc.planDeg) >= 10f && Math.abs(sc.planDeg) <= BEAR_MAX_DEG
                    && sc.planClearM >= Math.max(BEAR_MIN_CLEAR_M, sc.straightClearM + 1.0f)) {
                return new Sample(now, sc.planDeg < 0 ? Action.GO_LEFT : Action.GO_RIGHT, BEAR, false);
            }
            if (sc.wallAlongside != 0 && sc.wallConverging) {
                return new Sample(now, sc.wallAlongside > 0 ? Action.GO_LEFT : Action.GO_RIGHT, WALL_SIDE, false);
            }
            return new Sample(now, Action.CLEAR, "", false);
        }
        if (sc.stepUp) return new Sample(now, Action.STOP, STEP, sc.nearestM < URGENT_M);

        boolean urgent = sc.centreBlocked ? sc.nearestM < URGENT_M : true;
        String why = !sc.cause.isEmpty() ? sc.cause : sc.wallLike ? "wall" : "obstacle";
        // The remembered route decides the side: it knows about things out of view and which way
        // the space actually opens up, instead of guessing from this one frame.
        if (sc.hasPlan) {
            if (sc.planClearM < NO_WAY_M) return new Sample(now, Action.STOP, why, urgent);
            if (Math.abs(sc.planDeg) >= 10f) {
                Action side = sc.planDeg < 0 ? Action.GO_LEFT : Action.GO_RIGHT;
                // The map counts unseen space as free. If this frame sees the chosen side blocked
                // as well, don't send the user into it (virtual-room test 02: dead-end corridor
                // got "go left" into the corridor wall).
                boolean sideSeenFree = side == Action.GO_LEFT ? sc.leftFree : sc.rightFree;
                boolean otherSeenFree = side == Action.GO_LEFT ? sc.rightFree : sc.leftFree;
                if (!sideSeenFree) {
                    if (otherSeenFree) side = side == Action.GO_LEFT ? Action.GO_RIGHT : Action.GO_LEFT;
                    else return new Sample(now, Action.STOP, why, urgent);
                }
                // Stick to the side already given while it is still open (Dec 12 test: "go right"
                // then "go left" 1.5 s later for the same desk).
                if (preferredSide != null && side != preferredSide
                        && (preferredSide == Action.GO_LEFT ? sc.leftFree : sc.rightFree)) {
                    side = preferredSide;
                }
                return new Sample(now, side, why, urgent);
            }
        }
        Action a;
        if (sc.leftFree && sc.rightFree) {
            if (preferredSide != null) {
                a = preferredSide;                       // don't flip-flop between sides
            } else {
                a = sc.nearestLateralM > 0 ? Action.GO_LEFT : Action.GO_RIGHT;
            }
        } else if (sc.leftFree) {
            a = Action.GO_LEFT;
        } else if (sc.rightFree) {
            a = Action.GO_RIGHT;
        } else {
            a = Action.STOP;
        }
        String cause = !sc.cause.isEmpty() ? sc.cause : sc.wallLike ? "wall" : "obstacle";
        return new Sample(now, a, cause, urgent);
    }

    private void smooth(Sample raw, long now) {
        // Count recent frames per action.
        int total = 0;
        int[] counts = new int[Action.values().length];
        long[] firstSeen = new long[Action.values().length];
        int clearTotal = 0, clearCount = 0;
        for (Iterator<Sample> it = samples.descendingIterator(); it.hasNext(); ) {
            Sample s = it.next();
            long age = now - s.t;
            if (age <= HAZARD_WINDOW) {
                total++;
                counts[s.action.ordinal()]++;
                firstSeen[s.action.ordinal()] = s.t; // iterating newest -> oldest
            }
            clearTotal++;
            if (s.action == Action.CLEAR) clearCount++;
        }

        // Most common hazard in the short window.
        Action best = null;
        int bestCount = 0;
        for (Action a : Action.values()) {
            if (a == Action.CLEAR) continue;
            if (counts[a.ordinal()] > bestCount) {
                bestCount = counts[a.ordinal()];
                best = a;
            }
        }

        // Hazard vs clear is decided on all hazard frames together: when the frames disagree on
        // the direction (left / right / stop), no single one reached the share and the warning came
        // ~1 s late (virtual-room test 02: wall seen at 1.5 m, warned at 0.8 m).
        int hazardCount = 0;
        long hazardFirst = Long.MAX_VALUE;
        for (Action a : Action.values()) {
            if (a == Action.CLEAR || counts[a.ordinal()] == 0) continue;
            hazardCount += counts[a.ordinal()];
            hazardFirst = Math.min(hazardFirst, firstSeen[a.ordinal()]);
        }
        // (only between left and right: never hold back a STOP)
        if (best != null && best != Action.STOP && stable != Action.CLEAR && stable != best
                && counts[stable.ordinal()] > 0) {
            best = stable;                                 // keep the current direction while it is still voted
            bestCount = counts[stable.ordinal()];
        }

        Sample latest = best == null ? null : latestOf(best);
        // A drop-off is the worst thing to walk into: confirm it as fast as an urgent hazard.
        long hold = latest != null && (latest.urgent || DROP.equals(latest.cause)) ? HAZARD_HOLD_URGENT : HAZARD_HOLD;
        // A steady instruction is not swapped for a different one too soon, unless the new one is
        // more serious (urgent, or a stop/drop-off replacing a direction).
        boolean dwellOver = now - stableSince >= MIN_DWELL;
        boolean escalation = latest != null && (latest.urgent && !stableUrgent
                || best == Action.STOP && stable != Action.STOP);
        // Drop-offs and things right in front: judged on a shorter window so the warning isn't
        // held back by older clear frames (virtual-room test 08: stairs seen 1.2 m out, warned at 0.8 m).
        boolean fast = latest != null && (latest.urgent || DROP.equals(latest.cause));
        if (fast) {
            int ft = 0, fh = 0;
            for (Iterator<Sample> it = samples.descendingIterator(); it.hasNext(); ) {
                Sample sm = it.next();
                if (now - sm.t > HAZARD_WINDOW_FAST) break;
                ft++;
                if (sm.action != Action.CLEAR) fh++;
            }
            total = ft;
            hazardCount = fh;
        }
        if (best != null && total >= 3 && hazardCount >= HAZARD_FRACTION * total
                && now - hazardFirst >= hold
                && (best == stable || stable == Action.CLEAR || dwellOver || escalation)) {
            setStable(best, latest.cause, latest.urgent, now);
        } else if (stable != Action.CLEAR && dwellOver && clearTotal >= 5
                && clearCount >= CLEAR_FRACTION * clearTotal
                && now - samples.peekFirst().t >= CLEAR_WINDOW - 200) {
            setStable(Action.CLEAR, "", false, now);
        }
    }

    private Sample latestOf(Action a) {
        for (Iterator<Sample> it = samples.descendingIterator(); it.hasNext(); ) {
            Sample s = it.next();
            if (s.action == a) return s;
        }
        return samples.peekLast();
    }

    private void setStable(Action a, String cause, boolean urgent, long now) {
        if (a != stable) stableSince = now;
        stable = a;
        stableCause = cause;
        stableUrgent = urgent;
        if (a == Action.GO_LEFT || a == Action.GO_RIGHT) preferredSide = a;
        else if (a == Action.CLEAR) preferredSide = null;
    }

    private static String textFor(Action a, String cause, boolean urgent) {
        String c = cause == null || cause.isEmpty() ? "Obstacle"
                : Character.toUpperCase(cause.charAt(0)) + cause.substring(1);
        switch (a) {
            case GO_LEFT:
                if (BEAR.equals(cause)) return "Bear left.";
                if (WALL_SIDE.equals(cause)) return "Wall on your right. Keep left.";
                return urgent ? "Stop. Go left." : c + ". Go left.";
            case GO_RIGHT:
                if (BEAR.equals(cause)) return "Bear right.";
                if (WALL_SIDE.equals(cause)) return "Wall on your left. Keep right.";
                return urgent ? "Stop. Go right." : c + ". Go right.";
            case STOP:
                if (DROP.equals(cause)) return "Stop. Steps down.";
                if (STEP.equals(cause)) return "Step up.";
                return "Stop. " + c + " ahead.";
            case CLEAR:
            default:
                return "Path clear.";
        }
    }
}
