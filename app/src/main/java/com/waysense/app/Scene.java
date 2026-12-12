package com.waysense.app;

/** What is in front of the user this frame, as needed for guidance. */
final class Scene {

    /** True when built from the ARCore depth map, false when guessed from boxes. */
    public boolean fromDepth;

    public boolean centreBlocked;
    public float nearestM = Float.POSITIVE_INFINITY;
    public float nearestLateralM;
    public boolean leftFree = true;
    public boolean rightFree = true;
    /** Name of the thing in the way (from the detector), or "" if it doesn't know. */
    public String cause = "";
    /** Lane blocked edge to edge with nothing recognised: most likely a wall. */
    public boolean wallLike;
    /** Lane blocked edge to edge, but only low down: a step or kerb. */
    public boolean stepUp;

    /** Where the user is and faces (ARCore world, horizontal), when known. */
    public boolean hasPose;
    public float camX, camZ, fwdX, fwdZ;

    /** Route from the remembered floor map (PathPlanner), when known. */
    public boolean hasPlan;
    public float planDeg;            // + = to the right
    public float planClearM;
    public float straightClearM;
    public boolean planSeenFree;     // the planned way starts over floor that was actually seen

    /** Floor height came from the depth points this frame (not assumed). */
    public boolean floorMeasured;
    /** 10 cm bands of the lane in which ordinary floor was seen (0..12). */
    public int floorBandsSeen;
    /** Floor seen without a break from the user out to this distance (m). */
    public float floorRunToM;

    /** A wall runs along one edge of the lane: -1 on the left, +1 on the right, 0 none. */
    public int wallAlongside;
    /** That wall closes in on the user's path within the scanned range. */
    public boolean wallConverging;

    public boolean dropOff;
    public float dropM = Float.POSITIVE_INFINITY;

    // For drawing, upright-normalised image coordinates as x,y pairs
    public float[] obstaclePts = new float[0];
    public int obstacleCount;
    public float[] dropPts = new float[0];
    public int dropCount;
}
