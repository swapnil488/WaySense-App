package com.waysense.app;

import android.content.BroadcastReceiver;
import android.content.IntentFilter;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;

import java.util.ArrayList;
import java.util.Locale;

/**
 * One spoken phrase at a time (hold volume down, then speak). Uses the phone's speech
 * recogniser; works offline if the language pack is downloaded. Main thread only.
 *
 * Bluetooth earbuds: if a headset microphone is connected, the call-audio link (SCO) is opened
 * for the moment of listening so the recogniser hears the earbud mic (better in street noise),
 * then closed again so speech goes back to normal earbud audio. If the link doesn't come up
 * within ~2 s, the phone's own mic is used.
 */
final class VoiceInput {

    interface Callback {
        void onText(String text);
        void onFailed(String why);
        /** Mic is ready: play the "speak now" beep. earbuds = the earbud mic is in use. */
        default void onReady(boolean earbuds) { }
    }

    private static final long ROUTE_TIMEOUT_MS = 2000;
    private static final long SETTLE_MS = 300;      // SCO reported up a moment before audio flows
    private final AudioManager audio;
    private final Handler main = new Handler(Looper.getMainLooper());
    private boolean routed, routing;
    private int oldMode = AudioManager.MODE_NORMAL;
    private BroadcastReceiver scoReceiver;
    private Runnable routeTimeout;
    private AudioManager.OnCommunicationDeviceChangedListener commListener;

    private final Context context;
    private SpeechRecognizer recognizer;
    private boolean listening;

    VoiceInput(Context context) {
        this.context = context.getApplicationContext();
        audio = (AudioManager) this.context.getSystemService(Context.AUDIO_SERVICE);
    }

    /** A Bluetooth headset microphone is connected. */
    boolean earbudMicAvailable() {
        if (audio == null) return false;
        for (AudioDeviceInfo d : audio.getDevices(AudioManager.GET_DEVICES_INPUTS))
            if (d.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) return true;
        return false;
    }

    boolean available() {
        return SpeechRecognizer.isRecognitionAvailable(context);
    }

    boolean isListening() { return listening; }

    void listen(Callback cb) {
        if (listening || routing) return;
        if (!available()) { cb.onFailed("Speech recognition is not available on this phone."); return; }
        if (earbudMicAvailable()) {
            routing = true;
            openEarbudMic(ok -> {
                routing = false;
                cb.onReady(ok);
                main.postDelayed(() -> start(cb), 250);   // after the beep, so it isn't heard as speech
            });
        } else {
            cb.onReady(false);
            main.postDelayed(() -> start(cb), 250);
        }
    }

    private void start(Callback outer) {
        Callback cb = new Callback() {                       // always give the mic back afterwards
            @Override public void onText(String text) { closeEarbudMic(); outer.onText(text); }
            @Override public void onFailed(String why) { closeEarbudMic(); outer.onFailed(why); }
        };
        if (recognizer == null) recognizer = SpeechRecognizer.createSpeechRecognizer(context);
        recognizer.setRecognitionListener(new RecognitionListener() {
            @Override public void onReadyForSpeech(Bundle params) { }
            @Override public void onBeginningOfSpeech() { }
            @Override public void onRmsChanged(float rmsdB) { }
            @Override public void onBufferReceived(byte[] buffer) { }
            @Override public void onEndOfSpeech() { }
            @Override public void onPartialResults(Bundle partialResults) { }
            @Override public void onEvent(int eventType, Bundle params) { }

            @Override
            public void onError(int error) {
                listening = false;
                cb.onFailed(error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                        ? "I didn't catch that."
                        : error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS
                        ? "WaySense needs microphone permission."
                        : "Speech recognition failed.");
            }

            @Override
            public void onResults(Bundle results) {
                listening = false;
                ArrayList<String> list = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                if (list == null || list.isEmpty() || list.get(0).trim().isEmpty()) cb.onFailed("I didn't catch that.");
                else cb.onText(list.get(0).trim());
            }
        });
        Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag());
        intent.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1);
        listening = true;
        recognizer.startListening(intent);
    }

    void cancel() {
        if (recognizer != null && listening) recognizer.cancel();
        listening = false;
        closeEarbudMic();
    }

    void destroy() {
        if (recognizer != null) recognizer.destroy();
        recognizer = null;
        listening = false;
        closeEarbudMic();
    }

    // ---------------- earbud mic (Bluetooth SCO) ----------------

    private interface Ready { void done(boolean earbuds); }

    private void openEarbudMic(Ready ready) {
        boolean[] finished = {false};
        Ready once = ok -> {
            if (finished[0]) return;
            finished[0] = true;
            main.removeCallbacks(routeTimeout);
            if (!ok) closeEarbudMic();
            if (ok) main.postDelayed(() -> ready.done(true), SETTLE_MS); else ready.done(false);
        };
        routeTimeout = () -> once.done(false);
        main.postDelayed(routeTimeout, ROUTE_TIMEOUT_MS);
        try {
            oldMode = audio.getMode();
            audio.setMode(AudioManager.MODE_IN_COMMUNICATION);
            routed = true;
            if (Build.VERSION.SDK_INT >= 31) {
                AudioDeviceInfo sco = null;
                for (AudioDeviceInfo d : audio.getAvailableCommunicationDevices())
                    if (d.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) { sco = d; break; }
                if (sco == null || !audio.setCommunicationDevice(sco)) { once.done(false); return; }
                AudioDeviceInfo now = audio.getCommunicationDevice();
                if (now != null && now.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) { once.done(true); return; }
                commListener = device -> {
                    if (device != null && device.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) main.post(() -> once.done(true));
                };
                audio.addOnCommunicationDeviceChangedListener(context.getMainExecutor(), commListener);
            } else {
                scoReceiver = new BroadcastReceiver() {
                    @Override public void onReceive(Context c, Intent i) {
                        int st = i.getIntExtra(AudioManager.EXTRA_SCO_AUDIO_STATE, -1);
                        if (st == AudioManager.SCO_AUDIO_STATE_CONNECTED) once.done(true);
                    }
                };
                IntentFilter f = new IntentFilter(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED);
                if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(scoReceiver, f, Context.RECEIVER_NOT_EXPORTED);
                else context.registerReceiver(scoReceiver, f);
                audio.startBluetoothSco();
            }
        } catch (Exception e) {
            Log.w("VoiceInput", "Earbud mic not available", e);
            once.done(false);
        }
    }

    private void closeEarbudMic() {
        main.removeCallbacks(routeTimeout);
        if (!routed) return;
        routed = false;
        try {
            if (Build.VERSION.SDK_INT >= 31) {
                if (commListener != null) audio.removeOnCommunicationDeviceChangedListener(commListener);
                commListener = null;
                audio.clearCommunicationDevice();
            } else {
                if (scoReceiver != null) context.unregisterReceiver(scoReceiver);
                scoReceiver = null;
                audio.stopBluetoothSco();
            }
            audio.setMode(oldMode == AudioManager.MODE_IN_COMMUNICATION ? AudioManager.MODE_NORMAL : oldMode);
        } catch (Exception e) {
            Log.w("VoiceInput", "Couldn't release earbud mic", e);
        }
    }
}
