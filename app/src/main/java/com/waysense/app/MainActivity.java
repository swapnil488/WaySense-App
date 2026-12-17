package com.waysense.app;

import android.Manifest;
import android.bluetooth.BluetoothAdapter;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Matrix;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.text.InputType;
import android.view.KeyEvent;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Toast;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.opengl.GLES20;
import android.opengl.GLSurfaceView;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Display;
import android.view.Surface;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.TextView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import com.google.ar.core.ArCoreApk;
import com.google.ar.core.AugmentedImage;
import com.google.ar.core.AugmentedImageDatabase;
import com.google.ar.core.Pose;
import com.google.ar.core.TrackingState;
import com.google.ar.core.Config;
import com.google.ar.core.Frame;
import com.google.ar.core.Session;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/**
 * WaySense guidance. The question asked every frame is not "what is that?" but
 * "is the floor in front of me clear and still there for the next 1.5 m?":
 * <ul>
 *   <li>ARCore Depth gives a distance for every pixel; {@link DepthObstacleFinder} turns it into
 *       3D points and checks a 0.7 m wide walking lane up to 1.5 m ahead. Anything rising from the
 *       floor blocks it (wall, desk, chair legs, a person), floor disappearing is a drop-off.</li>
 *   <li>The belt's forward ultrasonic adds what depth misses (glass); its floor sensor adds drop-offs.</li>
 *   <li>YOLO only gives the obstacle a name for the voice.</li>
 * </ul>
 */
public class MainActivity extends AppCompatActivity implements BleLink.Listener, GLSurfaceView.Renderer {

    private static final String TAG = "WaySense";
    private static final String MODEL = "yolov8n.onnx";
    private static final long HEARTBEAT_MS = 1000;
    private static final long STATUS_TIMEOUT_MS = 3000;
    private static final long BELT_FRESH_MS = 1500;

    private GLSurfaceView surfaceView;
    private OverlayView overlay;
    private TextView beltText, distanceText, decisionText, depthText;
    private DirectionView direction;
    private MiniMapView miniMap;
    private Button guideButton, voiceButton, testButton, calibrateButton;

    private final Handler main = new Handler(Looper.getMainLooper());
    private BleLink ble;
    private Speaker speaker;

    // ARCore (touched on the UI thread in lifecycle callbacks and on the GL thread)
    private volatile Session session;
    private boolean installRequested;
    private volatile boolean depthEnabled;
    private volatile int sensorRotation = 90;
    private final BackgroundRenderer background = new BackgroundRenderer();
    private final FrameGrabber grabber = new FrameGrabber();
    private volatile boolean viewportChanged;
    private boolean arRunning;
    private int viewWidth, viewHeight;

    // Analysis thread
    private final ExecutorService analysisExecutor = Executors.newSingleThreadExecutor();
    private final AtomicBoolean busy = new AtomicBoolean(false);
    private volatile YoloDetector detector;
    private final YuvConverter yuv = new YuvConverter();
    private Bitmap frameBitmap;
    private final DepthObstacleFinder depthFinder = new DepthObstacleFinder();
    private final BoxGroundEstimator boxEstimator = new BoxGroundEstimator();
    private final NavigationAdvisor advisor = new NavigationAdvisor();
    private final OccupancyMap floorMap = new OccupancyMap();     // remembers obstacles / free floor
    private final PathPlanner planner = new PathPlanner();
    private TiltSensor tiltSensor;

    private volatile boolean guiding;
    private volatile Protocol.Status beltStatus;
    private int lastFlags;
    private boolean everConnected;
    private long lastStatusAt;
    private boolean staleWarned;
    private int lastBatteryWarning = 101;
    private long lastPulseAt;
    private long lastFloorUnseenWarning;

    // ---- modes (volume up / down) ----
    private static final long LONG_PRESS_MS = 700;
    private static final String PREF_MAPS_KEY = "maps_key";
    private volatile Mode mode = Mode.WALK;
    private final EnumSet<Mode> hintGiven = EnumSet.noneOf(Mode.class);
    private final boolean[] keyLong = new boolean[2];
    private final Runnable[] longPress = { () -> onVolumeHold(true), () -> onVolumeHold(false) };
    private TextView modeChip;
    private VoiceInput voiceInput;
    private SceneDescriber describer;
    private OutdoorNavigator navigator;
    private IndoorNavigator indoor;
    static final int MARKER_COUNT = 100;                         // assets/markers/marker_1.jpg .. marker_100.jpg
    private static final int MARKER_DB_VERSION = 2;              // bump when the marker pictures change
    private Config arConfig;
    private static final float MARKER_WIDTH_M = 0.18f;          // printed size, edge to edge of the picture
    private ToneGenerator tone;
    /** Look mode: the next analysed camera frame is handed here (upright, downscaled). */
    private final AtomicReference<java.util.function.Consumer<Bitmap>> pendingShot = new AtomicReference<>();
    private ActivityResultLauncher<String> locationLauncher, micLauncher;

    private ActivityResultLauncher<String[]> permissionLauncher;
    private ActivityResultLauncher<Intent> enableBtLauncher;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        surfaceView = findViewById(R.id.surface);
        overlay = findViewById(R.id.overlay);
        beltText = findViewById(R.id.belt_status);
        distanceText = findViewById(R.id.distances);
        decisionText = findViewById(R.id.decision);
        depthText = findViewById(R.id.depth_status);
        direction = findViewById(R.id.direction);
        miniMap = findViewById(R.id.minimap);
        depthFinder.setMap(floorMap);
        guideButton = findViewById(R.id.btn_guide);
        voiceButton = findViewById(R.id.btn_voice);
        testButton = findViewById(R.id.btn_test);
        calibrateButton = findViewById(R.id.btn_calibrate);

        surfaceView.setPreserveEGLContextOnPause(true);
        surfaceView.setEGLContextClientVersion(2);
        surfaceView.setEGLConfigChooser(8, 8, 8, 8, 16, 0);
        surfaceView.setRenderer(this);
        surfaceView.setRenderMode(GLSurfaceView.RENDERMODE_CONTINUOUSLY);

        speaker = new Speaker(this);
        ble = new BleLink(this, this);
        tiltSensor = new TiltSensor(this);
        voiceInput = new VoiceInput(this);
        describer = new SceneDescriber(this);
        describer.setApiKey(assetText("gemini_api_key.txt"));               // free-tier key, on the PC only, not in Git
        navigator = new OutdoorNavigator(this, (text, important) -> {
            if (important) speaker.urgent(text); else speaker.say(text);
        });
        String mapsKey = getSharedPreferences(PREFS, MODE_PRIVATE).getString(PREF_MAPS_KEY, "");
        if (mapsKey.isEmpty()) mapsKey = assetText("maps_api_key.txt");   // built in on the PC, not in Git
        navigator.setApiKey(mapsKey);
        indoor = new IndoorNavigator((text, important) -> main.post(() -> {
            if (important) speaker.urgent(text); else speaker.say(text);
        }), new IndoorStore(this));
        try { tone = new ToneGenerator(AudioManager.STREAM_MUSIC, 70); } catch (RuntimeException e) { tone = null; }
        analysisExecutor.execute(() -> FirebaseSetup.init(this));
        modeChip = findViewById(R.id.mode_chip);
        modeChip.setOnClickListener(v -> setMode(mode.next(), true));       // for a sighted helper
        modeChip.setOnLongClickListener(v -> { showSettings(); return true; });
        renderMode();

        guideButton.setOnClickListener(v -> setGuiding(!guiding));
        voiceButton.setOnClickListener(v -> {
            boolean mute = !speaker.isMuted();
            if (mute) speaker.inform(getString(R.string.voice_off_spoken));
            speaker.setMuted(mute);
            if (!mute) speaker.inform(getString(R.string.voice_on_spoken));
            voiceButton.setText(mute ? R.string.voice_off : R.string.voice_on);
        });
        testButton.setOnClickListener(v -> {
            if (!ble.isConnected()) { speaker.inform(getString(R.string.belt_not_connected)); return; }
            ble.send(Protocol.test());
            speaker.inform(getString(R.string.testing_spoken));
        });
        calibrateButton.setOnClickListener(v -> {
            if (!ble.isConnected()) { speaker.inform(getString(R.string.belt_not_connected)); return; }
            ble.send(Protocol.calibrate());
            speaker.inform(getString(R.string.calibrate_spoken));
        });

        permissionLauncher = registerForActivityResult(
                new ActivityResultContracts.RequestMultiplePermissions(), r -> onPermissionsResult());
        enableBtLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(), r -> ble.start());
        micLauncher = registerForActivityResult(new ActivityResultContracts.RequestPermission(), ok -> {
            if (ok) speaker.now("Microphone on. Hold volume down again and speak.");
        });
        locationLauncher = registerForActivityResult(new ActivityResultContracts.RequestPermission(), ok -> {
            if (ok && mode == Mode.OUTDOOR) navigator.startSensors();
            else if (!ok) speaker.now("Outdoor mode needs location permission.");
        });

        analysisExecutor.execute(() -> {
            try {
                detector = new YoloDetector(this, MODEL);
            } catch (Exception e) {
                Log.e(TAG, "Model load failed", e);
            }
        });

        renderBelt(BleLink.State.DISCONNECTED);
        requestPermissions();
    }

    // ---------------- permissions & Bluetooth ----------------

    private String[] neededPermissions() {
        List<String> p = new ArrayList<>();
        p.add(Manifest.permission.CAMERA);
        p.add(Manifest.permission.RECORD_AUDIO);                  // voice questions and destinations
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
            setGuiding(true);
            startArIfPossible();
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

    // ---------------- ARCore session ----------------

    @Override
    protected void onResume() {
        super.onResume();
        startArIfPossible();
        if (mode == Mode.OUTDOOR && granted(Manifest.permission.ACCESS_FINE_LOCATION)) navigator.startSensors();
    }

    private void startArIfPossible() {
        if (!granted(Manifest.permission.CAMERA) || arRunning) return;
        if (session == null) {
            try {
                ArCoreApk.InstallStatus status = ArCoreApk.getInstance().requestInstall(this, !installRequested);
                if (status == ArCoreApk.InstallStatus.INSTALL_REQUESTED) {
                    installRequested = true;
                    return;
                }
                Session s = new Session(this);
                Config config = new Config(s);
                depthEnabled = s.isDepthModeSupported(Config.DepthMode.AUTOMATIC);
                config.setDepthMode(depthEnabled ? Config.DepthMode.AUTOMATIC : Config.DepthMode.DISABLED);
                config.setPlaneFindingMode(Config.PlaneFindingMode.HORIZONTAL);
                config.setFocusMode(Config.FocusMode.AUTO);
                config.setLightEstimationMode(Config.LightEstimationMode.DISABLED);
                config.setUpdateMode(Config.UpdateMode.LATEST_CAMERA_IMAGE);
                s.configure(config);
                arConfig = config;
                loadMarkersInBackground(s);                             // Indoor mode wall markers
                sensorRotation = computeRotation(s.getCameraConfig().getCameraId());
                session = s;
            } catch (Exception e) {
                Log.e(TAG, "ARCore unavailable", e);
                depthText.setText(getString(R.string.arcore_missing, e.getClass().getSimpleName()));
                return;
            }
        }
        try {
            session.resume();
        } catch (Exception e) {
            Log.e(TAG, "Camera not available", e);
            depthText.setText(R.string.camera_busy);
            session = null;
            return;
        }
        surfaceView.onResume();
        tiltSensor.start();
        arRunning = true;
    }

    /**
     * The printed Indoor markers, at their real size so ARCore knows how far away they are.
     * Adding 100 pictures takes a few seconds, so it runs in the background once and is cached
     * (ARCore's serialized database); later starts just load the cache.
     */
    private void loadMarkersInBackground(Session s) {
        new Thread(() -> {
            java.io.File cache = new java.io.File(getFilesDir(), "markers_v" + MARKER_DB_VERSION + ".imgdb");
            AugmentedImageDatabase db = null;
            if (cache.exists()) {
                try (java.io.InputStream in = new java.io.FileInputStream(cache)) {
                    db = AugmentedImageDatabase.deserialize(s, in);
                } catch (Exception e) {
                    Log.w(TAG, "Marker cache unreadable, rebuilding", e);
                }
            }
            if (db == null) {
                db = new AugmentedImageDatabase(s);
                for (int n = 1; n <= MARKER_COUNT; n++) {
                    try (java.io.InputStream in = getAssets().open("markers/marker_" + n + ".jpg")) {
                        db.addImage("marker_" + n, BitmapFactory.decodeStream(in), MARKER_WIDTH_M);
                    } catch (Exception e) {
                        Log.w(TAG, "Marker " + n + " not usable", e);
                    }
                }
                try (java.io.OutputStream out = new java.io.FileOutputStream(cache)) {
                    db.serialize(out);
                } catch (Exception e) {
                    Log.w(TAG, "Couldn't cache markers", e);
                }
            }
            final AugmentedImageDatabase ready = db;
            runOnUiThread(() -> {
                if (session != s || arConfig == null) return;
                try {
                    arConfig.setAugmentedImageDatabase(ready);
                    s.configure(arConfig);
                    Log.i(TAG, "Markers ready: " + ready.getNumImages());
                } catch (Exception e) {
                    Log.e(TAG, "Couldn't enable markers", e);
                }
            });
        }, "markers").start();
    }

    /** GL thread: a wall marker in full view tells Indoor mode where the saved map is. */
    private void checkMarkers(Frame frame) {
        if (mode != Mode.INDOOR) return;
        long now = SystemClock.elapsedRealtime();
        for (AugmentedImage img : frame.getUpdatedTrackables(AugmentedImage.class)) {
            if (img.getTrackingState() != TrackingState.TRACKING
                    || img.getTrackingMethod() != AugmentedImage.TrackingMethod.FULL_TRACKING) continue;
            Pose p = img.getCenterPose();
            float[] n = p.getYAxis();                  // out of the picture: into the room for a wall marker
            if (Math.abs(n[1]) > 0.7f) n = p.getZAxis(); // lying flat: use the picture's "down" direction
            if (n[0] * n[0] + n[2] * n[2] < 0.05f) continue;
            int id = -1;
            try { id = Integer.parseInt(img.getName().substring("marker_".length())) - 1; } catch (Exception ignored) { }
            if (id >= 0) indoor.onMarker(id, p.tx(), p.tz(), IndoorMap.ang(n[0], n[2]), now);
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        tiltSensor.stop();
        navigator.stopSensors();
        voiceInput.cancel();
        speaker.hold(false);
        if (session != null && arRunning) {
            surfaceView.onPause();
            session.pause();
        }
        arRunning = false;
    }

    /** Clockwise rotation that turns the camera image upright on a portrait screen. */
    private int computeRotation(String cameraId) {
        try {
            CameraManager cm = (CameraManager) getSystemService(Context.CAMERA_SERVICE);
            Integer o = cm.getCameraCharacteristics(cameraId).get(CameraCharacteristics.SENSOR_ORIENTATION);
            int displayDeg = 90 * displayRotation();
            return o == null ? 90 : (o - displayDeg + 360) % 360;
        } catch (Exception e) {
            return 90;
        }
    }

    @SuppressWarnings("deprecation")
    private int displayRotation() {
        Display display = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                ? getDisplay() : getWindowManager().getDefaultDisplay();
        return display == null ? Surface.ROTATION_0 : display.getRotation();
    }

    // ---------------- GL thread ----------------

    @Override
    public void onSurfaceCreated(GL10 gl, EGLConfig config) {
        GLES20.glClearColor(0f, 0f, 0f, 1f);
        background.createOnGlThread();
    }

    @Override
    public void onSurfaceChanged(GL10 gl, int width, int height) {
        GLES20.glViewport(0, 0, width, height);
        viewWidth = width;
        viewHeight = height;
        viewportChanged = true;
    }

    @Override
    public void onDrawFrame(GL10 gl) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT | GLES20.GL_DEPTH_BUFFER_BIT);
        Session s = session;
        if (s == null) return;
        try {
            if (viewportChanged) {
                s.setDisplayGeometry(displayRotation(), viewWidth, viewHeight);
                viewportChanged = false;
            }
            s.setCameraTextureName(background.getTextureId());
            Frame frame = s.update();
            background.draw(frame);
            checkMarkers(frame);
            if (guiding && detector != null && busy.compareAndSet(false, true)) {
                FrameData fd = grabber.grab(s, frame, depthEnabled, sensorRotation, viewWidth, viewHeight);
                if (fd == null) busy.set(false);
                else analysisExecutor.execute(() -> analyze(fd));
            }
        } catch (Throwable t) {
            Log.e(TAG, "Frame update failed", t);
            busy.set(false);
        }
    }

    // ---------------- analysis thread ----------------

    private void analyze(FrameData fd) {
        try {
            YoloDetector det = detector;
            if (!guiding || det == null) return;
            frameBitmap = yuv.toBitmap(fd, frameBitmap);
            java.util.function.Consumer<Bitmap> shot = pendingShot.getAndSet(null);
            if (shot != null) {
                Bitmap upright = uprightCopy(frameBitmap, fd.rotation, 1024);
                main.post(() -> shot.accept(upright));
            }
            if (mode == Mode.LOOK) return;         // Look mode: camera only for pictures, no obstacle detection
            List<Detection> all = det.detect(frameBitmap, fd.rotation).detections;
            List<Detection> detections = new ArrayList<>();
            for (Detection d : all) if (!d.isOwnBody()) detections.add(d);

            if (!fd.tracking) {                    // world coordinates can't be trusted: start over
                floorMap.clear();
                planner.reset();
            }
            Scene scene;
            if (fd.hasDepth) {
                scene = depthFinder.process(fd);
                rememberFloor(depthFinder.lockedFloor());
                depthFinder.label(scene, detections);
            } else {
                scene = boxEstimator.process(detections, fallbackGeometry(fd));
            }
            long nowWall = System.currentTimeMillis();
            fuseBelt(scene, nowWall);
            if (mode == Mode.INDOOR) feedIndoor(fd);
            float[] goal = mode == Mode.INDOOR ? indoor.goalDir() : null;
            if (goal != null) planner.setGoal(goal[0], goal[1]); else planner.setGoal(Float.NaN, Float.NaN);

            // Recall: choose the way from the remembered floor map, not just this frame.
            float[] snap = null;
            if (scene.hasPose && floorMap.isReady()) {
                PathPlanner.Plan plan = planner.plan(floorMap, scene.camX, scene.camZ, scene.fwdX, scene.fwdZ,
                        scene.centreBlocked && Math.abs(scene.nearestLateralM) > 0.03f ? (scene.nearestLateralM > 0 ? -1 : 1) : 0);
                scene.hasPlan = true;
                scene.planDeg = plan.deg;
                scene.planClearM = plan.clearM;
                scene.straightClearM = plan.straightClearM;
                scene.planSeenFree = plan.seenFree;
                snap = new float[MiniMapView.SIZE * MiniMapView.SIZE];
                floorMap.snapshot(scene.camX, scene.camZ, scene.fwdX, scene.fwdZ, MiniMapView.SIZE, snap);
            }
            final float[] mapSnap = snap;

            ViewMapping mapping = new ViewMapping(fd);
            NavigationAdvisor.Advice advice = advisor.update(scene, SystemClock.elapsedRealtime());
            String hapticNow = ble.isConnected() ? hapticFor(advice, nowWall) : null;
            if (hapticNow == null && mode == Mode.INDOOR && ble.isConnected()
                    && advice.action == NavigationAdvisor.Action.CLEAR && nowWall - lastPulseAt > 900) {
                int st = indoor.steer();           // route heading: soft nudge on the side to turn to
                if (st != 0) {
                    lastPulseAt = nowWall;
                    hapticNow = st < 0 ? Protocol.vibrate(50, 0, 0, 150) : Protocol.vibrate(0, 0, 50, 150);
                }
            }
            final String haptic = hapticNow;

            final int depthState = fd.hasDepth ? R.string.depth_ok
                    : !depthEnabled ? R.string.depth_unsupported
                    : fd.tracking ? R.string.depth_warming : R.string.depth_move;
            final boolean floorFound = !Float.isNaN(fd.floorY);
            runOnUiThread(() -> {
                if (!guiding || mode == Mode.LOOK) return;   // switched to Look while this frame was analysed
                // Lane turns red only for something actually in the way, not for a gentle "bear".
                overlay.setResults(detections, scene, mapping,
                        advice.action != NavigationAdvisor.Action.CLEAR && !advice.gentle);
                direction.setKind(kindFor(advice));
                if (mapSnap != null) miniMap.update(mapSnap, scene.hasPlan, scene.planDeg, scene.planClearM);
                decisionText.setText(advice.text);
                decisionText.setTextColor(advice.urgent ? Color.rgb(255, 82, 82) : Color.WHITE);
                depthText.setText(getString(R.string.depth_line, getString(depthState),
                        getString(floorFound ? R.string.floor_found : R.string.floor_assumed)));
                boolean danger = advice.urgent || advice.dropOff;
                if (advice.speak != null) speaker.announce(advice.speak, danger);
                if (haptic != null) ble.send(haptic);
            });
        } catch (Exception e) {
            Log.e(TAG, "Analysis failed", e);
        } finally {
            busy.set(false);
        }
    }

    /** Camera position and facing (on the floor plane) for Indoor mode. */
    private void feedIndoor(FrameData fd) {
        float[] m = fd.pose;
        indoor.belt = ble.isConnected();
        indoor.onPose(fd.tracking, m[12], m[14], -m[8], -m[10], SystemClock.elapsedRealtime());
    }

    /**
     * Adds the belt's sensors to what the camera saw. The forward ultrasonic sees glass, which
     * depth cannot; the belt's floor sensor is a second opinion on drop-offs.
     */
    private void fuseBelt(Scene scene, long now) {
        Protocol.Status st = beltStatus;
        if (st == null || now - st.receivedAt > BELT_FRESH_MS) return;
        BeltFusion.apply(scene, st.has(Protocol.FLAG_DROP), st.has(Protocol.FLAG_FWD_BLOCKED), st.forwardCm);
    }

    /** Vibration for the current advice: same patterns as before (see PROTOCOL.md). */
    private String hapticFor(NavigationAdvisor.Advice a, long now) {
        switch (a.action) {
            case GO_LEFT:
            case GO_RIGHT: {
                if (now - lastPulseAt < (a.gentle ? 1200 : 800)) return null;
                lastPulseAt = now;
                int strength = a.urgent ? 120 : a.gentle ? 55 : 80;   // "bear" = soft nudge
                return a.action == NavigationAdvisor.Action.GO_LEFT
                        ? Protocol.vibrate(strength, 0, 0, 250) : Protocol.vibrate(0, 0, strength, 250);
            }
            case CAUTION:                              // something ahead, not close: one soft centre tap
                if (now - lastPulseAt < 1500) return null;
                lastPulseAt = now;
                return Protocol.vibrate(0, 60, 0, 120);
            case STOP:
                if (a.dropOff) {                       // floor ends: all three, hard and fast
                    if (now - lastPulseAt < 300) return null;
                    lastPulseAt = now;
                    return Protocol.vibrate(127, 127, 127, 150);
                }
                if (now - lastPulseAt < 900) return null;
                lastPulseAt = now;
                return Protocol.vibrate(0, 120, 0, 600);
            default:
                return null;
        }
    }

    private static DirectionView.Kind kindFor(NavigationAdvisor.Advice a) {
        switch (a.action) {
            case GO_LEFT: return a.gentle ? DirectionView.Kind.BEAR_LEFT : DirectionView.Kind.LEFT;
            case GO_RIGHT: return a.gentle ? DirectionView.Kind.BEAR_RIGHT : DirectionView.Kind.RIGHT;
            case CAUTION: return DirectionView.Kind.CAUTION;
            case STOP: return a.dropOff ? DirectionView.Kind.DROP : DirectionView.Kind.STOP;
            default: return DirectionView.Kind.AHEAD;
        }
    }

    /** Floor model for the no-depth fallback: tilt from ARCore if tracking, else the gravity sensor. */
    private Geometry fallbackGeometry(FrameData fd) {
        float pitchRad;
        float height = DepthObstacleFinder.DEFAULT_CAMERA_HEIGHT_M;
        if (fd.tracking) {
            float m9 = Math.max(-1f, Math.min(1f, fd.pose[9]));
            pitchRad = (float) Math.asin(m9);
            if (!Float.isNaN(fd.floorY)) height = fd.pose[13] - fd.floorY;
        } else {
            pitchRad = (float) Math.toRadians(tiltSensor.pitchDeg());
        }
        float tanX = (fd.width / 2f) / fd.fx;
        float tanY = (fd.height / 2f) / fd.fy;
        boolean swap = fd.rotation == 90 || fd.rotation == 270;
        return new Geometry(height, pitchRad, swap ? tanY : tanX, swap ? tanX : tanY);
    }

    // ---------------- guiding on/off ----------------

    private void setGuiding(boolean on) {
        guiding = on;
        if (on) {
            depthFinder.resetFloor();              // find the floor afresh (phone may have been re-mounted)
            float prior = getSharedPreferences(PREFS, MODE_PRIVATE).getFloat(PREF_FLOOR, Float.NaN);
            depthFinder.setFloorPrior(prior);      // ...but near the height it was on earlier walks
        }
        guideButton.setText(on ? R.string.pause_guiding : R.string.start_guiding);
        guideButton.setBackgroundResource(on ? R.drawable.bg_button_dark : R.drawable.bg_button_primary);
        main.removeCallbacks(heartbeat);
        if (on) {
            main.post(heartbeat);
            speaker.inform(getString(R.string.guiding_on_spoken));
        } else {
            decisionText.setText(R.string.paused);
            direction.setKind(DirectionView.Kind.PAUSED);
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
            beltStatus = null;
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
        beltStatus = s;
        distanceText.setText(getString(R.string.distances,
                s.has(Protocol.FLAG_FWD_BLOCKED) ? getString(R.string.blocked) : formatCm(s.forwardCm),
                formatCm(s.floorCm),
                s.baseCm > 0 ? s.baseCm + " cm" : getString(R.string.not_set)));
        int rising = s.flags & ~lastFlags;
        lastFlags = s.flags;
        // Drop-off speech comes from the advisor (it includes the belt's drop flag), not from here.
        if ((rising & Protocol.FLAG_SENSOR_FAULT) != 0) speaker.say(getString(R.string.sensor_fault_spoken));
        if ((rising & Protocol.FLAG_DRIVER_MISSING) != 0) speaker.say(getString(R.string.motor_fault_spoken));
        if ((rising & Protocol.FLAG_FWD_BLOCKED) != 0 && mode != Mode.LOOK) speaker.say(getString(R.string.fwd_blocked_spoken));
        long now = System.currentTimeMillis();
        if (s.has(Protocol.FLAG_FLOOR_UNSEEN) && now - lastFloorUnseenWarning > 60_000) {
            lastFloorUnseenWarning = now;
            speaker.say(getString(R.string.floor_unseen_spoken));
        }
    }

    private String formatCm(int cm) {
        if (cm == Protocol.NO_ECHO) return getString(R.string.clear_range);
        if (cm == Protocol.FAULT) return getString(R.string.fault);
        return cm + " cm";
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
        voiceInput.destroy();
        describer.close();
        navigator.shutdown();
        if (tone != null) tone.release();
        if (session != null) {
            session.close();
            session = null;
        }
        analysisExecutor.execute(() -> {
            YoloDetector d = detector;
            detector = null;
            if (d != null) d.close();
        });
        analysisExecutor.shutdown();
        super.onDestroy();
    }

    // ---------------- modes & volume keys ----------------

    /**
     * Volume up = next mode, volume down = previous mode (short press). Holding a key ~0.7 s does
     * the mode's action instead: hold up = describe / repeat / status, hold down = speak.
     * (Don't hold both together: that is Android's accessibility shortcut.)
     */
    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int code = e.getKeyCode();
        if (code != KeyEvent.KEYCODE_VOLUME_UP && code != KeyEvent.KEYCODE_VOLUME_DOWN) return super.dispatchKeyEvent(e);
        int k = code == KeyEvent.KEYCODE_VOLUME_UP ? 0 : 1;
        if (e.getAction() == KeyEvent.ACTION_DOWN) {
            if (e.getRepeatCount() == 0) {
                keyLong[k] = false;
                main.removeCallbacks(longPress[k]);
                main.postDelayed(longPress[k], LONG_PRESS_MS);
            }
        } else if (e.getAction() == KeyEvent.ACTION_UP) {
            main.removeCallbacks(longPress[k]);
            if (!keyLong[k]) setMode(k == 0 ? mode.next() : mode.previous(), true);
        }
        return true;                                   // never change the volume
    }

    private void onVolumeHold(boolean up) {
        keyLong[up ? 0 : 1] = true;
        if (up) modeAction(); else listenForVoice();
    }

    private void setMode(Mode m, boolean announce) {
        Mode old = mode;
        mode = m;
        renderMode();
        if (old == Mode.OUTDOOR && m != Mode.OUTDOOR) navigator.stopSensors();
        if (old == Mode.INDOOR && m != Mode.INDOOR) indoor.leave();
        if (m == Mode.OUTDOOR) {
            if (granted(Manifest.permission.ACCESS_FINE_LOCATION)) navigator.startSensors();
            else locationLauncher.launch(Manifest.permission.ACCESS_FINE_LOCATION);
        }
        if (m == Mode.LOOK || old == Mode.LOOK) showLookState(m == Mode.LOOK);
        if (old == Mode.LOOK && m != Mode.LOOK) planner.reset();      // the old plan is stale after pointing around
        if (m == Mode.LOOK) describer.prepare(new SceneDescriber.Callback() {
            @Override public void onAnswer(String text) { speaker.say(text); }
            @Override public void onFailed(String why) { }
        });
        if (!guiding) setGuiding(true);
        if (announce) {
            boolean first = hintGiven.add(m);
            String extra = m == Mode.INDOOR && !first ? " " + indoor.status()
                    : m == Mode.LOOK && !first ? " Obstacle warnings off." : "";
            speaker.now(first ? m.spoken + ". " + m.hint : m.spoken + "." + extra);
            if (ble.isConnected()) ble.send(Protocol.vibrate(60, 60, 60, 80));   // tap: mode changed
        }
    }

    /** Look mode switches obstacle detection off: clear the warnings on screen. */
    private void showLookState(boolean look) {
        int v = look ? View.INVISIBLE : View.VISIBLE;
        overlay.setVisibility(v);
        miniMap.setVisibility(v);
        if (look) {
            direction.setKind(DirectionView.Kind.PAUSED);
            decisionText.setTextColor(Color.WHITE);
            decisionText.setText(R.string.look_no_obstacles);
        }
    }

    private void renderMode() {
        modeChip.setText(getString(R.string.mode_chip, mode.spoken));
    }

    /** Hold volume up. */
    private void modeAction() {
        switch (mode) {
            case WALK:
                speaker.now(decisionText.getText() + ". " + beltText.getText().toString().replace("● ", "") + ".");
                break;
            case LOOK:
                speaker.now("Looking.");
                takeSnapshot(img -> describer.describe(img, answerToSpeech()));
                break;
            case OUTDOOR:
                navigator.repeat();
                break;
            case INDOOR:
                speaker.now(indoor.status());
                break;
        }
    }

    /** Hold volume down: listen for one phrase, then act on it for the current mode. */
    private void listenForVoice() {
        if (!granted(Manifest.permission.RECORD_AUDIO)) {
            speaker.now("WaySense needs microphone permission for voice.");
            micLauncher.launch(Manifest.permission.RECORD_AUDIO);
            return;
        }
        if (voiceInput.isListening()) return;
        speaker.hold(true);
        voiceInput.listen(new VoiceInput.Callback() {
            @Override public void onReady(boolean earbuds) {
                // with the earbud mic on, normal media audio is paused: beep on the call stream instead
                ToneGenerator t = earbuds ? callTone() : tone;
                if (t != null) t.startTone(ToneGenerator.TONE_PROP_BEEP, 150);
            }
            @Override public void onText(String text) {
                speaker.hold(false);
                onVoice(text);
            }
            @Override public void onFailed(String why) {
                speaker.hold(false);
                speaker.now(why);
            }
        });
    }

    private ToneGenerator callBeep;

    private ToneGenerator callTone() {
        if (callBeep == null) {
            try { callBeep = new ToneGenerator(AudioManager.STREAM_VOICE_CALL, 80); } catch (RuntimeException e) { return tone; }
        }
        return callBeep;
    }

    private void onVoice(String raw) {
        String text = raw.trim();
        String lower = text.toLowerCase(Locale.ROOT);
        if (mode == Mode.INDOOR && indoor.command(text, SystemClock.elapsedRealtime())) return;
        String place = stripPrefix(lower, text, "take me to", "navigate to", "go to", "directions to", "how do i get to");
        if (place != null && mode == Mode.WALK && indoor.knowsPlace(place)) {   // a saved room: indoor route
            setMode(Mode.INDOOR, false);
            indoor.command(text, SystemClock.elapsedRealtime());
            return;
        }
        if (place != null && !place.isEmpty() && mode != Mode.LOOK) {      // works from any mode except Look
            if (mode != Mode.OUTDOOR) setMode(Mode.OUTDOOR, false);
            speaker.now("Finding a route to " + place + ".");
            navigator.routeTo(place);
            return;
        }
        if (lower.equals("stop") || lower.startsWith("cancel")) {
            navigator.cancelRoute();
            speaker.now("Route cancelled.");
            return;
        }
        switch (mode) {
            case LOOK:
                speaker.now("Let me look.");
                takeSnapshot(img -> describer.ask(img, text, answerToSpeech()));
                break;
            case OUTDOOR:
                speaker.now("Finding a route to " + text + ".");
                navigator.routeTo(text);
                break;
            default:
                if (lower.contains("front") || lower.contains("describe") || lower.contains("what is") || lower.contains("what's")) {
                    speaker.now("Looking.");
                    takeSnapshot(img -> describer.ask(img, text, answerToSpeech()));
                } else {
                    speaker.now("Say take me to, and a place. Or ask what is in front of me.");
                }
        }
    }

    private static String stripPrefix(String lower, String original, String... prefixes) {
        for (String p : prefixes) if (lower.startsWith(p)) return original.substring(p.length()).trim();
        return null;
    }

    private SceneDescriber.Callback answerToSpeech() {
        return new SceneDescriber.Callback() {
            @Override public void onAnswer(String text) { speaker.now(text); }
            @Override public void onFailed(String why) { speaker.now(why); }
        };
    }

    /** Next camera frame, upright. Starts guiding if it was paused (frames only flow while guiding). */
    private void takeSnapshot(java.util.function.Consumer<Bitmap> use) {
        if (!guiding) setGuiding(true);
        pendingShot.set(use);
        main.postDelayed(() -> {
            if (pendingShot.compareAndSet(use, null)) speaker.now("The camera isn't ready yet.");
        }, 4000);
    }

    private static Bitmap uprightCopy(Bitmap src, int rotation, int maxSide) {
        Matrix m = new Matrix();
        float scale = Math.min(1f, maxSide / (float) Math.max(src.getWidth(), src.getHeight()));
        m.postScale(scale, scale);
        m.postRotate(rotation);
        return Bitmap.createBitmap(src, 0, 0, src.getWidth(), src.getHeight(), m, true);
    }

    /** Long-press the mode label: Google Maps key, Gemini (Firebase) status, App Check token. */
    private void showSettings() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = Math.round(20 * getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad / 2, pad, 0);
        TextView info = new TextView(this);
        boolean fb = FirebaseSetup.init(this);
        String token = fb ? FirebaseSetup.debugToken(this) : null;
        info.setText(getString(R.string.settings_info,
                (fb ? getString(R.string.gemini_ready) : FirebaseSetup.problem())
                        + (SceneDescriber.lastError.isEmpty() ? "" : "\nLast Gemini error: "
                        + SceneDescriber.lastError.substring(0, Math.min(300, SceneDescriber.lastError.length())))
                        + (navigator.problem().isEmpty() ? "" : "\nLast route problem: " + navigator.problem()),
                token == null ? getString(R.string.token_none) : token));
        info.setTextIsSelectable(true);
        EditText key = new EditText(this);
        key.setHint(R.string.maps_key_hint);
        key.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        String savedKey = getSharedPreferences(PREFS, MODE_PRIVATE).getString(PREF_MAPS_KEY, "");
        key.setText(savedKey.isEmpty() ? assetText("maps_api_key.txt") : savedKey);
        box.addView(info);
        box.addView(key);
        TextView indoorInfo = new TextView(this);
        indoorInfo.setText(getString(R.string.indoor_summary, indoor.summary()));
        indoorInfo.setPadding(0, pad / 2, 0, 0);
        box.addView(indoorInfo);
        android.widget.Button clearIndoor = new android.widget.Button(this);
        clearIndoor.setText(R.string.clear_indoor);
        clearIndoor.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setMessage(R.string.clear_indoor_confirm)
                .setPositiveButton(R.string.clear_indoor, (d, w) -> {
                    indoor.clear();
                    indoorInfo.setText(getString(R.string.indoor_summary, indoor.summary()));
                    Toast.makeText(this, R.string.indoor_cleared, Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton(R.string.cancel, null)
                .show());
        box.addView(clearIndoor);
        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle(R.string.settings_title)
                .setView(box)
                .setPositiveButton(R.string.save, (d, w) -> {
                    String k = key.getText().toString().trim();
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(PREF_MAPS_KEY, k).apply();
                    navigator.setApiKey(k);
                    Toast.makeText(this, R.string.saved, Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton(R.string.cancel, null);
        if (token != null) b.setNeutralButton(R.string.copy_token, (d, w) -> {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("App Check debug token", token));
            Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show();
        });
        b.show();
    }

    private String assetText(String name) {
        try (java.io.InputStream in = getAssets().open(name)) {
            byte[] b = new byte[256];
            int n = in.read(b);
            return n > 0 ? new String(b, 0, n, java.nio.charset.StandardCharsets.UTF_8).trim() : "";
        } catch (java.io.IOException e) {
            return "";
        }
    }

    private static final String PREFS = "waysense";
    private static final String PREF_FLOOR = "floor_below_camera";
    private float savedFloor = Float.NaN;
    private long savedFloorAt = 0;

    /** Remember how far below the phone the floor is, for the next start (every 10 s at most). */
    private void rememberFloor(float rel) {
        if (Float.isNaN(rel)) return;
        long now = System.currentTimeMillis();
        if (now - savedFloorAt < 10_000 && !Float.isNaN(savedFloor)) return;
        if (Float.isNaN(savedFloor) || Math.abs(rel - savedFloor) > 0.02f) {
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putFloat(PREF_FLOOR, rel).apply();
            savedFloor = rel;
        }
        savedFloorAt = now;
    }
}
