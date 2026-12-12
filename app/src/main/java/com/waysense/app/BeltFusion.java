package com.waysense.app;

/**
 * Adds the belt's ultrasonic readings to the camera's view of the lane. Plain Java so the
 * virtual-room simulator runs exactly this code.
 */
final class BeltFusion {
    // 2 m: the firmware's 8-reading median lags ~0.6 s, so at 1.5 m a glass door (which only the
    // belt can see) was reported 0.5 m late (virtual-room test C16). Its 15-degree cone is still
    // narrower than the walking lane at 2 m.
    static final int ULTRASONIC_RANGE_CM = 200;

    /**
     * @param drop        belt floor sensor says the floor drops away ahead
     * @param fwdBlocked  belt forward sensor is covered (< 20 cm, likely clothing / hand)
     * @param forwardCm   belt forward distance in cm (<= 0 = no echo)
     */
    static void apply(Scene scene, boolean drop, boolean fwdBlocked, int forwardCm) {
        // The belt's drop-off is a second opinion: overruled when depth clearly sees the floor
        // carrying on along the lane (shiny floors fool the ultrasonic too).
        // It must be unbroken floor out past where the belt's floor sensor points (~1.2 m): floor
        // before a hole doesn't count (virtual-room test R12: open drain).
        boolean depthSeesFloor = scene.fromDepth && scene.floorMeasured && scene.floorRunToM >= 1.3f;
        if (drop && !depthSeesFloor) {
            scene.dropOff = true;
            scene.dropM = Math.min(scene.dropM, 1.2f);
        }
        if (!fwdBlocked && forwardCm >= 20 && forwardCm < ULTRASONIC_RANGE_CM) {
            float m = forwardCm / 100f;
            if (!scene.centreBlocked || m < scene.nearestM) scene.nearestM = m;
            if (!scene.centreBlocked) scene.nearestLateralM = 0f;
            scene.centreBlocked = true;
        }
    }

    private BeltFusion() {}
}
