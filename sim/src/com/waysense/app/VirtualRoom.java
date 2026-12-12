package com.waysense.app;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/**
 * A virtual world made of boxes (optionally turned and tilted, e.g. ramps), upright cylinders
 * (poles, trunks, people) and things that move. A fake ARCore depth camera and the belt's two
 * ultrasonic sensors look into it. Axes match ARCore: +Y up, the user starts at the origin
 * facing -Z. Units are metres and seconds.
 */
final class VirtualRoom {

    abstract static class Shape {
        String name;
        boolean glossy;              // shiny floor: mirrors part of the depth
        boolean seenByDepth = true;  // false = glass: the depth camera looks straight through it
        boolean walkable;            // floor, ramp, step: the body may stand on it
        float vx, vz, t0, dur;       // moves with (vx, vz) from t0 for dur seconds

        float dx(float t) { return vx * clampT(t); }
        float dz(float t) { return vz * clampT(t); }
        private float clampT(float t) { return Math.max(0f, Math.min(dur, t - t0)); }

        abstract float hit(float ox, float oy, float oz, float dx, float dy, float dz, float t, float[] normalY);
        /** Does the body (circle radius r at x,z, heights 0.05..1.8 m) touch it? */
        abstract boolean touches(float x, float z, float r, float t);
        abstract String describe(float t);

        Shape moving(float vx, float vz, float t0, float dur) { this.vx = vx; this.vz = vz; this.t0 = t0; this.dur = dur; return this; }
    }

    /** Box turned by yaw about Y, then tilted by pitch about its own X axis (ramps). */
    static final class Box extends Shape {
        final float cx, cy, cz, hx, hy, hz, yaw, pitch;
        final float cy_, sy_, cp, sp;

        Box(String name, float cx, float cy, float cz, float hx, float hy, float hz, float yaw, float pitch) {
            this.name = name; this.cx = cx; this.cy = cy; this.cz = cz;
            this.hx = hx; this.hy = hy; this.hz = hz; this.yaw = yaw; this.pitch = pitch;
            cy_ = (float) Math.cos(yaw); sy_ = (float) Math.sin(yaw);
            cp = (float) Math.cos(pitch); sp = (float) Math.sin(pitch);
        }

        float hit(float ox, float oy, float oz, float dx, float dy, float dz, float t, float[] normalY) {
            float px = ox - (cx + dx(t)), py = oy - cy, pz = oz - (cz + dz(t));
            float lx = cy_ * px + sy_ * pz, lz = -sy_ * px + cy_ * pz;
            float ldx = cy_ * dx + sy_ * dz, ldz = -sy_ * dx + cy_ * dz;
            float ly = cp * py + sp * lz, lz2 = -sp * py + cp * lz;
            float ldy = cp * dy + sp * ldz, ldz2 = -sp * dy + cp * ldz;
            float[] o = {lx, ly, lz2}, d = {ldx, ldy, ldz2}, h = {hx, hy, hz};
            float tmin = 0f, tmax = Float.POSITIVE_INFINITY;
            int axis = -1;
            for (int a = 0; a < 3; a++) {
                if (Math.abs(d[a]) < 1e-9f) {
                    if (o[a] < -h[a] || o[a] > h[a]) return Float.POSITIVE_INFINITY;
                    continue;
                }
                float t1 = (-h[a] - o[a]) / d[a], t2 = (h[a] - o[a]) / d[a];
                if (t1 > t2) { float tt = t1; t1 = t2; t2 = tt; }
                if (t1 > tmin) { tmin = t1; axis = a; }
                if (t2 < tmax) tmax = t2;
                if (tmin > tmax) return Float.POSITIVE_INFINITY;
            }
            if (axis < 0 || tmin <= 1e-4f) return Float.POSITIVE_INFINITY;
            normalY[0] = axis == 1 ? (d[1] < 0 ? cp : -cp) : (axis == 2 ? (d[2] < 0 ? -sp : sp) : 0f);
            return tmin;
        }

        boolean touches(float x, float z, float r, float t) {
            if (walkable) return false;
            float top = cy + hy * cp + hz * Math.abs(sp), bot = cy - hy * cp - hz * Math.abs(sp);
            if (top < 0.05f || bot > 1.8f) return false;
            float px = x - (cx + dx(t)), pz = z - (cz + dz(t));
            float lx = cy_ * px + sy_ * pz, lz = -sy_ * px + cy_ * pz;
            float qx = Math.max(-hx, Math.min(hx, lx)), qz = Math.max(-hz * cp, Math.min(hz * cp, lz));
            return (lx - qx) * (lx - qx) + (lz - qz) * (lz - qz) < r * r;
        }

        String describe(float t) {
            return String.format(Locale.US, "box|%s|%.3f|%.3f|%.3f|%.3f|%.3f|%.3f|%.4f|%.4f|%b|%b",
                    name, cx + dx(t), cy, cz + dz(t), hx, hy, hz, yaw, pitch, walkable, seenByDepth);
        }
    }

    /** Upright cylinder: pole, tree trunk, person, bin. */
    static final class Cyl extends Shape {
        final float cx, cz, r, y0, y1;
        Cyl(String name, float cx, float cz, float r, float y0, float y1) {
            this.name = name; this.cx = cx; this.cz = cz; this.r = r; this.y0 = y0; this.y1 = y1;
        }

        float hit(float ox, float oy, float oz, float dx, float dy, float dz, float t, float[] normalY) {
            float px = ox - (cx + dx(t)), pz = oz - (cz + dz(t));
            float best = Float.POSITIVE_INFINITY;
            float a = dx * dx + dz * dz;
            if (a > 1e-12f) {
                float b = 2 * (px * dx + pz * dz), c = px * px + pz * pz - r * r;
                float disc = b * b - 4 * a * c;
                if (disc >= 0) {
                    float tt = (-b - (float) Math.sqrt(disc)) / (2 * a);
                    if (tt > 1e-4f) {
                        float y = oy + dy * tt;
                        if (y >= y0 && y <= y1) { best = tt; normalY[0] = 0f; }
                    }
                }
            }
            if (Math.abs(dy) > 1e-9f) {        // top cap
                float tt = (y1 - oy) / dy;
                if (tt > 1e-4f && tt < best) {
                    float hx = px + dx * tt, hz = pz + dz * tt;
                    if (hx * hx + hz * hz <= r * r) { best = tt; normalY[0] = 1f; }
                }
            }
            return best;
        }

        boolean touches(float x, float z, float rr, float t) {
            if (y1 < 0.05f || y0 > 1.8f) return false;
            float px = x - (cx + dx(t)), pz = z - (cz + dz(t));
            return px * px + pz * pz < (r + rr) * (r + rr);
        }

        String describe(float t) {
            return String.format(Locale.US, "cyl|%s|%.3f|%.3f|%.3f|%.3f|%.3f|%b", name, cx + dx(t), cz + dz(t), r, y0, y1, seenByDepth);
        }
    }

    final List<Shape> shapes = new ArrayList<>();
    final String title;
    float lightLoss = 0f;        // 0..1: share of depth pixels lost to darkness / no texture

    VirtualRoom(String title) { this.title = title; }

    <T extends Shape> T add(T s) { shapes.add(s); return s; }

    VirtualRoom box(String name, float x1, float y1, float z1, float x2, float y2, float z2) {
        add(new Box(name, (x1 + x2) / 2, (y1 + y2) / 2, (z1 + z2) / 2,
                Math.abs(x2 - x1) / 2, Math.abs(y2 - y1) / 2, Math.abs(z2 - z1) / 2, 0f, 0f));
        return this;
    }

    /** A box standing on the floor, turned by yawDeg about its centre. */
    VirtualRoom boxTurned(String name, float cx, float cz, float w, float d, float h, float yawDeg) {
        add(new Box(name, cx, h / 2, cz, w / 2, h / 2, d / 2, (float) Math.toRadians(yawDeg), 0f));
        return this;
    }

    /** Raised box (hanging sign, desk top, branch). */
    VirtualRoom slab(String name, float x1, float z1, float x2, float z2, float yBottom, float yTop) {
        return box(name, x1, yBottom, z1, x2, yTop, z2);
    }

    /** Floor whose top is at height y (walkable). */
    VirtualRoom floor(float x1, float z1, float x2, float z2, float y, boolean glossy) {
        // solid ground (2 m deep) so holes and stair risers have walls
        Box b = add(new Box(glossy ? "floor (shiny)" : "floor", (x1 + x2) / 2, y - 1.0f, (z1 + z2) / 2,
                Math.abs(x2 - x1) / 2, 1.0f, Math.abs(z2 - z1) / 2, 0f, 0f));
        b.glossy = glossy; b.walkable = true;
        return this;
    }

    /** Raised walkable block (step, kerb, platform): top at y. */
    VirtualRoom step(String name, float x1, float z1, float x2, float z2, float y) {
        Box b = add(new Box(name, (x1 + x2) / 2, y / 2 - 0.02f, (z1 + z2) / 2,
                Math.abs(x2 - x1) / 2, y / 2 + 0.02f, Math.abs(z2 - z1) / 2, 0f, 0f));
        b.walkable = true;
        return this;
    }

    /** Ramp along -Z from z1 (height yStart) to z2 (height yEnd), x1..x2 wide (walkable). */
    VirtualRoom ramp(String name, float x1, float x2, float z1, float z2, float yStart, float yEnd) {
        float len = Math.abs(z2 - z1), rise = yEnd - yStart;
        float slope = (float) Math.atan2(rise, len);
        float slab = 0.3f;
        float midY = (yStart + yEnd) / 2 - slab / 2 * (float) Math.cos(slope);
        float half = (float) Math.hypot(len, rise) / 2;
        Box b = add(new Box(name, (x1 + x2) / 2, midY, (z1 + z2) / 2, Math.abs(x2 - x1) / 2, slab / 2, half, 0f, slope));
        b.walkable = true;
        return this;
    }

    VirtualRoom wall(String name, float x1, float z1, float x2, float z2, float height) {
        float len = (float) Math.hypot(x2 - x1, z2 - z1);
        float yaw = (float) Math.atan2(z2 - z1, x2 - x1);
        add(new Box(name, (x1 + x2) / 2, height / 2, (z1 + z2) / 2, len / 2, height / 2, 0.05f, yaw, 0f));
        return this;
    }

    VirtualRoom glass(String name, float x1, float z1, float x2, float z2, float height) {
        wall(name, x1, z1, x2, z2, height);
        shapes.get(shapes.size() - 1).seenByDepth = false;
        return this;
    }

    VirtualRoom cyl(String name, float cx, float cz, float r, float y0, float y1) {
        add(new Cyl(name, cx, cz, r, y0, y1));
        return this;
    }

    /** Standing / walking person: body cylinder. */
    Cyl person(String name, float cx, float cz) {
        return add(new Cyl(name, cx, cz, 0.22f, 0f, 1.7f));
    }

    float cast(float ox, float oy, float oz, float dx, float dy, float dz, float t, boolean depthCam, float[] ny, Shape[] hitOut) {
        float best = Float.POSITIVE_INFINITY;
        Shape hs = null;
        float hn = 0;
        for (Shape s : shapes) {
            if (depthCam && !s.seenByDepth) continue;
            float tb = s.hit(ox, oy, oz, dx, dy, dz, t, ny);
            if (tb < best) { best = tb; hs = s; hn = ny[0]; }
        }
        ny[0] = hn;
        if (hitOut != null) hitOut[0] = hs;
        return best;
    }

    boolean bodyTouches(float x, float z, float r, float t) {
        for (Shape s : shapes) if (s.touches(x, z, r, t)) return true;
        return false;
    }

    String touching(float x, float z, float r, float t) {
        for (Shape s : shapes) if (s.touches(x, z, r, t)) return s.name;
        return null;
    }

    /** Chest-mounted phone camera that produces ARCore-like raw depth + confidence. */
    static final class Camera {
        static final int W = 120, H = 160;                 // portrait raw-depth image
        static final float F = 125.6f;                     // ~51 x 65 degree field of view
        final Random rnd;
        final float noise;
        Camera(long seed, float noise) { rnd = new Random(seed); this.noise = noise; }

        void render(VirtualRoom room, float t, float x, float y, float z, float yawDeg, float pitchDownDeg,
                    float rollDeg, FrameData fd) {
            fd.hasDepth = true;
            fd.hasConfidence = true;
            fd.tracking = true;
            fd.depthWidth = W; fd.depthHeight = H;
            fd.texW = W; fd.texH = H; fd.texFx = F; fd.texFy = F; fd.texCx = W / 2f; fd.texCy = H / 2f;
            if (fd.depth.length != W * H) { fd.depth = new short[W * H]; fd.confidence = new byte[W * H]; }
            fd.floorY = Float.NaN;                         // no ARCore plane: depth only (worst case)
            fd.texToImage[0] = 0; fd.texToImage[1] = 0; fd.texToImage[2] = 1; fd.texToImage[3] = 0;
            fd.texToImage[4] = 0; fd.texToImage[5] = 1;

            double yaw = Math.toRadians(yawDeg), p = Math.toRadians(pitchDownDeg), r = Math.toRadians(rollDeg);
            float fx = (float) (Math.sin(yaw) * Math.cos(p)), fy = (float) -Math.sin(p), fz = (float) (-Math.cos(yaw) * Math.cos(p));
            float rx0 = (float) Math.cos(yaw), rz0 = (float) Math.sin(yaw);
            float ux0 = -rz0 * fy, uy0 = rz0 * fx - rx0 * fz, uz0 = rx0 * fy;     // up = right x forward
            float cr = (float) Math.cos(r), sr = (float) Math.sin(r);
            float rx = cr * rx0 + sr * ux0, ry = sr * uy0, rz = cr * rz0 + sr * uz0;
            float ux = -sr * rx0 + cr * ux0, uy = cr * uy0, uz = -sr * rz0 + cr * uz0;
            float[] m = fd.pose;
            m[0] = rx; m[1] = ry; m[2] = rz; m[3] = 0;
            m[4] = ux; m[5] = uy; m[6] = uz; m[7] = 0;
            m[8] = -fx; m[9] = -fy; m[10] = -fz; m[11] = 0;
            m[12] = x; m[13] = y; m[14] = z; m[15] = 1;

            float[] ny = new float[1];
            Shape[] hs = new Shape[1];
            for (int v = 0; v < H; v++) {
                float cy = -((v + 0.5f) - H / 2f) / F;
                for (int u = 0; u < W; u++) {
                    float cx = ((u + 0.5f) - W / 2f) / F;
                    float dx = rx * cx + ux * cy + fx, dy = ry * cx + uy * cy + fy, dz = rz * cx + uz * cy + fz;
                    int idx = v * W + u;
                    float tt = room.cast(x, y, z, dx, dy, dz, t, true, ny, hs);
                    float depth = tt;
                    int conf = 160 + rnd.nextInt(96);
                    if (hs[0] != null && hs[0].glossy && ny[0] > 0.5f && rnd.nextFloat() < 0.35f) {
                        float hx = x + dx * tt, hy = y + dy * tt, hz = z + dz * tt;
                        Shape floor = hs[0];
                        float t2 = Float.POSITIVE_INFINITY;
                        for (Shape s : room.shapes) {
                            if (s == floor || !s.seenByDepth) continue;
                            float tb = s.hit(hx, hy + 1e-3f, hz, dx, -dy, dz, t, ny);
                            if (tb < t2) t2 = tb;
                        }
                        if (t2 < 8f) {
                            depth = tt + t2;
                            conf = rnd.nextFloat() < 0.25f ? 120 + rnd.nextInt(136) : rnd.nextInt(110);
                        }
                    }
                    if (!(depth < 6f) || rnd.nextFloat() < room.lightLoss) { fd.depth[idx] = 0; fd.confidence[idx] = 0; continue; }
                    float sigma = noise * (1f + 1.5f * room.lightLoss) * (0.006f + 0.012f * depth * depth);
                    depth += (float) rnd.nextGaussian() * sigma;
                    if (rnd.nextFloat() < noise * (0.03f + 0.04f * depth)) { fd.depth[idx] = 0; fd.confidence[idx] = 0; continue; }
                    if (rnd.nextFloat() < noise * 0.06f) conf = rnd.nextInt(110);
                    fd.depth[idx] = (short) Math.max(1, Math.min(65535, Math.round(depth * 1000f)));
                    fd.confidence[idx] = (byte) conf;
                }
            }
        }
    }

    /**
     * The belt: HC-SR04 forward (waist height, level, ~15 degree cone) and floor (tilted down to meet
     * the floor ~1.2 m ahead). Mimics firmware 3: 8-reading windows, < 20 cm ignored, drop / step
     * against the calibrated floor distance.
     */
    static final class Belt {
        static final float HEIGHT = 1.0f, FLOOR_AHEAD = 1.2f, RANGE = 4.0f;
        final Random rnd;
        final float[] fwdWin = new float[8], floorWin = new float[8];
        float base = Float.NaN;
        int forwardCm = -1; boolean drop, step;
        Belt(long seed) {
            rnd = new Random(seed);
            java.util.Arrays.fill(fwdWin, -1f);
            java.util.Arrays.fill(floorWin, -1f);
        }

        /** One ping of each sensor (firmware 3 pings each sensor every 80 ms). */
        void update(VirtualRoom room, float t, float x, float ground, float z, float yawDeg) {
            double yaw = Math.toRadians(yawDeg);
            float fx = (float) Math.sin(yaw), fz = (float) -Math.cos(yaw);
            float[] ny = new float[1];
            float best = Float.POSITIVE_INFINITY;
            for (int a = -2; a <= 2; a++) for (int e = -1; e <= 1; e++) {
                double ha = Math.toRadians(a * 3.75), va = Math.toRadians(e * 7.0);
                float dx = (float) (Math.sin(yaw + ha) * Math.cos(va)), dy = (float) Math.sin(va), dz = (float) (-Math.cos(yaw + ha) * Math.cos(va));
                float d = room.cast(x, ground + HEIGHT, z, dx, dy, dz, t, false, ny, null);
                if (d < best) best = d;
            }
            float fwd = best < RANGE ? best + (float) rnd.nextGaussian() * 0.01f : -1f;
            if (rnd.nextFloat() < 0.08f) fwd = -1f;
            float pitch = (float) Math.atan2(HEIGHT, FLOOR_AHEAD);
            float dx = fx * (float) Math.cos(pitch), dy = -(float) Math.sin(pitch), dz = fz * (float) Math.cos(pitch);
            float fl = room.cast(x, ground + HEIGHT, z, dx, dy, dz, t, false, ny, null);
            float floor = fl < RANGE ? fl + (float) rnd.nextGaussian() * 0.01f : -1f;
            if (Float.isNaN(base)) base = (float) Math.hypot(HEIGHT, FLOOR_AHEAD);   // calibrated on level floor

            System.arraycopy(fwdWin, 1, fwdWin, 0, 7); fwdWin[7] = fwd;
            System.arraycopy(floorWin, 1, floorWin, 0, 7); floorWin[7] = floor;
            float[] v = new float[8]; int k = 0;
            for (float f : fwdWin) if (f >= 0.20f) v[k++] = f;
            if (k >= 3) { java.util.Arrays.sort(v, 0, k); forwardCm = Math.round(v[k / 2] * 100); } else forwardCm = -1;
            int answered = 0, deeper = 0, shallower = 0;
            for (int i = 2; i < 8; i++) {
                float f = floorWin[i];
                if (f < 0) continue;
                answered++;
                if (f > base + 0.30f) deeper++;
                if (f < base - 0.25f) shallower++;
            }
            drop = answered >= 6 && deeper >= 4 && floorWin[7] > base + 0.30f;
            step = answered >= 4 && shallower >= 4;
        }
    }
}
