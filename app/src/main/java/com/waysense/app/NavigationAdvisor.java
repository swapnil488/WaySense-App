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

    public static final float RANGE_M = 1.5f;        // scan the floor this far ahead
    public static final float URGENT_M = 0.6f;
    public static final float HALF_LANE_M = 0.35f;   // walking lane = body width + margin
    public static final float SIDE_LANE_M = 0.70f;  // room needed beside the obstacle to step around it

    // Timing (ms)
    private static final long HAZARD_WINDOW = 600;      // hazard must dominate this window...
    private static final float HAZARD_FRACTION = 0.7f;  // ...by this share of frames
    private static final long HAZARD_HOLD = 400;        // ...and have been seen for at least this long
    private static final long HAZARD_HOLD_URGENT = 250;
    private static final long CLEAR_WINDOW = 1500;      // clear must hold this long...
    private static final float CLEAR_FRACTION = 0.85f;
    private static final long MIN_GAP = 2500;           // between any two announcements
    private static final long MIN_GAP_URGENT = 1200;
    private static final long REPEAT_HAZARD = 6000;     // re-announce a hazard that is still there

    public static final class Advice {
        public final Action action;
        public final String text;       // what the screen shows
        public final boolean urgent;
        public final String speak;      // null = stay silent this frame
        public final int spokenCount;
        public final boolean dropOff;   // the STOP is for floor dropping away (stairs down, edge)

        Advice(Action action, String text, boolean urgent, String speak, int spokenCount, boolean dropOff) {
            this.dropOff = dropOff;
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
                stable == Action.STOP && DROP.equals(stableCause));
    }

    private Sample decide(Scene sc, long now) {
        if (sc.dropOff) return new Sample(now, Action.STOP, DROP, sc.dropM < 0.8f);
        if (!sc.centreBlocked) return new Sample(now, Action.CLEAR, "", false);
        if (sc.stepUp) return new Sample(now, Action.STOP, STEP, sc.nearestM < URGENT_M);

        boolean urgent = sc.nearestM < URGENT_M;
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

        Sample latest = best == null ? null : latestOf(best);
        long hold = latest != null && latest.urgent ? HAZARD_HOLD_URGENT : HAZARD_HOLD;
        if (best != null && total >= 3 && bestCount >= HAZARD_FRACTION * total
                && now - firstSeen[best.ordinal()] >= hold) {
            setStable(best, latest.cause, latest.urgent);
        } else if (stable != Action.CLEAR && clearTotal >= 5
                && clearCount >= CLEAR_FRACTION * clearTotal
                && now - samples.peekFirst().t >= CLEAR_WINDOW - 200) {
            setStable(Action.CLEAR, "", false);
        }
    }

    private Sample latestOf(Action a) {
        for (Iterator<Sample> it = samples.descendingIterator(); it.hasNext(); ) {
            Sample s = it.next();
            if (s.action == a) return s;
        }
        return samples.peekLast();
    }

    private void setStable(Action a, String cause, boolean urgent) {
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
                return urgent ? "Stop. " + c + " very close. Go left." : c + " ahead. Go left.";
            case GO_RIGHT:
                return urgent ? "Stop. " + c + " very close. Go right." : c + " ahead. Go right.";
            case STOP:
                if (DROP.equals(cause)) return "Stop. Step down ahead.";
                if (STEP.equals(cause)) return "Step up ahead.";
                return "Stop. " + c + " ahead, no way around.";
            case CLEAR:
            default:
                return "Path clear.";
        }
    }
}
