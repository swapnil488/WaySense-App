package com.waysense.app;

import android.content.Context;
import android.speech.tts.TextToSpeech;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** Text-to-speech with simple rules so the user isn't talked over or flooded. */
final class Speaker implements TextToSpeech.OnInitListener {

    private static final long MIN_GAP_MS = 1500;      // between any two normal messages
    private static final long REPEAT_GAP_MS = 6000;   // before the same message is said again

    private final TextToSpeech tts;
    private boolean ready;
    private boolean muted;
    private long lastSpokeAt;
    private final Map<String, Long> lastSaid = new HashMap<>();

    Speaker(Context context) {
        tts = new TextToSpeech(context.getApplicationContext(), this);
    }

    @Override
    public void onInit(int status) {
        if (status == TextToSpeech.SUCCESS) {
            int r = tts.setLanguage(Locale.getDefault());
            if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
                tts.setLanguage(Locale.ENGLISH);
            }
            tts.setSpeechRate(1.1f);
            ready = true;
        }
    }

    void setMuted(boolean m) {
        muted = m;
        if (m && ready) tts.stop();
    }

    boolean isMuted() { return muted; }

    /** Normal message: skipped if something was said very recently or it was just said. */
    void say(String text) {
        long now = System.currentTimeMillis();
        if (now - lastSpokeAt < MIN_GAP_MS) return;
        Long prev = lastSaid.get(text);
        if (prev != null && now - prev < REPEAT_GAP_MS) return;
        speak(text, TextToSpeech.QUEUE_ADD, now);
    }

    /** Safety message: interrupts whatever is being said (still not repeated within 3 s). */
    void urgent(String text) {
        long now = System.currentTimeMillis();
        Long prev = lastSaid.get(text);
        if (prev != null && now - prev < 3000) return;
        speak(text, TextToSpeech.QUEUE_FLUSH, now);
    }

    /** Guidance already rate-limited by NavigationAdvisor: urgent ones interrupt. */
    void announce(String text, boolean urgent) {
        speak(text, urgent ? TextToSpeech.QUEUE_FLUSH : TextToSpeech.QUEUE_ADD, System.currentTimeMillis());
    }

    /** Always spoken (button feedback, status changes), queued after the current message. */
    void inform(String text) {
        speak(text, TextToSpeech.QUEUE_ADD, System.currentTimeMillis());
    }

    private void speak(String text, int mode, long now) {
        if (!ready || muted) return;
        lastSpokeAt = now;
        lastSaid.put(text, now);
        tts.speak(text, mode, null, "ws" + now);
    }

    void shutdown() {
        tts.stop();
        tts.shutdown();
    }
}
