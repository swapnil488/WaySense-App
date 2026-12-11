package com.waysense.app;

import android.graphics.Bitmap;

/** YUV_420_888 -> ARGB bitmap (BT.601, integer math). */
final class YuvConverter {

    private int[] argb = new int[0];

    /** Converts into {@code reuse} if it has the right size, else returns a new bitmap. */
    public Bitmap toBitmap(FrameData d, Bitmap reuse) {
        int w = d.width, h = d.height;
        if (argb.length != w * h) argb = new int[w * h];
        byte[] yp = d.y, up = d.u, vp = d.v;
        int yRow = d.yRowStride, uvRow = d.uvRowStride, uvPix = d.uvPixelStride;
        for (int j = 0; j < h; j++) {
            int yOff = j * yRow;
            int uvOff = (j >> 1) * uvRow;
            int out = j * w;
            for (int i = 0; i < w; i++) {
                int yy = (yp[yOff + i] & 0xFF) - 16;
                if (yy < 0) yy = 0;
                int uvIndex = uvOff + (i >> 1) * uvPix;
                int uu = (up[uvIndex] & 0xFF) - 128;
                int vv = (vp[uvIndex] & 0xFF) - 128;
                int y1192 = 1192 * yy;
                int r = (y1192 + 1634 * vv);
                int g = (y1192 - 833 * vv - 400 * uu);
                int b = (y1192 + 2066 * uu);
                r = r < 0 ? 0 : (r > 262143 ? 262143 : r);
                g = g < 0 ? 0 : (g > 262143 ? 262143 : g);
                b = b < 0 ? 0 : (b > 262143 ? 262143 : b);
                argb[out + i] = 0xFF000000 | ((r << 6) & 0xFF0000) | ((g >> 2) & 0xFF00) | ((b >> 10) & 0xFF);
            }
        }
        Bitmap bmp = reuse;
        if (bmp == null || bmp.getWidth() != w || bmp.getHeight() != h) {
            bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        }
        bmp.setPixels(argb, 0, w, 0, 0, w, h);
        return bmp;
    }
}
