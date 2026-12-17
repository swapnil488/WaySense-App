package com.waysense.app;

import android.annotation.SuppressLint;
import android.content.Context;
import android.hardware.GeomagneticField;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Outdoor mode: walking directions from the Google Routes API, followed with GPS and the compass.
 * WaySense stays on screen (the camera keeps watching for obstacles) and speaks the turns itself.
 * All callbacks on the main thread.
 */
final class OutdoorNavigator implements LocationListener, SensorEventListener {

    interface Voice {
        /** Navigation sentence (turns, arrival). */
        void say(String text, boolean important);
    }

    private static final String TAG = "WaySense";
    private static final String ROUTES_URL = "https://routes.googleapis.com/directions/v2:computeRoutes";
    private static final String PLACES_URL = "https://places.googleapis.com/v1/places:searchText";
    private static final String PLACES_FIELDS = "places.displayName,places.location,places.formattedAddress";
    private static final String FIELD_MASK = "routes.distanceMeters,routes.duration,"
            + "routes.legs.steps.navigationInstruction,routes.legs.steps.distanceMeters,"
            + "routes.legs.steps.startLocation,routes.legs.steps.endLocation,"
            + "routes.legs.steps.polyline.encodedPolyline,routes.legs.endLocation";

    private static final float ANNOUNCE_AHEAD_M = 30f;     // "In 30 metres, turn left"
    private static final float TURN_NOW_M = 8f;            // "Turn left now"
    private static final float ARRIVED_M = 12f;
    private static final float OFF_ROUTE_M = 25f;
    private static final int OFF_ROUTE_FIXES = 3;
    private static final long REROUTE_GAP_MS = 20_000;
    private static final float POOR_ACCURACY_M = 30f;
    private static final float HEADING_OFF_DEG = 35f;
    private static final long HEADING_CUE_GAP_MS = 7000;
    private static final float LOOK_AHEAD_M = 15f;

    static final class Step {
        String instruction;
        String maneuver;
        int distanceM;
        final List<double[]> points = new ArrayList<>();   // lat, lng
        double cumStartM;                                    // route distance where this step starts
    }

    private final Context context;
    private final Voice voice;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService net = Executors.newSingleThreadExecutor();
    private final LocationManager locations;
    private final SensorManager sensors;
    private final Sensor rotation;

    private String apiKey = "";
    private String destination;              // what the user said
    private String destinationLabel;         // what Google found ("DMart, Sector 19")
    private double[] destinationLatLng;      // found once, so re-routes go to the same place
    private final List<Step> steps = new ArrayList<>();
    private final List<double[]> path = new ArrayList<>();  // whole route
    private final List<Double> pathCum = new ArrayList<>();
    private double routeLengthM;
    private double[] end;
    private boolean active, routing;
    private int announcedStep = -1, turnNowStep = -1;
    private int offRouteCount;
    private long lastRerouteAt, lastHeadingCueAt, lastAccuracyWarnAt;
    private Location last;
    private float headingDeg = Float.NaN;                     // where the camera faces, true north
    private final float[] rot = new float[9], remapped = new float[9], orient = new float[3];

    OutdoorNavigator(Context context, Voice voice) {
        this.context = context.getApplicationContext();
        this.voice = voice;
        locations = (LocationManager) context.getSystemService(Context.LOCATION_SERVICE);
        sensors = (SensorManager) context.getSystemService(Context.SENSOR_SERVICE);
        rotation = sensors == null ? null : sensors.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR);
    }

    void setApiKey(String key) { apiKey = key == null ? "" : key.trim(); }

    boolean hasKey() { return !apiKey.isEmpty(); }

    boolean hasRoute() { return !steps.isEmpty(); }

    // ---------------- start / stop ----------------

    /** Starts GPS + compass (needs location permission). */
    @SuppressLint("MissingPermission")
    void startSensors() {
        if (active) return;
        active = true;
        try {
            if (locations.isProviderEnabled(LocationManager.GPS_PROVIDER))
                locations.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000, 0, this, Looper.getMainLooper());
            if (locations.isProviderEnabled(LocationManager.NETWORK_PROVIDER))
                locations.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 3000, 0, this, Looper.getMainLooper());
            Location g = locations.getLastKnownLocation(LocationManager.GPS_PROVIDER);
            Location n = locations.getLastKnownLocation(LocationManager.NETWORK_PROVIDER);
            last = g != null ? g : n;
        } catch (SecurityException e) {
            Log.w(TAG, "No location permission", e);
        }
        if (rotation != null) sensors.registerListener(this, rotation, SensorManager.SENSOR_DELAY_UI);
    }

    void stopSensors() {
        if (!active) return;
        active = false;
        locations.removeUpdates(this);
        if (sensors != null) sensors.unregisterListener(this);
    }

    boolean locationOn() {
        return locations.isProviderEnabled(LocationManager.GPS_PROVIDER)
                || locations.isProviderEnabled(LocationManager.NETWORK_PROVIDER);
    }

    void cancelRoute() {
        steps.clear();
        path.clear();
        pathCum.clear();
        destination = null;
        destinationLabel = null;
        destinationLatLng = null;
        announcedStep = turnNowStep = -1;
    }

    /** Asks Google for a walking route from here to what the user said. */
    void routeTo(String place) {
        if (!hasKey()) { voice.say("Outdoor mode needs a Google Maps key. Ask a sighted helper to add it in settings.", true); return; }
        if (!locationOn()) { voice.say("Location is turned off. Turn on location to use outdoor mode.", true); return; }
        destination = place;
        destinationLabel = null;
        destinationLatLng = null;
        if (last == null) {
            voice.say("Finding where you are. One moment.", false);
            main.postDelayed(() -> { if (destination != null && !hasRoute()) requestRoute(true); }, 6000);
            return;
        }
        requestRoute(true);
    }

    /** Repeats the next instruction (hold volume up). */
    void repeat() {
        if (!hasRoute()) {
            voice.say(routing ? "Still finding the route." : "No route yet. Hold volume down and say where you want to go.", true);
            return;
        }
        if (last == null) { voice.say("Waiting for GPS.", true); return; }
        double[] p = progress(last);
        int si = stepAt(p[0]);
        Step next = si + 1 < steps.size() ? steps.get(si + 1) : null;
        double toTurn = (si + 1 < steps.size() ? steps.get(si + 1).cumStartM : routeLengthM) - p[0];
        double left = routeLengthM - p[0];
        if (next == null) voice.say(String.format(Locale.US, "%s. %s to go.", destinationName(), metres(left)), true);
        else voice.say(String.format(Locale.US, "In %s, %s. %s to go in total.", metres(toTurn), lower(next.instruction), metres(left)), true);
    }

    // ---------------- Routes API ----------------

    private void requestRoute(boolean announce) {
        if (destination == null || routing) return;
        final Location from = last;
        if (from == null) {
            lastError = "No location fix.";
            voice.say("I still can't find where you are. Try again outside, away from tall buildings.", true);
            return;
        }
        routing = true;
        lastRerouteAt = System.currentTimeMillis();
        final String dest = destination;
        final String key = apiKey;
        net.execute(() -> {
            String error = null;
            List<Step> got = new ArrayList<>();
            double[] gotEnd = null;
            int totalM = 0, seconds = 0;
            try {
                JSONObject body = new JSONObject();
                body.put("origin", new JSONObject().put("location", new JSONObject().put("latLng",
                        new JSONObject().put("latitude", from.getLatitude()).put("longitude", from.getLongitude()))));
                // Spoken names are usually shops, stations or "nearest chemist", not street addresses:
                // look them up near the user first (Places text search), then route to that point.
                if (destinationLatLng == null) {
                    String[] label = new String[1];
                    double[] found = findPlace(dest, from, key, label);
                    if (found != null) { destinationLatLng = found; destinationLabel = label[0]; }
                }
                if (destinationLatLng != null) {
                    body.put("destination", new JSONObject().put("location", new JSONObject().put("latLng",
                            new JSONObject().put("latitude", destinationLatLng[0]).put("longitude", destinationLatLng[1]))));
                } else {
                    body.put("destination", new JSONObject().put("address", dest));   // fall back: maybe it is an address
                }
                body.put("travelMode", "WALK");
                body.put("languageCode", "en-IN");
                body.put("units", "METRIC");
                JSONObject res = post(ROUTES_URL, FIELD_MASK, body.toString(), key);
                JSONArray routes = res.optJSONArray("routes");
                if (routes == null || routes.length() == 0) {
                    error = destinationLatLng == null
                            ? "I couldn't find " + dest + " near you. Try saying the area or full name, like D Mart Ulwe."
                            : "I found " + destinationLabel + ", but Google has no walking route there.";
                } else {
                    JSONObject route = routes.getJSONObject(0);
                    totalM = route.optInt("distanceMeters");
                    seconds = parseSeconds(route.optString("duration"));
                    JSONObject leg = route.getJSONArray("legs").getJSONObject(0);
                    JSONObject el = leg.optJSONObject("endLocation");
                    if (el != null) gotEnd = latLng(el);
                    JSONArray st = leg.optJSONArray("steps");
                    for (int i = 0; st != null && i < st.length(); i++) {
                        JSONObject s = st.getJSONObject(i);
                        Step step = new Step();
                        JSONObject ni = s.optJSONObject("navigationInstruction");
                        // first line only: Google adds landmark lines ("Pass by ...") that make speech too long
                        step.instruction = ni == null ? "Continue" : ni.optString("instructions", "Continue").split("\n")[0].trim();
                        step.maneuver = ni == null ? "" : ni.optString("maneuver", "");
                        step.distanceM = s.optInt("distanceMeters");
                        JSONObject pl = s.optJSONObject("polyline");
                        if (pl != null) step.points.addAll(decode(pl.optString("encodedPolyline")));
                        if (step.points.isEmpty()) {
                            step.points.add(latLng(s.getJSONObject("startLocation")));
                            step.points.add(latLng(s.getJSONObject("endLocation")));
                        }
                        got.add(step);
                    }
                    if (got.isEmpty()) error = "Google sent a route without directions.";
                }
            } catch (Exception e) {
                Log.e(TAG, "Route request failed", e);
                String m = String.valueOf(e.getMessage());
                lastDetail = e.getClass().getSimpleName() + ": " + (m.length() > 200 ? m.substring(0, 200) : m);
                error = m.contains("403") || m.contains("PERMISSION_DENIED") || m.contains("API key")
                        ? "Google refused the request. Check the Maps key and that the Routes API is enabled."
                        : "I couldn't get directions. Check the internet connection.";
            }
            final String err = error;
            if (error != null) lastError = error;
            final double[] e2 = gotEnd;
            final int tm = totalM, sec = seconds;
            main.post(() -> {
                routing = false;
                if (err != null) { voice.say(err, true); return; }
                install(got, e2);
                if (announce) {
                    int min = Math.max(1, Math.round(sec / 60f));
                    voice.say(String.format(Locale.US, "Route to %s: %s, about %d minute%s. %s.", destinationName(), metres(tm), min,
                            min == 1 ? "" : "s", steps.get(0).instruction), true);
                } else {
                    voice.say("New route. " + steps.get(0).instruction + ".", true);
                }
                announcedStep = 0;
                turnNowStep = -1;
                lastHeadingCueAt = System.currentTimeMillis();
            });
        });
    }

    /** Places text search near the user. Returns {lat, lng} and the spoken label, or null. */
    private double[] findPlace(String spoken, Location near, String key, String[] label) {
        try {
            String q = spoken.trim();
            boolean nearest = q.toLowerCase(Locale.ROOT).matches("^(the )?(nearest|closest|nearby) .*");
            if (nearest) q = q.replaceFirst("(?i)^(the )?(nearest|closest|nearby) ", "");
            JSONObject body = new JSONObject()
                    .put("textQuery", q)
                    .put("languageCode", "en")
                    .put("regionCode", "IN")
                    .put("pageSize", 1)
                    .put("rankPreference", nearest ? "DISTANCE" : "RELEVANCE")
                    .put("locationBias", new JSONObject().put("circle", new JSONObject()
                            .put("center", new JSONObject().put("latitude", near.getLatitude()).put("longitude", near.getLongitude()))
                            .put("radius", nearest ? 3000.0 : 15000.0)));
            JSONArray places = post(PLACES_URL, PLACES_FIELDS, body.toString(), key).optJSONArray("places");
            if (places == null || places.length() == 0) return null;
            JSONObject p = places.getJSONObject(0);
            JSONObject loc = p.getJSONObject("location");
            String name = p.optJSONObject("displayName") != null ? p.getJSONObject("displayName").optString("text", q) : q;
            String addr = p.optString("formattedAddress", "");
            String[] parts = addr.split(",");          // "..., Ulwe, Navi Mumbai, Maharashtra 410206, India" -> "Ulwe"
            String area = parts.length >= 4 ? parts[parts.length - 4].trim() : "";
            label[0] = area.isEmpty() || name.contains(area) ? name : name + ", " + area;
            return new double[]{loc.getDouble("latitude"), loc.getDouble("longitude")};
        } catch (Exception e) {
            Log.w(TAG, "Place search failed", e);
            String m = String.valueOf(e.getMessage());
            lastPlacesError = m.contains("403") ? "Places API refused the key." : "Place search failed: " + (m.length() > 120 ? m.substring(0, 120) : m);
            return null;
        }
    }

    volatile String lastPlacesError = "";
    volatile String lastError = "", lastDetail = "";

    /** For settings: what went wrong last time. */
    String problem() {
        String p = lastError + (lastDetail.isEmpty() ? "" : " (" + lastDetail + ")") + (lastPlacesError.isEmpty() ? "" : " " + lastPlacesError);
        return p.trim();
    }

    private JSONObject post(String url, String fieldMask, String json, String key) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestMethod("POST");
        c.setConnectTimeout(10_000);
        c.setReadTimeout(15_000);
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "application/json");
        c.setRequestProperty("X-Goog-Api-Key", key);
        c.setRequestProperty("X-Goog-FieldMask", fieldMask);
        c.setRequestProperty("X-Android-Package", context.getPackageName());
        try (OutputStream o = c.getOutputStream()) { o.write(json.getBytes(StandardCharsets.UTF_8)); }
        int code = c.getResponseCode();
        InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        byte[] b = new byte[8192];
        int n;
        while (in != null && (n = in.read(b)) > 0) buf.write(b, 0, n);
        String text = buf.toString("UTF-8");
        if (code >= 400) throw new Exception("HTTP " + code + ": " + text);
        return new JSONObject(text);
    }

    private void install(List<Step> got, double[] dest) {
        steps.clear();
        steps.addAll(got);
        path.clear();
        pathCum.clear();
        double cum = 0;
        for (Step s : steps) {
            s.cumStartM = cum;
            for (double[] p : s.points) {
                if (!path.isEmpty()) {
                    double[] q = path.get(path.size() - 1);
                    double d = dist(q[0], q[1], p[0], p[1]);
                    if (d < 0.01) continue;
                    cum += d;
                }
                path.add(p);
                pathCum.add(cum);
            }
        }
        routeLengthM = cum;
        // step start distances along the actual path
        for (Step s : steps) s.cumStartM = progressOf(s.points.get(0))[0];
        end = dest != null ? dest : path.get(path.size() - 1);
        offRouteCount = 0;
    }

    // ---------------- following ----------------

    @Override
    public void onLocationChanged(Location loc) {
        if (last != null && LocationManager.GPS_PROVIDER.equals(last.getProvider())
                && LocationManager.NETWORK_PROVIDER.equals(loc.getProvider())
                && loc.getTime() - last.getTime() < 10_000) return;   // keep GPS over the coarse network fix
        last = loc;
        if (!hasRoute()) return;
        long now = System.currentTimeMillis();
        if (loc.hasAccuracy() && loc.getAccuracy() > POOR_ACCURACY_M) {
            if (now - lastAccuracyWarnAt > 60_000) {
                lastAccuracyWarnAt = now;
                voice.say("GPS signal is weak here. Directions may be off.", false);
            }
            return;
        }
        if (dist(loc.getLatitude(), loc.getLongitude(), end[0], end[1]) < ARRIVED_M) {
            voice.say("You have arrived at " + destinationName() + ".", true);
            cancelRoute();
            return;
        }
        double[] p = progress(loc);
        double along = p[0], off = p[1];
        if (off > OFF_ROUTE_M) {
            if (++offRouteCount >= OFF_ROUTE_FIXES && now - lastRerouteAt > REROUTE_GAP_MS) {
                offRouteCount = 0;
                voice.say("Off route. Finding a new way.", true);
                requestRoute(false);
            }
            return;
        }
        offRouteCount = 0;
        int si = stepAt(along);
        if (si + 1 < steps.size()) {
            Step next = steps.get(si + 1);
            double toTurn = next.cumStartM - along;
            if (toTurn <= ANNOUNCE_AHEAD_M && announcedStep < si + 1) {
                announcedStep = si + 1;
                voice.say(String.format(Locale.US, "In %s, %s.", metres(Math.max(toTurn, 5)), lower(next.instruction)), true);
            } else if (toTurn <= TURN_NOW_M && turnNowStep < si + 1) {
                turnNowStep = si + 1;
                voice.say(turnWord(next.maneuver) + " now.", true);
            }
        }
        headingCue(loc, along, now);
    }

    /** If the user faces well away from the route ahead, tell them which way to turn. */
    private void headingCue(Location loc, double along, long now) {
        if (Float.isNaN(headingDeg) || now - lastHeadingCueAt < HEADING_CUE_GAP_MS) return;
        double[] target = pointAt(Math.min(routeLengthM, along + LOOK_AHEAD_M));
        float bearing = bearing(loc.getLatitude(), loc.getLongitude(), target[0], target[1]);
        float diff = wrap(bearing - headingDeg);
        if (Math.abs(diff) < HEADING_OFF_DEG) return;
        lastHeadingCueAt = now;
        String cue = Math.abs(diff) > 135 ? "Turn around." : diff < 0
                ? (Math.abs(diff) > 70 ? "Turn left." : "Turn slightly left.")
                : (Math.abs(diff) > 70 ? "Turn right." : "Turn slightly right.");
        voice.say(cue, false);
    }

    @Override
    public void onSensorChanged(SensorEvent e) {
        SensorManager.getRotationMatrixFromVector(rot, e.values);
        // phone upright on the chest, camera facing forward: the camera axis is the device -Z
        SensorManager.remapCoordinateSystem(rot, SensorManager.AXIS_X, SensorManager.AXIS_Z, remapped);
        SensorManager.getOrientation(remapped, orient);
        float az = (float) Math.toDegrees(orient[0]);
        if (last != null) {
            az += new GeomagneticField((float) last.getLatitude(), (float) last.getLongitude(),
                    (float) last.getAltitude(), System.currentTimeMillis()).getDeclination();
        }
        az = (az + 360f) % 360f;
        headingDeg = Float.isNaN(headingDeg) ? az : headingDeg + 0.2f * wrap(az - headingDeg);
        headingDeg = (headingDeg + 360f) % 360f;
    }

    @Override public void onAccuracyChanged(Sensor sensor, int accuracy) { }
    @Override public void onProviderEnabled(String provider) { }
    @Override public void onProviderDisabled(String provider) { }
    @Override @SuppressWarnings("deprecation") public void onStatusChanged(String p, int s, android.os.Bundle b) { }

    // ---------------- geometry ----------------

    /** {distance along the route, distance off the route} for a location. */
    private double[] progress(Location loc) {
        return progressOf(new double[]{loc.getLatitude(), loc.getLongitude()});
    }

    private double[] progressOf(double[] q) {
        double best = Double.MAX_VALUE, bestAlong = 0;
        double lat0 = Math.toRadians(q[0]);
        for (int i = 0; i + 1 < path.size(); i++) {
            double[] a = path.get(i), b = path.get(i + 1);
            // local flat projection (metres) around q
            double ax = (a[1] - q[1]) * 111320 * Math.cos(lat0), ay = (a[0] - q[0]) * 110540;
            double bx = (b[1] - q[1]) * 111320 * Math.cos(lat0), by = (b[0] - q[0]) * 110540;
            double dx = bx - ax, dy = by - ay;
            double len2 = dx * dx + dy * dy;
            double t = len2 < 1e-9 ? 0 : Math.max(0, Math.min(1, -(ax * dx + ay * dy) / len2));
            double px = ax + t * dx, py = ay + t * dy;
            double d = Math.hypot(px, py);
            if (d < best) {
                best = d;
                bestAlong = pathCum.get(i) + t * (pathCum.get(i + 1) - pathCum.get(i));
            }
        }
        return new double[]{bestAlong, best};
    }

    private double[] pointAt(double along) {
        for (int i = 0; i + 1 < path.size(); i++) {
            double c0 = pathCum.get(i), c1 = pathCum.get(i + 1);
            if (along <= c1) {
                double t = c1 - c0 < 1e-6 ? 0 : (along - c0) / (c1 - c0);
                double[] a = path.get(i), b = path.get(i + 1);
                return new double[]{a[0] + t * (b[0] - a[0]), a[1] + t * (b[1] - a[1])};
            }
        }
        return path.get(path.size() - 1);
    }

    private int stepAt(double along) {
        int si = 0;
        for (int i = 0; i < steps.size(); i++) if (steps.get(i).cumStartM <= along + 1) si = i;
        return si;
    }

    static List<double[]> decode(String enc) {
        List<double[]> pts = new ArrayList<>();
        int index = 0, lat = 0, lng = 0;
        while (index < enc.length()) {
            int b, shift = 0, result = 0;
            do { b = enc.charAt(index++) - 63; result |= (b & 0x1f) << shift; shift += 5; } while (b >= 0x20 && index < enc.length());
            lat += (result & 1) != 0 ? ~(result >> 1) : (result >> 1);
            shift = 0; result = 0;
            do { b = enc.charAt(index++) - 63; result |= (b & 0x1f) << shift; shift += 5; } while (b >= 0x20 && index < enc.length());
            lng += (result & 1) != 0 ? ~(result >> 1) : (result >> 1);
            pts.add(new double[]{lat / 1e5, lng / 1e5});
        }
        return pts;
    }

    private static double[] latLng(JSONObject loc) throws Exception {
        JSONObject ll = loc.getJSONObject("latLng");
        return new double[]{ll.getDouble("latitude"), ll.getDouble("longitude")};
    }

    private static double dist(double lat1, double lng1, double lat2, double lng2) {
        float[] r = new float[1];
        Location.distanceBetween(lat1, lng1, lat2, lng2, r);
        return r[0];
    }

    private static float bearing(double lat1, double lng1, double lat2, double lng2) {
        float[] r = new float[2];
        Location.distanceBetween(lat1, lng1, lat2, lng2, r);
        return (r[1] + 360f) % 360f;
    }

    private static float wrap(float d) {
        while (d > 180) d -= 360;
        while (d < -180) d += 360;
        return d;
    }

    private static int parseSeconds(String d) {
        try { return d.endsWith("s") ? (int) Double.parseDouble(d.substring(0, d.length() - 1)) : 0; }
        catch (NumberFormatException e) { return 0; }
    }

    private static String metres(double m) {
        if (m >= 1000) return String.format(Locale.US, "%.1f kilometres", m / 1000);
        int r = m >= 100 ? (int) (Math.round(m / 10) * 10) : (int) (Math.round(m / 5) * 5);
        return Math.max(r, 5) + " metres";
    }

    private static String turnWord(String maneuver) {
        String m = maneuver == null ? "" : maneuver;
        if (m.contains("SLIGHT_LEFT")) return "Bear left";
        if (m.contains("SLIGHT_RIGHT")) return "Bear right";
        if (m.contains("SHARP_LEFT")) return "Turn sharp left";
        if (m.contains("SHARP_RIGHT")) return "Turn sharp right";
        if (m.contains("UTURN")) return "Turn around";
        if (m.contains("LEFT")) return "Turn left";
        if (m.contains("RIGHT")) return "Turn right";
        return "Go straight";
    }

    private static String lower(String s) {
        return s == null || s.isEmpty() ? "continue" : Character.toLowerCase(s.charAt(0)) + s.substring(1);
    }

    private String destinationName() {
        return destinationLabel != null ? destinationLabel : destination == null ? "your destination" : destination;
    }

    void shutdown() {
        stopSensors();
        net.shutdownNow();
    }
}
