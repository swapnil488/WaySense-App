package com.waysense.app;

import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.HttpURLConnection;
import java.net.URL;

import android.content.Context;
import android.graphics.Bitmap;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.google.common.util.concurrent.FutureCallback;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import com.google.common.util.concurrent.MoreExecutors;
import com.google.firebase.ai.FirebaseAI;
import com.google.firebase.ai.GenerativeModel;
import com.google.firebase.ai.java.GenerativeModelFutures;
import com.google.firebase.ai.type.Content;
import com.google.firebase.ai.type.GenerateContentResponse;
import com.google.firebase.ai.type.GenerativeBackend;
import com.google.mlkit.genai.common.DownloadCallback;
import com.google.mlkit.genai.common.FeatureStatus;
import com.google.mlkit.genai.common.GenAiException;
import com.google.mlkit.genai.imagedescription.ImageDescriber;
import com.google.mlkit.genai.imagedescription.ImageDescriberOptions;
import com.google.mlkit.genai.imagedescription.ImageDescription;
import com.google.mlkit.genai.imagedescription.ImageDescriptionRequest;
import com.google.mlkit.genai.imagedescription.ImageDescriptionResult;

import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Look mode. Online: Gemini gives a full description or answers a question. With a Gemini API key
 * (assets/gemini_api_key.txt, a free-tier AI Studio project) it calls the Gemini API directly;
 * without one it goes through Firebase AI Logic. The question
 * about the picture. Offline: Gemini Nano on the phone (ML Kit GenAI) gives one short sentence.
 * Results arrive on the main thread.
 */
final class SceneDescriber {

    interface Callback {
        void onAnswer(String text);
        void onFailed(String why);
    }

    private static final String TAG = "WaySense";
    private static final String[] MODELS = {"gemini-3.5-flash", "gemini-2.5-flash"};
    private static final long ONLINE_TIMEOUT_S = 20;

    private static final String DESCRIBE_PROMPT =
            "You are the eyes of a blind person. This photo is from a phone worn on their chest, "
            + "looking where they are walking. In 2 or 3 short spoken sentences, say what is in front of them, "
            + "most important first: steps, obstacles, doors, people, vehicles. Say where things are "
            + "(left, ahead, right) and roughly how far, in steps or metres. Read out any important sign or "
            + "label. Plain sentences only, no lists, no markdown.";

    private static final String QUESTION_PROMPT =
            "You are the eyes of a blind person. This photo is from a phone worn on their chest. "
            + "They ask: \"%s\". Answer from the photo in 1 to 3 short spoken sentences. If the photo "
            + "doesn't show the answer, say so and suggest how to point the camera. Plain sentences only, no markdown.";

    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Executor background = Executors.newSingleThreadExecutor();
    private ImageDescriber nano;
    private int modelIndex;
    private volatile boolean nanoReady, nanoDownloading;

    // Direct Gemini API (free tier). 2.5 models are closed to new projects; flash-lite with low
    // thinking answered in about 1 s in testing (default thinking took 8 s).
    private static final String[] DIRECT_MODELS = {"gemini-3.5-flash-lite", "gemini-3.5-flash"};
    private volatile String apiKey = "";
    private int directIndex;

    SceneDescriber(Context context) {
        this.context = context.getApplicationContext();
    }

    void setApiKey(String key) { apiKey = key == null ? "" : key.trim(); }

    /** Checks / downloads the offline model; call when entering Look mode. */
    void prepare(Callback status) {
        background.execute(() -> {
            try {
                if (nano == null) nano = ImageDescription.getClient(ImageDescriberOptions.builder(context).build());
                int st = nano.checkFeatureStatus().get();
                if (st == FeatureStatus.AVAILABLE) nanoReady = true;
                else if (st == FeatureStatus.DOWNLOADABLE && !nanoDownloading) {
                    nanoDownloading = true;
                    nano.downloadFeature(new DownloadCallback() {
                        @Override public void onDownloadStarted(long bytes) { }
                        @Override public void onDownloadProgress(long done) { }
                        @Override public void onDownloadFailed(GenAiException e) { nanoDownloading = false; }
                        @Override public void onDownloadCompleted() { nanoDownloading = false; nanoReady = true; }
                    });
                    if (!online()) main.post(() -> status.onAnswer("Downloading the offline describer. This takes a few minutes, once."));
                } else if (st == FeatureStatus.DOWNLOADING) {
                    nanoDownloading = true;
                }
            } catch (Throwable t) {
                Log.w(TAG, "Offline describer unavailable", t);
            }
        });
    }

    boolean onlineAvailable() {
        return online() && (!apiKey.isEmpty() || FirebaseSetup.init(context));
    }

    /** Describe the picture. Online if possible, else the offline model. */
    void describe(Bitmap image, Callback cb) {
        if (onlineAvailable()) askGemini(image, DESCRIBE_PROMPT, cb, true);
        else describeOffline(image, cb);
    }

    /** Answer a spoken question about the picture (needs internet). */
    void ask(Bitmap image, String question, Callback cb) {
        if (onlineAvailable()) {
            askGemini(image, String.format(QUESTION_PROMPT, question.replace("\"", "'")), cb, false);
        } else {
            describeOffline(image, new Callback() {
                @Override public void onAnswer(String text) { cb.onAnswer("Questions need the internet. Here is a short description: " + text); }
                @Override public void onFailed(String why) { cb.onFailed(why.isEmpty() ? "Questions need the internet." : why); }
            });
        }
    }

    /** A spoken reason that says what actually went wrong (it used to blame the internet for everything). */
    static String whyFailed(Throwable t, String msg) {
        lastError = t.getClass().getSimpleName() + ": " + msg;
        if (msg.contains("prepayment") || msg.contains("credits") || msg.contains("billing"))
            return "Gemini's credit has run out. The project's Gemini billing needs topping up.";
        if (msg.contains("api key not valid") || msg.contains("api_key_invalid"))
            return "The Gemini key isn't valid. Check the key in the app's assets.";
        if (msg.contains("429") || msg.contains("quota") || msg.contains("resource_exhausted") || msg.contains("rate limit"))
            return "Gemini is busy or over its limit. Try again in a minute.";
        if (msg.contains("app check") || msg.contains("403") || msg.contains("permission"))
            return "Gemini refused the request. Check App Check and the API in the Firebase console.";
        if (t instanceof java.util.concurrent.TimeoutException)
            return "Gemini took too long to answer. The connection may be slow.";
        if (msg.contains("unable to resolve host") || msg.contains("unknownhost") || msg.contains("network")
                || msg.contains("failed to connect"))
            return "Can't reach Gemini. Check the internet connection.";
        return "Gemini didn't answer. Long-press the mode chip to see the error.";
    }

    /** Gemini API over HTTPS with the key (background thread). */
    private void askDirect(Bitmap image, String prompt, Callback cb, boolean fallbackOffline) {
        HttpURLConnection c = null;
        try {
            java.io.ByteArrayOutputStream jpg = new java.io.ByteArrayOutputStream();
            image.compress(Bitmap.CompressFormat.JPEG, 80, jpg);
            JSONObject body = new JSONObject()
                    .put("contents", new JSONArray().put(new JSONObject().put("parts", new JSONArray()
                            .put(new JSONObject().put("inline_data", new JSONObject()
                                    .put("mime_type", "image/jpeg")
                                    .put("data", Base64.encodeToString(jpg.toByteArray(), Base64.NO_WRAP))))
                            .put(new JSONObject().put("text", prompt)))))
                    .put("generationConfig", new JSONObject()
                            .put("thinkingConfig", new JSONObject().put("thinkingLevel", "low")));
            String model = DIRECT_MODELS[directIndex];
            c = (HttpURLConnection) new URL("https://generativelanguage.googleapis.com/v1beta/models/"
                    + model + ":generateContent").openConnection();
            c.setConnectTimeout(10_000);
            c.setReadTimeout((int) ONLINE_TIMEOUT_S * 1000);
            c.setDoOutput(true);
            c.setRequestMethod("POST");
            c.setRequestProperty("Content-Type", "application/json");
            c.setRequestProperty("x-goog-api-key", apiKey);
            try (java.io.OutputStream out = c.getOutputStream()) {
                out.write(body.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            int code = c.getResponseCode();
            java.io.InputStream in = code < 400 ? c.getInputStream() : c.getErrorStream();
            String text = in == null ? "" : new String(readAll(in), java.nio.charset.StandardCharsets.UTF_8);
            if (code == 404 && directIndex + 1 < DIRECT_MODELS.length) {
                directIndex++;                                 // model retired: try the next one
                askDirect(image, prompt, cb, fallbackOffline);
                return;
            }
            if (code >= 400) throw new java.io.IOException("HTTP " + code + " " + text);
            StringBuilder answer = new StringBuilder();
            JSONArray parts = new JSONObject(text).getJSONArray("candidates").getJSONObject(0)
                    .getJSONObject("content").getJSONArray("parts");
            for (int i = 0; i < parts.length(); i++) {
                JSONObject p = parts.getJSONObject(i);
                if (!p.optBoolean("thought", false)) answer.append(p.optString("text", ""));
            }
            String a = answer.toString().trim();
            main.post(() -> {
                if (a.isEmpty()) cb.onFailed("I couldn't describe that.");
                else cb.onAnswer(clean(a));
            });
        } catch (Throwable t) {
            Log.w(TAG, "Gemini (direct) failed", t);
            String msg = (t.getClass().getSimpleName() + ": " + t.getMessage()).toLowerCase();
            if (t instanceof java.net.SocketTimeoutException) msg += " timeout";
            if (fallbackOffline) { describeOffline(image, cb); return; }
            String why = t instanceof java.net.SocketTimeoutException
                    ? "Gemini took too long to answer. The connection may be slow." : whyFailed(t, msg);
            lastError = t.getClass().getSimpleName() + ": " + t.getMessage();
            main.post(() -> cb.onFailed(why));
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static byte[] readAll(java.io.InputStream in) throws java.io.IOException {
        java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        for (int n; (n = in.read(buf)) > 0; ) b.write(buf, 0, n);
        return b.toByteArray();
    }

    /** Last Gemini error, shown in settings. */
    static volatile String lastError = "";

    private void askGemini(Bitmap image, String prompt, Callback cb, boolean fallbackOffline) {
        if (!apiKey.isEmpty()) {
            background.execute(() -> askDirect(image, prompt, cb, fallbackOffline));
            return;
        }
        try {
            GenerativeModel gm = FirebaseAI.getInstance(GenerativeBackend.googleAI()).generativeModel(MODELS[modelIndex]);
            GenerativeModelFutures model = GenerativeModelFutures.from(gm);
            Content content = new Content.Builder().addImage(image).addText(prompt).build();
            ListenableFuture<GenerateContentResponse> f = Futures.withTimeout(model.generateContent(content),
                    ONLINE_TIMEOUT_S, TimeUnit.SECONDS, Executors.newSingleThreadScheduledExecutor());
            Futures.addCallback(f, new FutureCallback<GenerateContentResponse>() {
                @Override
                public void onSuccess(GenerateContentResponse r) {
                    String text = r.getText();
                    main.post(() -> {
                        if (text == null || text.trim().isEmpty()) cb.onFailed("I couldn't describe that.");
                        else cb.onAnswer(clean(text));
                    });
                }

                @Override
                public void onFailure(Throwable t) {
                    Log.w(TAG, "Gemini failed", t);
                    StringBuilder all = new StringBuilder();           // whole cause chain: the server text is often inside
                    for (Throwable c = t; c != null && all.length() < 2000; c = c.getCause())
                        all.append(c.getClass().getSimpleName()).append(": ").append(c.getMessage()).append(" | ");
                    String msg = all.toString().toLowerCase();
                    if ((msg.contains("not found") || msg.contains("404")) && modelIndex + 1 < MODELS.length) {
                        modelIndex++;                      // model name retired: try the next one
                        askGemini(image, prompt, cb, fallbackOffline);
                        return;
                    }
                    if (fallbackOffline) {
                        describeOffline(image, cb);
                        return;
                    }
                    main.post(() -> cb.onFailed(whyFailed(t, msg)));
                }
            }, MoreExecutors.directExecutor());
        } catch (Throwable t) {
            Log.w(TAG, "Gemini setup failed", t);
            if (fallbackOffline) describeOffline(image, cb);
            else main.post(() -> cb.onFailed("Gemini isn't set up yet."));
        }
    }

    private void describeOffline(Bitmap image, Callback cb) {
        background.execute(() -> {
            try {
                if (nano == null) nano = ImageDescription.getClient(ImageDescriberOptions.builder(context).build());
                int st = nano.checkFeatureStatus().get();
                if (st == FeatureStatus.UNAVAILABLE) {
                    main.post(() -> cb.onFailed("No internet, and this phone has no offline describer."));
                    return;
                }
                if (st != FeatureStatus.AVAILABLE) {
                    main.post(() -> cb.onFailed("No internet, and the offline describer is still downloading."));
                    return;
                }
                ImageDescriptionResult r = nano.runInference(ImageDescriptionRequest.builder(image).build()).get(20, TimeUnit.SECONDS);
                String text = r.getDescription();
                main.post(() -> {
                    if (text == null || text.trim().isEmpty()) cb.onFailed("I couldn't describe that.");
                    else cb.onAnswer(clean(text));
                });
            } catch (Throwable t) {
                Log.w(TAG, "Offline describer failed", t);
                main.post(() -> cb.onFailed("I couldn't describe that."));
            }
        });
    }

    private boolean online() {
        ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return false;
        NetworkCapabilities nc = cm.getNetworkCapabilities(cm.getActiveNetwork());
        return nc != null && nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                && nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
    }

    /** Text-to-speech reads markdown symbols aloud: strip them. */
    private static String clean(String s) {
        return s.replaceAll("[*_#`>]+", "").replaceAll("\\s+", " ").trim();
    }

    void close() {
        if (nano != null) nano.close();
    }
}
