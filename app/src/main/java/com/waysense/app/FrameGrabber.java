package com.waysense.app;

import android.media.Image;
import android.opengl.Matrix;

import com.google.ar.core.Camera;
import com.google.ar.core.CameraIntrinsics;
import com.google.ar.core.Coordinates2d;
import com.google.ar.core.Frame;
import com.google.ar.core.Plane;
import com.google.ar.core.Session;
import com.google.ar.core.TrackingState;
import com.google.ar.core.exceptions.NotYetAvailableException;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Copies what the analysis thread needs out of an ARCore frame. GL thread only. */
class FrameGrabber {

    private static final float[] IMAGE_CORNERS = {0f, 0f, 1f, 0f, 0f, 1f};

    private final FrameData data = new FrameData();
    private final float[] proj = new float[16];
    private final float[] view = new float[16];

    /** @return the filled FrameData, or null if no camera image is available yet. */
    public FrameData grab(Session session, Frame frame, boolean depthEnabled, int rotation,
                          int viewWidth, int viewHeight) {
        if (frame.getTimestamp() == 0) return null;
        FrameData d = data;

        // --- camera image ---
        Image img = null;
        try {
            img = frame.acquireCameraImage();
            d.width = img.getWidth();
            d.height = img.getHeight();
            Image.Plane[] planes = img.getPlanes();
            d.y = copy(planes[0].getBuffer(), d.y);
            d.u = copy(planes[1].getBuffer(), d.u);
            d.v = copy(planes[2].getBuffer(), d.v);
            d.yRowStride = planes[0].getRowStride();
            d.uvRowStride = planes[1].getRowStride();
            d.uvPixelStride = planes[1].getPixelStride();
        } catch (NotYetAvailableException e) {
            return null;
        } finally {
            if (img != null) img.close();
        }
        d.rotation = rotation;

        Camera camera = frame.getCamera();
        CameraIntrinsics intr = camera.getImageIntrinsics();
        float[] f = intr.getFocalLength();
        float[] pp = intr.getPrincipalPoint();
        int[] dims = intr.getImageDimensions();
        // Scale in case the intrinsics refer to a different resolution than the CPU image
        float sx = dims[0] > 0 ? (float) d.width / dims[0] : 1f;
        float sy = dims[1] > 0 ? (float) d.height / dims[1] : 1f;
        d.fx = f[0] * sx;
        d.fy = f[1] * sy;
        d.cx = pp[0] * sx;
        d.cy = pp[1] * sy;

        CameraIntrinsics ti = camera.getTextureIntrinsics();
        float[] tf = ti.getFocalLength();
        float[] tp = ti.getPrincipalPoint();
        int[] td = ti.getImageDimensions();
        d.texFx = tf[0];
        d.texFy = tf[1];
        d.texCx = tp[0];
        d.texCy = tp[1];
        d.texW = td[0];
        d.texH = td[1];
        frame.transformCoordinates2d(Coordinates2d.TEXTURE_NORMALIZED, IMAGE_CORNERS,
                Coordinates2d.IMAGE_NORMALIZED, d.texToImage);

        d.tracking = camera.getTrackingState() == TrackingState.TRACKING;
        if (d.tracking) {
            camera.getPose().toMatrix(d.pose, 0);
            d.floorY = findFloor(session, d.pose[13]);
            camera.getProjectionMatrix(proj, 0, 0.05f, 50f);
            camera.getViewMatrix(view, 0);
            Matrix.multiplyMM(d.viewProj, 0, proj, 0, view, 0);
        }

        // --- depth ---
        d.hasDepth = false;
        d.hasConfidence = false;
        if (depthEnabled && d.tracking) {
            // Raw depth + confidence first: lets the finder drop unreliable pixels (reflections on
            // shiny floors). Falls back to ARCore's smoothed depth if raw isn't available yet.
            Image raw = null, conf = null;
            try {
                raw = frame.acquireRawDepthImage16Bits();
                conf = frame.acquireRawDepthConfidenceImage();
                copyDepth(raw, d);
                Image.Plane cp = conf.getPlanes()[0];
                ByteBuffer cb = cp.getBuffer();
                int cRow = cp.getRowStride(), cPix = cp.getPixelStride();
                int cw = conf.getWidth(), ch = conf.getHeight();
                if (cw == d.depthWidth && ch == d.depthHeight) {
                    if (d.confidence.length != cw * ch) d.confidence = new byte[cw * ch];
                    for (int yy = 0; yy < ch; yy++) {
                        for (int xx = 0; xx < cw; xx++) d.confidence[yy * cw + xx] = cb.get(yy * cRow + xx * cPix);
                    }
                    d.hasConfidence = true;
                }
                d.hasDepth = true;
            } catch (NotYetAvailableException | UnsupportedOperationException ignored) {
                // try the smoothed depth below
            } finally {
                if (raw != null) raw.close();
                if (conf != null) conf.close();
            }
        }
        if (depthEnabled && d.tracking && !d.hasDepth) {
            Image depth = null;
            try {
                depth = frame.acquireDepthImage16Bits();
                Image.Plane p = depth.getPlanes()[0];
                ByteBuffer buf = p.getBuffer().order(ByteOrder.LITTLE_ENDIAN);
                int rowStride = p.getRowStride();
                int dw = depth.getWidth(), dh = depth.getHeight();
                if (d.depth.length != dw * dh) d.depth = new short[dw * dh];
                for (int yy = 0; yy < dh; yy++) {
                    int row = yy * rowStride;
                    for (int xx = 0; xx < dw; xx++) {
                        d.depth[yy * dw + xx] = buf.getShort(row + xx * 2);
                    }
                }
                d.depthWidth = dw;
                d.depthHeight = dh;
                d.hasDepth = true;
            } catch (NotYetAvailableException ignored) {
                // depth needs a little camera motion before the first map
            } finally {
                if (depth != null) depth.close();
            }
        }

        // --- mapping for the overlay ---
        frame.transformCoordinates2d(Coordinates2d.IMAGE_NORMALIZED, IMAGE_CORNERS,
                Coordinates2d.VIEW, d.imageToView);
        d.viewWidth = viewWidth;
        d.viewHeight = viewHeight;
        return d;
    }

    private static void copyDepth(Image depth, FrameData d) {
        Image.Plane p = depth.getPlanes()[0];
        ByteBuffer buf = p.getBuffer().order(ByteOrder.LITTLE_ENDIAN);
        int rowStride = p.getRowStride();
        int dw = depth.getWidth(), dh = depth.getHeight();
        if (d.depth.length != dw * dh) d.depth = new short[dw * dh];
        for (int yy = 0; yy < dh; yy++) {
            int row = yy * rowStride;
            for (int xx = 0; xx < dw; xx++) d.depth[yy * dw + xx] = buf.getShort(row + xx * 2);
        }
        d.depthWidth = dw;
        d.depthHeight = dh;
    }

    /** Lowest tracked upward-facing plane at least 0.5 m below the camera = the floor. */
    private static float findFloor(Session session, float cameraY) {
        float floor = Float.NaN;
        for (Plane p : session.getAllTrackables(Plane.class)) {
            if (p.getTrackingState() != TrackingState.TRACKING) continue;
            if (p.getType() != Plane.Type.HORIZONTAL_UPWARD_FACING) continue;
            if (p.getSubsumedBy() != null) continue;
            float y = p.getCenterPose().ty();
            if (y < cameraY - 0.5f && (Float.isNaN(floor) || y < floor)) floor = y;
        }
        return floor;
    }

    private static byte[] copy(ByteBuffer src, byte[] dst) {
        src.rewind();
        int n = src.remaining();
        if (dst.length != n) dst = new byte[n];
        src.get(dst, 0, n);
        return dst;
    }
}
