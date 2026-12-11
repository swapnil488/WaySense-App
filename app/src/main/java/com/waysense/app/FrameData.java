package com.waysense.app;

/**
 * One camera frame copied out of ARCore on the GL thread, for processing on the analysis thread.
 * Reused between frames: only one FrameData is in flight at a time.
 */
final class FrameData {

    // CPU camera image (YUV_420_888), sensor orientation
    public int width, height;
    public byte[] y = new byte[0], u = new byte[0], v = new byte[0];
    public int yRowStride, uvRowStride, uvPixelStride;

    /** Clockwise rotation that makes the sensor image upright on the (portrait) screen. */
    public int rotation;

    // Depth image (millimetres). It covers the GPU texture's field of view, which can be
    // cropped differently from the CPU image (e.g. 16:9 vs 4:3).
    public boolean hasDepth;
    public int depthWidth, depthHeight;
    public short[] depth = new short[0];
    /** Per-pixel confidence 0..255 for raw depth (reflections score low). */
    public boolean hasConfidence;
    public byte[] confidence = new byte[0];
    // GPU texture intrinsics (pixels of a texW x texH texture), for back-projecting depth
    public float texFx, texFy, texCx, texCy;
    public int texW, texH;
    /** Texture-normalised -> image-normalised (affine: origin, x-axis, y-axis). */
    public final float[] texToImage = new float[6];

    // Intrinsics of the CPU image
    public float fx, fy, cx, cy;

    // Camera pose (column-major 4x4, ARCore world: +Y up), valid only when tracking
    public boolean tracking;
    public final float[] pose = new float[16];

    /** World Y of the detected floor plane, or NaN if no floor has been found yet. */
    public float floorY = Float.NaN;

    // For drawing: sensor-normalised image -> view pixels (affine: origin, x-axis, y-axis)
    public final float[] imageToView = new float[6];
    public final float[] viewProj = new float[16];
    public int viewWidth, viewHeight;
}
