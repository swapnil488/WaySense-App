package com.waysense.app;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;

/**
 * How far the back camera points below the horizon, from the gravity sensor.
 * Phone upright in portrait = 0°, lying flat screen-up = 90°.
 */
class TiltSensor implements SensorEventListener {

    private final SensorManager sensorManager;
    private final Sensor sensor;
    private volatile float pitchDeg = 20f; // sensible default until the first reading
    private boolean first = true;

    public TiltSensor(Context context) {
        sensorManager = (SensorManager) context.getSystemService(Context.SENSOR_SERVICE);
        Sensor gravity = sensorManager.getDefaultSensor(Sensor.TYPE_GRAVITY);
        sensor = gravity != null ? gravity : sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
    }

    public void start() {
        if (sensor != null) sensorManager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME);
    }

    public void stop() {
        sensorManager.unregisterListener(this);
    }

    public float pitchDeg() {
        return pitchDeg;
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        float y = event.values[1];
        float z = event.values[2];
        float p = (float) Math.toDegrees(Math.atan2(z, y));
        if (first) {
            pitchDeg = p;
            first = false;
        } else {
            pitchDeg = pitchDeg * 0.85f + p * 0.15f;
        }
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {
    }
}
