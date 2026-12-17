package com.waysense.app;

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
 * Look mode. Online: Gemini (Firebase AI Logic) gives a full description or answers a question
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

    SceneDescriber(Context context) {
        this.context = context.getApplicationContext();
    }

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
        return online() && FirebaseSetup.init(context);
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

    private void askGemini(Bitmap image, String prompt, Callback cb, boolean fallbackOffline) {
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
                    String msg = String.valueOf(t.getMessage()).toLowerCase();
                    if ((msg.contains("not found") || msg.contains("404")) && modelIndex + 1 < MODELS.length) {
                        modelIndex++;                      // model name retired: try the next one
                        askGemini(image, prompt, cb, fallbackOffline);
                        return;
                    }
                    if (fallbackOffline) {
                        describeOffline(image, cb);
                        return;
                    }
                    main.post(() -> cb.onFailed(msg.contains("app check") || msg.contains("403")
                            ? "Gemini refused the request. Check App Check in the Firebase console."
                            : "Gemini didn't answer. Check the internet connection."));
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
