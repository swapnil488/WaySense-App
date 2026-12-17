package com.waysense.app;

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
 */
final class VoiceInput {

    interface Callback {
        void onText(String text);
        void onFailed(String why);
    }

    private final Context context;
    private SpeechRecognizer recognizer;
    private boolean listening;

    VoiceInput(Context context) {
        this.context = context.getApplicationContext();
    }

    boolean available() {
        return SpeechRecognizer.isRecognitionAvailable(context);
    }

    boolean isListening() { return listening; }

    void listen(Callback cb) {
        if (listening) return;
        if (!available()) { cb.onFailed("Speech recognition is not available on this phone."); return; }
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
    }

    void destroy() {
        if (recognizer != null) recognizer.destroy();
        recognizer = null;
        listening = false;
    }
}
