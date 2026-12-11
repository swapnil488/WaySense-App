package com.waysense.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import ai.onnxruntime.TensorInfo;

/**
 * COCO-pretrained YOLOv8n (Ultralytics ONNX export, 1x3xSxS in, 1x84xN out, no built-in NMS)
 * run with ONNX Runtime on the phone CPU. Not thread-safe: call detect() from one thread.
 */
final class YoloDetector implements AutoCloseable {

    // Test video: one-off false objects (microwave, bed, umbrella on an empty floor) were all below 0.6.
    private static final float CONF_THRESHOLD = 0.55f;
    private static final float PERSON_THRESHOLD = 0.45f;   // people are the model's most reliable class
    private static final float IOU_THRESHOLD = 0.45f;
    private static final int MAX_CANDIDATES = 150;

    private final OrtEnvironment env;
    private final OrtSession session;
    private final String inputName;
    private final int inputSize;
    private final int numChannels;
    private final int numAnchors;
    private final String[] labels;

    private final Bitmap letterbox;
    private final Canvas letterboxCanvas;
    private final Paint drawPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Matrix matrix = new Matrix();
    private final int[] pixels;
    private final float[] chw;
    private final FloatBuffer inputBuffer;
    private final long[] inputShape;
    private float[] output;

    static final class Result {
        final List<Detection> detections;
        final int frameWidth, frameHeight;   // upright frame the boxes are normalised to
        final long inferenceMs;

        Result(List<Detection> detections, int frameWidth, int frameHeight, long inferenceMs) {
            this.detections = detections;
            this.frameWidth = frameWidth;
            this.frameHeight = frameHeight;
            this.inferenceMs = inferenceMs;
        }
    }

    YoloDetector(Context context, String assetName) throws IOException, OrtException {
        env = OrtEnvironment.getEnvironment();
        OrtSession.SessionOptions options = new OrtSession.SessionOptions();
        options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
        options.setIntraOpNumThreads(Math.max(2, Math.min(4, Runtime.getRuntime().availableProcessors())));
        session = env.createSession(readAsset(context, assetName), options);

        inputName = session.getInputNames().iterator().next();
        long[] inShape = ((TensorInfo) session.getInputInfo().get(inputName).getInfo()).getShape();
        inputSize = (int) inShape[2];
        String outputName = session.getOutputNames().iterator().next();
        long[] outShape = ((TensorInfo) session.getOutputInfo().get(outputName).getInfo()).getShape();
        numChannels = (int) outShape[1];
        numAnchors = (int) outShape[2];

        int numClasses = numChannels - 4;
        labels = new String[numClasses];
        for (int i = 0; i < numClasses; i++) labels[i] = "object";
        try {
            String names = session.getMetadata().getCustomMetadata().get("names");
            if (names != null) {
                Matcher m = Pattern.compile("(\\d+):\\s*'([^']*)'").matcher(names);
                while (m.find()) {
                    int idx = Integer.parseInt(m.group(1));
                    if (idx >= 0 && idx < numClasses) labels[idx] = m.group(2);
                }
            }
        } catch (OrtException ignored) {
        }

        letterbox = Bitmap.createBitmap(inputSize, inputSize, Bitmap.Config.ARGB_8888);
        letterboxCanvas = new Canvas(letterbox);
        pixels = new int[inputSize * inputSize];
        chw = new float[3 * inputSize * inputSize];
        inputBuffer = ByteBuffer.allocateDirect(4 * chw.length).order(ByteOrder.nativeOrder()).asFloatBuffer();
        inputShape = new long[]{1, 3, inputSize, inputSize};
        output = new float[numChannels * numAnchors];
    }

    /**
     * @param src             camera frame as delivered by the sensor (not yet rotated)
     * @param rotationDegrees rotation that makes the frame upright (0/90/180/270)
     */
    Result detect(Bitmap src, int rotationDegrees) throws OrtException {
        final int s = inputSize;
        int w = src.getWidth(), h = src.getHeight();
        boolean swap = rotationDegrees == 90 || rotationDegrees == 270;
        int uw = swap ? h : w, uh = swap ? w : h;

        // Rotate + scale + letterbox in one draw (same letterboxing Ultralytics trains with).
        float scale = Math.min((float) s / uw, (float) s / uh);
        float padX = (s - uw * scale) / 2f, padY = (s - uh * scale) / 2f;
        matrix.reset();
        matrix.postTranslate(-w / 2f, -h / 2f);
        matrix.postRotate(rotationDegrees);
        matrix.postScale(scale, scale);
        matrix.postTranslate(s / 2f, s / 2f);
        letterboxCanvas.drawColor(Color.rgb(114, 114, 114));
        letterboxCanvas.drawBitmap(src, matrix, drawPaint);

        letterbox.getPixels(pixels, 0, s, 0, 0, s, s);
        int plane = s * s;
        for (int i = 0; i < plane; i++) {
            int p = pixels[i];
            chw[i] = ((p >> 16) & 0xFF) / 255f;
            chw[plane + i] = ((p >> 8) & 0xFF) / 255f;
            chw[2 * plane + i] = (p & 0xFF) / 255f;
        }
        inputBuffer.rewind();
        inputBuffer.put(chw);
        inputBuffer.rewind();

        long t0 = System.nanoTime();
        try (OnnxTensor input = OnnxTensor.createTensor(env, inputBuffer, inputShape);
             OrtSession.Result result = session.run(Collections.singletonMap(inputName, input))) {
            FloatBuffer out = ((OnnxTensor) result.get(0)).getFloatBuffer();
            if (output.length != out.remaining()) output = new float[out.remaining()];
            out.get(output);
        }
        long ms = (System.nanoTime() - t0) / 1_000_000L;
        return new Result(decode(padX, padY, scale, uw, uh), uw, uh, ms);
    }

    private List<Detection> decode(float padX, float padY, float scale, int uw, int uh) {
        final int n = numAnchors, numClasses = numChannels - 4;
        List<Detection> candidates = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            int bestCls = -1;
            float best = 0f;
            for (int c = 0; c < numClasses; c++) {
                float v = output[(4 + c) * n + i];
                if (v > best) { best = v; bestCls = c; }
            }
            if (bestCls < 0 || best < ("person".equals(labels[bestCls]) ? PERSON_THRESHOLD : CONF_THRESHOLD)) continue;
            float cx = output[i], cy = output[n + i], bw = output[2 * n + i], bh = output[3 * n + i];
            RectF box = new RectF(
                    clamp(((cx - bw / 2f) - padX) / scale / uw),
                    clamp(((cy - bh / 2f) - padY) / scale / uh),
                    clamp(((cx + bw / 2f) - padX) / scale / uw),
                    clamp(((cy + bh / 2f) - padY) / scale / uh));
            if (box.width() <= 0f || box.height() <= 0f) continue;
            candidates.add(new Detection(bestCls, labels[bestCls], best, box));
        }
        return nms(candidates);
    }

    private static List<Detection> nms(List<Detection> dets) {
        Collections.sort(dets, (a, b) -> Float.compare(b.score, a.score));
        if (dets.size() > MAX_CANDIDATES) dets = new ArrayList<>(dets.subList(0, MAX_CANDIDATES));
        List<Detection> kept = new ArrayList<>();
        boolean[] removed = new boolean[dets.size()];
        for (int i = 0; i < dets.size(); i++) {
            if (removed[i]) continue;
            Detection a = dets.get(i);
            kept.add(a);
            for (int j = i + 1; j < dets.size(); j++) {
                if (!removed[j] && a.cls == dets.get(j).cls && iou(a.box, dets.get(j).box) > IOU_THRESHOLD) {
                    removed[j] = true;
                }
            }
        }
        return kept;
    }

    private static float iou(RectF a, RectF b) {
        float ix = Math.max(0f, Math.min(a.right, b.right) - Math.max(a.left, b.left));
        float iy = Math.max(0f, Math.min(a.bottom, b.bottom) - Math.max(a.top, b.top));
        float inter = ix * iy;
        float union = a.width() * a.height() + b.width() * b.height() - inter;
        return union <= 0f ? 0f : inter / union;
    }

    private static float clamp(float v) { return Math.max(0f, Math.min(1f, v)); }

    private static byte[] readAsset(Context context, String name) throws IOException {
        try (InputStream in = context.getAssets().open(name);
             ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[1 << 16];
            int r;
            while ((r = in.read(buf)) != -1) bos.write(buf, 0, r);
            return bos.toByteArray();
        }
    }

    @Override
    public void close() {
        try {
            session.close();
        } catch (OrtException ignored) {
        }
    }
}
