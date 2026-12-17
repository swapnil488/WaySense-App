package com.waysense.app;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Text-to-speech that never talks over itself. One sentence is spoken at a time, followed by a
 * short pause; whatever arrives meanwhile waits, and out-of-date guidance is dropped instead of
 * piling up. Only danger (floor dropping away, something very close) may cut a sentence short.
 *
 * Order when the voice is free: danger > important notice > latest guidance > other notice.
 * All methods must be called on the main thread.
 */
final class Speaker implements TextToSpeech.OnInitListener {

    private static final long PAUSE_AFTER_MS = 600;     // silence after each sentence
    private static final long GUIDANCE_STALE_MS = 1500; // guidance older than this is no longer true
    private static final long REPEAT_GAP_MS = 6000;     // same notice not repeated within this
    private static final int MAX_NOTICES = 3;

    private final TextToSpeech tts;
    private final Handler main = new Handler(Looper.getMainLooper());
    private boolean ready;
    private boolean muted;
    private boolean held;                                // microphone is listening: say nothing

    private boolean speaking;
    private boolean speakingDanger;
    private long freeAt;                                 // earliest time the next sentence may start
    private int utteranceId;

    private String danger;
    private final ArrayDeque<String> important = new ArrayDeque<>();
    private String guidance;
    private long guidanceAt;
    private final ArrayDeque<String> notices = new ArrayDeque<>();
    private final Map<String, Long> lastSaid = new HashMap<>();
    private final Runnable nextRunnable = this::next;

    Speaker(Context context) {
        tts = new TextToSpeech(context.getApplicationContext(), this);
    }

    @Override
    public void onInit(int status) {
        if (status != TextToSpeech.SUCCESS) return;
        int r = tts.setLanguage(Locale.getDefault());
        if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
            tts.setLanguage(Locale.ENGLISH);
        }
        tts.setSpeechRate(1.0f);
        tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override public void onStart(String id) { }
            @Override public void onDone(String id) { main.post(() -> finished(id)); }
            @Override @SuppressWarnings("deprecation") public void onError(String id) { main.post(() -> finished(id)); }
            @Override public void onStop(String id, boolean interrupted) { main.post(() -> finished(id)); }
        });
        main.post(() -> {
            ready = true;
            next();
        });
    }

    void setMuted(boolean m) {
        muted = m;
        if (m) {
            danger = null;
            guidance = null;
            important.clear();
            notices.clear();
            if (ready) tts.stop();
            speaking = false;
        }
    }

    boolean isMuted() { return muted; }

    // ---------------- what callers use ----------------

    /** Walking guidance from NavigationAdvisor. Danger may interrupt; normal guidance waits its turn. */
    void announce(String text, boolean isDanger) {
        if (isDanger) danger(text);
        else guide(text);
    }

    /** Only the latest guidance is kept; it is dropped if it can't be said while still fresh. */
    void guide(String text) {
        if (muted) return;
        guidance = text;
        guidanceAt = System.currentTimeMillis();
        next();
    }

    /** Floor dropping away / something very close: cuts off anything that isn't itself danger. */
    void danger(String text) {
        if (muted) return;
        danger = text;
        guidance = null;                       // older guidance is overtaken by this
        if (speaking && !speakingDanger && ready) {
            tts.stop();                        // onStop -> finished() -> next() speaks it
            speaking = false;
            freeAt = 0;
        }
        next();
    }

    /** Important status (belt lost, battery low): before guidance, but never interrupts. */
    void urgent(String text) {
        if (muted || recentlySaid(text, 3000)) return;
        if (!important.contains(text)) important.add(text);
        next();
    }

    /** Ordinary status, skipped if the same thing was said in the last few seconds. */
    void say(String text) {
        if (muted || recentlySaid(text, REPEAT_GAP_MS)) return;
        inform(text);
    }

    /**
     * Mode switches and answers the user asked for: replace anything queued, cut off ordinary
     * speech (not danger) and say this next.
     */
    void now(String text) {
        if (muted) return;
        guidance = null;
        notices.clear();
        important.clear();
        important.add(text);
        if (speaking && !speakingDanger && ready) {
            tts.stop();
            speaking = false;
            freeAt = 0;
        }
        next();
    }

    /** While the microphone listens nothing is spoken (it would hear itself); queued speech waits. */
    void hold(boolean on) {
        held = on;
        if (on && ready) {
            tts.stop();
            speaking = false;
            guidance = null;
        }
        if (!on) next();
    }

    /** Button feedback and the like: queued after guidance. */
    void inform(String text) {
        if (muted) return;
        if (notices.size() >= MAX_NOTICES) notices.pollFirst();
        notices.add(text);
        next();
    }

    // ---------------- engine ----------------

    private boolean recentlySaid(String text, long within) {
        Long prev = lastSaid.get(text);
        return prev != null && System.currentTimeMillis() - prev < within;
    }

    private void finished(String id) {
        if (!("ws" + utteranceId).equals(id)) return;   // an older, interrupted sentence
        speaking = false;
        speakingDanger = false;
        freeAt = System.currentTimeMillis() + PAUSE_AFTER_MS;
        main.removeCallbacks(nextRunnable);
        main.postDelayed(nextRunnable, PAUSE_AFTER_MS);
    }

    private void next() {
        if (!ready || muted || speaking || held) return;
        long now = System.currentTimeMillis();
        if (now < freeAt) {
            main.removeCallbacks(nextRunnable);
            main.postDelayed(nextRunnable, freeAt - now);
            return;
        }
        String text;
        boolean isDanger = false;
        if (danger != null) {
            text = danger;
            danger = null;
            isDanger = true;
        } else if (!important.isEmpty()) {
            text = important.pollFirst();
        } else if (guidance != null && now - guidanceAt <= GUIDANCE_STALE_MS) {
            text = guidance;
            guidance = null;
        } else {
            guidance = null;
            text = notices.pollFirst();
        }
        if (text == null) return;
        speaking = true;
        speakingDanger = isDanger;
        lastSaid.put(text, now);
        utteranceId++;
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "ws" + utteranceId);
    }

    void shutdown() {
        main.removeCallbacksAndMessages(null);
        tts.stop();
        tts.shutdown();
    }
}
