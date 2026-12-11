package com.waysense.app;

/** Snapshot of how to map image and world points onto the screen, for one analysed frame. */
final class ViewMapping {

    public final int rotation;
    private final float[] imageToView = new float[6];
    private final float[] viewProj = new float[16];
    public final int viewWidth, viewHeight;

    // Floor lane in world coordinates (valid when hasWorld)
    public final boolean hasWorld;
    public final float camX, camZ, floorY, fwdX, fwdZ;

    public ViewMapping(FrameData d) {
        rotation = d.rotation;
        System.arraycopy(d.imageToView, 0, imageToView, 0, 6);
        System.arraycopy(d.viewProj, 0, viewProj, 0, 16);
        viewWidth = d.viewWidth;
        viewHeight = d.viewHeight;
        float fx3 = -d.pose[8], fz3 = -d.pose[10];
        float hn = (float) Math.sqrt(fx3 * fx3 + fz3 * fz3);
        hasWorld = d.tracking && hn > 0.2f;
        camX = d.pose[12];
        camZ = d.pose[14];
        floorY = Float.isNaN(d.floorY) ? d.pose[13] - DepthObstacleFinder.DEFAULT_CAMERA_HEIGHT_M : d.floorY;
        fwdX = hn > 0 ? fx3 / hn : 0f;
        fwdZ = hn > 0 ? fz3 / hn : 1f;
    }

    /** Upright-normalised image point -> view pixels. */
    public void uprightToView(float xu, float yu, float[] out) {
        float[] s = DepthObstacleFinder.toSensor(xu, yu, rotation);
        float ox = imageToView[0], oy = imageToView[1];
        out[0] = ox + s[0] * (imageToView[2] - ox) + s[1] * (imageToView[4] - ox);
        out[1] = oy + s[0] * (imageToView[3] - oy) + s[1] * (imageToView[5] - oy);
    }

    /** Floor point (metres ahead, metres right of the user) -> view pixels, or false if behind. */
    public boolean floorToView(float forwardM, float lateralM, float[] out) {
        if (!hasWorld) return false;
        float rightX = -fwdZ, rightZ = fwdX;
        float x = camX + fwdX * forwardM + rightX * lateralM;
        float z = camZ + fwdZ * forwardM + rightZ * lateralM;
        float y = floorY;
        float[] m = viewProj;
        float cx = m[0] * x + m[4] * y + m[8] * z + m[12];
        float cy = m[1] * x + m[5] * y + m[9] * z + m[13];
        float cw = m[3] * x + m[7] * y + m[11] * z + m[15];
        if (cw <= 1e-4f) return false;
        out[0] = (cx / cw + 1f) * 0.5f * viewWidth;
        out[1] = (1f - cy / cw) * 0.5f * viewHeight;
        return true;
    }
}
