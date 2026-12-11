package com.waysense.app;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelUuid;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * Finds the ESP32 named "WaySense", keeps the connection alive (reconnects on its own),
 * delivers status lines and sends commands one at a time.
 * Permissions must already be granted. All callbacks arrive on the main thread.
 */
@SuppressLint("MissingPermission")
final class BleLink {

    enum State { BLUETOOTH_OFF, SCANNING, CONNECTING, CONNECTED, DISCONNECTED }

    interface Listener {
        void onLinkState(State state);
        void onStatus(Protocol.Status status);
        void onHello(String firmware);
        void onCalibration(boolean ok, int floorCm);
    }

    private static final long SCAN_WINDOW_MS = 12_000;
    private static final long RETRY_DELAY_MS = 2_000;
    private static final long WRITE_TIMEOUT_MS = 1_000;

    private final Context context;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final BluetoothAdapter adapter;

    private boolean wanted;
    private boolean scanning;
    private State state = State.DISCONNECTED;
    private BluetoothGatt gatt;
    private BluetoothGattCharacteristic rx;
    private final StringBuilder lineBuffer = new StringBuilder();

    private final ArrayDeque<String> queue = new ArrayDeque<>();
    private boolean writeBusy;
    private long writeStartedAt;

    BleLink(Context context, Listener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
        BluetoothManager bm = (BluetoothManager) this.context.getSystemService(Context.BLUETOOTH_SERVICE);
        adapter = bm == null ? null : bm.getAdapter();
    }

    boolean isBluetoothOn() { return adapter != null && adapter.isEnabled(); }

    boolean isConnected() { return state == State.CONNECTED; }

    State state() { return state; }

    /** Start looking for the belt and stay connected until {@link #stop()}. */
    void start() {
        wanted = true;
        if (state == State.CONNECTED || state == State.CONNECTING || scanning) return;
        startScan();
    }

    void stop() {
        wanted = false;
        main.removeCallbacksAndMessages(null);
        stopScan();
        closeGatt();
        setState(State.DISCONNECTED);
    }

    /**
     * Queue a command line. A newer "V" (vibrate) or "A" (heartbeat) replaces an older one that
     * is still waiting, so the belt always gets the latest instruction instead of a backlog.
     */
    void send(String line) {
        if (state != State.CONNECTED || rx == null) return;
        char kind = line.charAt(0);
        if (kind == 'V' || kind == 'A') {
            for (Iterator<String> it = queue.iterator(); it.hasNext(); ) {
                if (it.next().charAt(0) == kind) it.remove();
            }
        }
        queue.add(line);
        pump();
    }

    // ---------------- scanning ----------------

    private void startScan() {
        if (!wanted) return;
        if (!isBluetoothOn()) {
            setState(State.BLUETOOTH_OFF);
            main.postDelayed(this::startScan, RETRY_DELAY_MS);
            return;
        }
        BluetoothLeScanner scanner = adapter.getBluetoothLeScanner();
        if (scanner == null) {
            main.postDelayed(this::startScan, RETRY_DELAY_MS);
            return;
        }
        List<ScanFilter> filters = new ArrayList<>();
        filters.add(new ScanFilter.Builder().setDeviceName(Protocol.DEVICE_NAME).build());
        filters.add(new ScanFilter.Builder().setServiceUuid(new ParcelUuid(Protocol.SERVICE)).build());
        ScanSettings settings = new ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build();
        try {
            scanner.startScan(filters, settings, scanCallback);
            scanning = true;
            setState(State.SCANNING);
            main.postDelayed(scanTimeout, SCAN_WINDOW_MS);
        } catch (SecurityException | IllegalStateException e) {
            main.postDelayed(this::startScan, RETRY_DELAY_MS);
        }
    }

    private final Runnable scanTimeout = () -> {
        // Restart the scan now and then: some phones quietly stop long-running scans.
        stopScan();
        main.postDelayed(this::startScan, 500);
    };

    private void stopScan() {
        main.removeCallbacks(scanTimeout);
        if (!scanning) return;
        scanning = false;
        try {
            BluetoothLeScanner scanner = adapter == null ? null : adapter.getBluetoothLeScanner();
            if (scanner != null) scanner.stopScan(scanCallback);
        } catch (SecurityException | IllegalStateException ignored) {
        }
    }

    private final ScanCallback scanCallback = new ScanCallback() {
        @Override
        public void onScanResult(int callbackType, ScanResult result) {
            main.post(() -> {
                if (!scanning || !wanted) return;
                stopScan();
                connect(result.getDevice());
            });
        }

        @Override
        public void onScanFailed(int errorCode) {
            main.post(() -> {
                scanning = false;
                main.postDelayed(BleLink.this::startScan, RETRY_DELAY_MS);
            });
        }
    };

    // ---------------- connection ----------------

    private void connect(BluetoothDevice device) {
        setState(State.CONNECTING);
        closeGatt();
        try {
            gatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE);
        } catch (SecurityException e) {
            retryLater();
        }
    }

    private void retryLater() {
        closeGatt();
        if (!wanted) return;
        setState(State.DISCONNECTED);
        main.postDelayed(this::startScan, RETRY_DELAY_MS);
    }

    private void closeGatt() {
        queue.clear();
        writeBusy = false;
        rx = null;
        lineBuffer.setLength(0);
        if (gatt != null) {
            try {
                gatt.disconnect();
                gatt.close();
            } catch (SecurityException ignored) {
            }
            gatt = null;
        }
    }

    private final BluetoothGattCallback gattCallback = new BluetoothGattCallback() {
        @Override
        public void onConnectionStateChange(BluetoothGatt g, int status, int newState) {
            main.post(() -> {
                if (g != gatt) return;
                if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                    try {
                        // Room for longer lines; services are discovered once the MTU is agreed.
                        if (!g.requestMtu(128)) g.discoverServices();
                    } catch (SecurityException e) {
                        retryLater();
                    }
                } else {
                    retryLater();
                }
            });
        }

        @Override
        public void onMtuChanged(BluetoothGatt g, int mtu, int status) {
            main.post(() -> {
                if (g != gatt) return;
                try {
                    g.discoverServices();
                } catch (SecurityException e) {
                    retryLater();
                }
            });
        }

        @Override
        public void onServicesDiscovered(BluetoothGatt g, int status) {
            main.post(() -> {
                if (g != gatt) return;
                BluetoothGattService service = g.getService(Protocol.SERVICE);
                BluetoothGattCharacteristic tx = service == null ? null : service.getCharacteristic(Protocol.TX);
                BluetoothGattCharacteristic rxChar = service == null ? null : service.getCharacteristic(Protocol.RX);
                if (tx == null || rxChar == null) {
                    retryLater();
                    return;
                }
                try {
                    g.setCharacteristicNotification(tx, true);
                    BluetoothGattDescriptor cccd = tx.getDescriptor(Protocol.CCCD);
                    if (cccd != null) {
                        writeDescriptor(g, cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
                        writeBusy = true;           // wait for onDescriptorWrite before commands
                        writeStartedAt = System.currentTimeMillis();
                    }
                } catch (SecurityException e) {
                    retryLater();
                    return;
                }
                rx = rxChar;
                setState(State.CONNECTED);
            });
        }

        @Override
        public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor d, int status) {
            main.post(() -> {
                writeBusy = false;
                pump();
            });
        }

        @Override
        public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic c, int status) {
            main.post(() -> {
                writeBusy = false;
                pump();
            });
        }

        @Override
        public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c, byte[] value) {
            if (Protocol.TX.equals(c.getUuid())) received(value);
        }

        @Override
        @SuppressWarnings("deprecation")
        public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic c) {
            // Android 12 and older only; Android 13+ uses the method above.
            if (Build.VERSION.SDK_INT < 33 && Protocol.TX.equals(c.getUuid())) received(c.getValue());
        }
    };

    @SuppressWarnings("deprecation")
    private static void writeDescriptor(BluetoothGatt g, BluetoothGattDescriptor d, byte[] value) {
        if (Build.VERSION.SDK_INT >= 33) {
            g.writeDescriptor(d, value);
        } else {
            d.setValue(value);
            g.writeDescriptor(d);
        }
    }

    // ---------------- data ----------------

    private void received(byte[] value) {
        if (value == null) return;
        final String chunk = new String(value, StandardCharsets.US_ASCII);
        main.post(() -> {
            lineBuffer.append(chunk);
            int nl;
            while ((nl = lineBuffer.indexOf("\n")) >= 0) {
                String line = lineBuffer.substring(0, nl).trim();
                lineBuffer.delete(0, nl + 1);
                handleLine(line);
            }
            if (lineBuffer.length() > 256) lineBuffer.setLength(0);
        });
    }

    private void handleLine(String line) {
        if (line.isEmpty()) return;
        if (line.startsWith("S,")) {
            Protocol.Status s = Protocol.Status.parse(line, System.currentTimeMillis());
            if (s != null) listener.onStatus(s);
        } else if (line.startsWith("C,")) {
            String[] p = line.split(",");
            int cm = 0;
            try { if (p.length > 2) cm = Integer.parseInt(p[2].trim()); } catch (NumberFormatException ignored) { }
            listener.onCalibration(p.length > 1 && "ok".equals(p[1]), cm);
        } else if (line.startsWith("H,")) {
            String[] p = line.split(",");
            listener.onHello(p.length > 2 ? p[2] : "?");
        }
    }

    @SuppressWarnings("deprecation")
    private void pump() {
        if (writeBusy && System.currentTimeMillis() - writeStartedAt > WRITE_TIMEOUT_MS) writeBusy = false;
        if (writeBusy || queue.isEmpty() || gatt == null || rx == null) return;
        byte[] data = queue.peek().getBytes(StandardCharsets.US_ASCII);
        try {
            boolean ok;
            if (Build.VERSION.SDK_INT >= 33) {
                ok = gatt.writeCharacteristic(rx, data, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE)
                        == BluetoothGatt.GATT_SUCCESS;
            } else {
                rx.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE);
                rx.setValue(data);
                ok = gatt.writeCharacteristic(rx);
            }
            if (ok) {
                queue.poll();
                writeBusy = true;
                writeStartedAt = System.currentTimeMillis();
            } else {
                main.postDelayed(this::pump, 50);
            }
        } catch (SecurityException e) {
            retryLater();
        }
    }

    private void setState(State s) {
        if (state == s) return;
        state = s;
        listener.onLinkState(s);
    }
}
