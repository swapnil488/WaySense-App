package com.waysense.app;

/**
 * Flat-floor camera model. Knowing the camera height, how far it is tilted down and its field of
 * view, a pixel where an object touches the floor can be turned into metres ahead / sideways.
 *
 * Image coords are normalised (0..1) on the upright frame. World: lateral +right, forward +ahead.
 * Assumes the floor is flat and the object stands on it — when that is false, so is the distance.
 */
final class Geometry {

    public final float cameraHeightM;
    public final float pitchRad;   // optical axis below the horizon (+ = pointing down)
    public final float tanHalfH;   // tan(horizontal FOV / 2) of the upright frame
    public final float tanHalfV;   // tan(vertical FOV / 2) of the upright frame

    public Geometry(float cameraHeightM, float pitchRad, float tanHalfH, float tanHalfV) {
        this.cameraHeightM = cameraHeightM;
        this.pitchRad = pitchRad;
        this.tanHalfH = tanHalfH;
        this.tanHalfV = tanHalfV;
    }

    /** @return {forward metres, lateral metres} of the floor point seen at (xn, yn), or null if above the horizon. */
    public float[] groundFromImage(float xn, float yn) {
        double tx = (xn - 0.5) * 2.0 * tanHalfH;
        double ty = (yn - 0.5) * 2.0 * tanHalfV;
        double s = Math.sin(pitchRad), c = Math.cos(pitchRad);
        double down = ty * c + s;
        if (down < 1e-3) return null;
        double t = cameraHeightM / down;
        double forward = (-ty * s + c) * t;
        if (forward <= 0) return null;
        return new float[]{(float) forward, (float) (tx * t)};
    }

    /** @return normalised image point {xn, yn} of a floor point, or null if behind the camera. */
    public float[] imageFromGround(float lateralM, float forwardM) {
        double s = Math.sin(pitchRad), c = Math.cos(pitchRad);
        double zc = cameraHeightM * s + forwardM * c;
        if (zc <= 1e-3) return null;
        double yc = cameraHeightM * c - forwardM * s;
        return new float[]{
                (float) (0.5 + (lateralM / zc) / (2.0 * tanHalfH)),
                (float) (0.5 + (yc / zc) / (2.0 * tanHalfV))
        };
    }
}
