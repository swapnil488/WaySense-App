package com.waysense.app;

import android.Manifest;
import android.bluetooth.BluetoothAdapter;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.TextView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.ImageAnalysis;
import androidx.camera.core.ImageProxy;
import androidx.camera.core.Preview;
import androidx.camera.core.resolutionselector.AspectRatioStrategy;
import androidx.camera.core.resolutionselector.ResolutionSelector;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.camera.view.PreviewView;
import androidx.core.content.ContextCompat;

import com.google.common.util.concurrent.ListenableFuture;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends AppCompatActivity implements BleLink.Listener {

    private static final String MODEL = "yolov8n.onnx";
    private static final long HEARTBEAT_MS = 1000;
    private static final long STATUS_TIMEOUT_MS = 3000;

    private PreviewView previewView;
    private OverlayView overlay;
    private TextView beltText, distanceText, decisionText;
    private Button guideButton, voiceButton, testButton, calibrateButton;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService analysisExecutor = Executors.newSingleThreadExecutor();
    private volatile YoloDetector detector;
    private volatile boolean guiding;

    private BleLink ble;
    private Speaker speaker;
    private final NavigationEngine engine = new NavigationEngine();

    private NavigationEngine.Action lastSpokenAction = NavigationEngine.Action.CLEAR;
    private int lastFlags;
    private boolean everConnected;
    private long lastStatusAt;
    private boolean staleWarned;
    private int lastBatteryWarning = 101;

    private ActivityResultLauncher<String[]> permissionLauncher;
    private ActivityResultLauncher<Intent> enableBtLauncher;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        previewView = findViewById(R.id.preview);
        overlay = findViewById(R.id.overlay);
        beltText = findViewById(R.id.belt_status);
        distanceText = findViewById(R.id.distances);
        decisionText = findViewById(R.id.decision);
        guideButton = findViewById(R.id.btn_guide);
        voiceButton = findViewById(R.id.btn_voice);
        testButton = findViewById(R.id.btn_test);
        calibrateButton = findViewById(R.id.btn_calibrate);
        previewView.setScaleType(PreviewView.ScaleType.FIT_CENTER);

        speaker = new Speaker(this);
        ble = new BleLink(this, this);

        guideButton.setOnClickListener(v -> setGuiding(!guiding));
        voiceButton.setOnClickListener(v -> {
            boolean mute = !speaker.isMuted();
            if (mute) speaker.inform(getString(R.string.voice_off_spoken));
            speaker.setMuted(mute);
            if (!mute) speaker.inform(getString(R.string.voice_on_spoken));
            voiceButton.setText(mute ? R.string.voice_off : R.string.voice_on);
        });
        testButton.setOnClickListener(v -> {
            if (!ble.isConnected()) {
                speaker.inform(getString(R.string.belt_not_connected));
                return;
            }
            ble.send(Protocol.test());
            speaker.inform(getString(R.string.testing_spoken));
        });
        calibrateButton.setOnClickListener(v -> {
            if (!ble.isConnected()) {
                speaker.inform(getString(R.string.belt_not_connected));
                return;
            }
            ble.send(Protocol.calibrate());
            speaker.inform(getString(R.string.calibrate_spoken));
        });

        permissionLauncher = registerForActivityResult(
                new ActivityResultContracts.RequestMultiplePermissions(), r -> onPermissionsResult());
        enableBtLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(), r -> ble.start());

        analysisExecutor.execute(() -> {
            try {
                detector = new YoloDetector(this, MODEL);
            } catch (Exception e) {
                main.post(() -> decisionText.setText(getString(R.string.model_failed, e.getMessage())));
            }
        });

        renderBelt(BleLink.State.DISCONNECTED);
        requestPermissions();
    }

    // ---------------- permissions & start-up ----------------

    private String[] neededPermissions() {
        List<String> p = new ArrayList<>();
        p.add(Manifest.permission.CAMERA);
        if (Build.VERSION.SDK_INT >= 31) {
            p.add(Manifest.permission.BLUETOOTH_SCAN);
            p.add(Manifest.permission.BLUETOOTH_CONNECT);
        } else {
            p.add(Manifest.permission.ACCESS_FINE_LOCATION);
        }
        return p.toArray(new String[0]);
    }

    private boolean granted(String perm) {
        return ContextCompat.checkSelfPermission(this, perm) == PackageManager.PERMISSION_GRANTED;
    }

    private void requestPermissions() {
        List<String> missing = new ArrayList<>();
        for (String p : neededPermissions()) if (!granted(p)) missing.add(p);
        if (missing.isEmpty()) onPermissionsResult();
        else permissionLauncher.launch(missing.toArray(new String[0]));
    }

    private void onPermissionsResult() {
        if (granted(Manifest.permission.CAMERA)) {
            startCamera();
            setGuiding(true);
        } else {
            decisionText.setText(R.string.need_camera);
            speaker.inform(getString(R.string.need_camera));
        }
        boolean btOk = Build.VERSION.SDK_INT >= 31
                ? granted(Manifest.permission.BLUETOOTH_SCAN) && granted(Manifest.permission.BLUETOOTH_CONNECT)
                : granted(Manifest.permission.ACCESS_FINE_LOCATION);
        if (!btOk) {
            beltText.setText(R.string.need_bluetooth);
            return;
        }
        if (!ble.isBluetoothOn()) {
            try {
                enableBtLauncher.launch(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE));
            } catch (SecurityException e) {
                ble.start();
            }
        } else {
            ble.start();
        }
    }

    // ---------------- camera & detection ----------------

    private void startCamera() {
        ListenableFuture<ProcessCameraProvider> future = ProcessCameraProvider.getInstance(this);
        future.addListener(() -> {
            try {
                ProcessCameraProvider provider = future.get();
                ResolutionSelector selector = new ResolutionSelector.Builder()
                        .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                        .build();
                Preview preview = new Preview.Builder().setResolutionSelector(selector).build();
                preview.setSurfaceProvider(previewView.getSurfaceProvider());
                ImageAnalysis analysis = new ImageAnalysis.Builder()
                        .setResolutionSelector(selector)
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                        .build();
                analysis.setAnalyzer(analysisExecutor, this::analyze);
                provider.unbindAll();
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis);
            } catch (Exception e) {
                decisionText.setText(getString(R.string.camera_failed, e.getMessage()));
            }
        }, ContextCompat.getMainExecutor(this));
    }

    private void analyze(ImageProxy image) {
        try {
            YoloDetector d = detector;
            if (!guiding || d == null) return;
            Bitmap bmp = image.toBitmap();
            int rotation = image.getImageInfo().getRotationDegrees();
            YoloDetector.Result r = d.detect(bmp, rotation);
            main.post(() -> onDetections(r));
        } catch (Exception ignored) {
            // A bad frame is simply skipped.
        } finally {
            image.close();
        }
    }

    private void onDetections(YoloDetector.Result r) {
        if (!guiding) return;
        long now = System.currentTimeMillis();
        engine.onDetections(r.detections);
        NavigationEngine.Decision d = engine.decide(now);
        List<Detection> shown = new ArrayList<>();
        for (Detection det : r.detections) if (!NavigationEngine.isOwnBody(det)) shown.add(det);
        overlay.update(shown, r.frameWidth, r.frameHeight, d);
        renderDecision(d);
        speakDecision(d);
        if (ble.isConnected()) {
            String cmd = engine.hapticCommand(d, now);
            if (cmd != null) ble.send(cmd);
        }
    }

    // ---------------- guiding on/off ----------------

    private void setGuiding(boolean on) {
        guiding = on;
        guideButton.setText(on ? R.string.pause_guiding : R.string.start_guiding);
        guideButton.setBackgroundColor(on ? Color.rgb(58, 58, 60) : Color.rgb(10, 132, 255));
        main.removeCallbacks(heartbeat);
        if (on) {
            main.post(heartbeat);
            speaker.inform(getString(R.string.guiding_on_spoken));
        } else {
            overlay.clear();
            decisionText.setText(R.string.paused);
            lastSpokenAction = NavigationEngine.Action.CLEAR;
            speaker.inform(getString(R.string.guiding_off_spoken));
        }
    }

    /** Tells the belt the phone is guiding, and watches for a belt that has gone quiet. */
    private final Runnable heartbeat = new Runnable() {
        @Override
        public void run() {
            if (!guiding) return;
            if (ble.isConnected()) {
                ble.send(Protocol.heartbeat());
                long now = System.currentTimeMillis();
                if (lastStatusAt > 0 && now - lastStatusAt > STATUS_TIMEOUT_MS && !staleWarned) {
                    staleWarned = true;
                    distanceText.setText(R.string.no_data);
                    speaker.urgent(getString(R.string.belt_silent_spoken));
                }
            }
            main.postDelayed(this, HEARTBEAT_MS);
        }
    };

    // ---------------- belt (Bluetooth) ----------------

    @Override
    public void onLinkState(BleLink.State state) {
        renderBelt(state);
        if (state == BleLink.State.CONNECTED) {
            everConnected = true;
            lastStatusAt = 0;
            staleWarned = false;
            speaker.inform(getString(R.string.belt_connected_spoken));
        } else if (state == BleLink.State.DISCONNECTED && everConnected) {
            everConnected = false;
            distanceText.setText(R.string.no_data);
            speaker.urgent(getString(R.string.belt_lost_spoken));
        } else if (state == BleLink.State.BLUETOOTH_OFF) {
            speaker.say(getString(R.string.bluetooth_off_spoken));
        }
    }

    @Override
    public void onHello(String firmware) {
        beltText.setText(getString(R.string.belt_connected_fw, firmware));
    }

    @Override
    public void onCalibration(boolean ok, int floorCm) {
        speaker.inform(ok ? getString(R.string.calibrated_spoken, floorCm) : getString(R.string.calibration_failed_spoken));
    }

    @Override
    public void onStatus(Protocol.Status s) {
        lastStatusAt = s.receivedAt;
        staleWarned = false;
        engine.onStatus(s);
        distanceText.setText(getString(R.string.distances,
                s.has(Protocol.FLAG_FWD_BLOCKED) ? getString(R.string.blocked) : formatCm(s.forwardCm),
                formatCm(s.floorCm),
                s.baseCm > 0 ? s.baseCm + " cm" : getString(R.string.not_set)));

        int rising = s.flags & ~lastFlags;
        lastFlags = s.flags;
        if ((rising & Protocol.FLAG_DROP) != 0) {
            speaker.urgent(getString(R.string.drop_spoken));
        } else if ((rising & Protocol.FLAG_STEP) != 0) {
            speaker.say(getString(R.string.step_spoken));
        }
        if ((rising & Protocol.FLAG_SENSOR_FAULT) != 0) speaker.say(getString(R.string.sensor_fault_spoken));
        if ((rising & Protocol.FLAG_FWD_BLOCKED) != 0) speaker.say(getString(R.string.fwd_blocked_spoken));
        if ((rising & Protocol.FLAG_DRIVER_MISSING) != 0) speaker.say(getString(R.string.motor_fault_spoken));
        if (s.has(Protocol.FLAG_DROP)) decisionText.setText(R.string.drop_text);
    }

    private String formatCm(int cm) {
        if (cm == Protocol.NO_ECHO) return getString(R.string.clear_range);
        if (cm == Protocol.FAULT) return getString(R.string.fault);
        return cm + " cm";
    }

    // ---------------- speech & text ----------------

    private void renderDecision(NavigationEngine.Decision d) {
        if (lastFlags != 0 && (lastFlags & Protocol.FLAG_DROP) != 0) return; // drop-off text stays
        String what = d.label != null ? d.label : getString(R.string.obstacle);
        switch (d.action) {
            case LEFT: decisionText.setText(getString(R.string.go_left_text, what)); break;
            case RIGHT: decisionText.setText(getString(R.string.go_right_text, what)); break;
            case STOP: decisionText.setText(getString(R.string.stop_text, what)); break;
            default: decisionText.setText(R.string.clear_text);
        }
    }

    private void speakDecision(NavigationEngine.Decision d) {
        if (d.action == lastSpokenAction) return;
        String what = d.label != null ? d.label : getString(R.string.obstacle);
        String dist = distancePhrase(d.forwardCm);
        switch (d.action) {
            case LEFT: speaker.say(getString(R.string.go_left_spoken, what)); break;
            case RIGHT: speaker.say(getString(R.string.go_right_spoken, what)); break;
            case STOP: speaker.urgent(getString(R.string.stop_spoken, what, dist)); break;
            default:
                if (lastSpokenAction != NavigationEngine.Action.CLEAR) speaker.say(getString(R.string.clear_spoken));
        }
        lastSpokenAction = d.action;
    }

    private String distancePhrase(int cm) {
        if (cm < 0) return "";
        if (cm < 100) return getString(R.string.under_a_metre);
        return String.format(Locale.getDefault(), getString(R.string.about_metres), cm / 100f);
    }

    private void renderBelt(BleLink.State state) {
        switch (state) {
            case CONNECTED:
                beltText.setText(R.string.belt_connected);
                beltText.setTextColor(Color.rgb(48, 209, 88));
                break;
            case SCANNING:
                beltText.setText(R.string.belt_searching);
                beltText.setTextColor(Color.rgb(255, 214, 10));
                break;
            case CONNECTING:
                beltText.setText(R.string.belt_connecting);
                beltText.setTextColor(Color.rgb(255, 214, 10));
                break;
            case BLUETOOTH_OFF:
                beltText.setText(R.string.bluetooth_off);
                beltText.setTextColor(Color.rgb(255, 69, 58));
                break;
            default:
                beltText.setText(R.string.belt_disconnected);
                beltText.setTextColor(Color.rgb(255, 69, 58));
        }
    }

    // ---------------- phone battery ----------------

    private final BroadcastReceiver batteryReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            int level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
            int scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
            int status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
            if (level < 0 || scale <= 0) return;
            int pct = Math.round(100f * level / scale);
            boolean charging = status == BatteryManager.BATTERY_STATUS_CHARGING
                    || status == BatteryManager.BATTERY_STATUS_FULL;
            if (charging) {
                lastBatteryWarning = 101;
                return;
            }
            int threshold = pct <= 10 ? 10 : pct <= 20 ? 20 : 101;
            if (threshold < lastBatteryWarning) {
                lastBatteryWarning = threshold;
                speaker.urgent(getString(R.string.battery_low_spoken, pct));
            }
        }
    };

    // ---------------- lifecycle ----------------

    @Override
    protected void onStart() {
        super.onStart();
        ContextCompat.registerReceiver(this, batteryReceiver,
                new IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED);
    }

    @Override
    protected void onStop() {
        unregisterReceiver(batteryReceiver);
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        main.removeCallbacksAndMessages(null);
        ble.stop();
        speaker.shutdown();
        analysisExecutor.execute(() -> {
            YoloDetector d = detector;
            detector = null;
            if (d != null) d.close();
        });
        analysisExecutor.shutdown();
        super.onDestroy();
    }
}
