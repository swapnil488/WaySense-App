package com.waysense.app;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/** Saves the indoor map as JSON in the app's private files (indoor_map.json). */
final class IndoorStore implements IndoorNavigator.Store {

    private static final String TAG = "IndoorStore";
    private final File file;

    IndoorStore(Context ctx) { file = new File(ctx.getFilesDir(), "indoor_map.json"); }

    @Override
    public IndoorMap load() {
        if (!file.exists()) return null;
        try {
            JSONObject o = new JSONObject(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
            IndoorMap m = new IndoorMap();
            JSONArray places = o.optJSONArray("places");
            for (int i = 0; places != null && i < places.length(); i++) {
                JSONObject p = places.getJSONObject(i);
                m.places.add(new IndoorMap.Place(p.getString("name"), (float) p.getDouble("x"),
                        (float) p.getDouble("z"), (float) p.optDouble("ang", 0)));
            }
            JSONArray paths = o.optJSONArray("paths");
            for (int i = 0; paths != null && i < paths.length(); i++) {
                JSONArray a = paths.getJSONArray(i);
                List<float[]> pts = new ArrayList<>();
                for (int j = 0; j + 1 < a.length(); j += 2) pts.add(new float[]{(float) a.getDouble(j), (float) a.getDouble(j + 1)});
                if (pts.size() >= 2) m.paths.add(pts);
            }
            JSONArray markers = o.optJSONArray("markers");
            for (int i = 0; markers != null && i < markers.length(); i++) {
                JSONObject k = markers.getJSONObject(i);
                m.markers.add(new IndoorMap.Marker(k.getInt("id"), (float) k.getDouble("x"),
                        (float) k.getDouble("z"), (float) k.getDouble("ang")));
            }
            return m;
        } catch (Exception e) {
            Log.e(TAG, "Couldn't read the indoor map", e);
            return null;
        }
    }

    @Override
    public void save(IndoorMap m) {
        try {
            JSONObject o = new JSONObject();
            o.put("version", 1);
            JSONArray places = new JSONArray();
            for (IndoorMap.Place p : m.places) {
                places.put(new JSONObject().put("name", p.name).put("x", r(p.x)).put("z", r(p.z)).put("ang", r(p.ang)));
            }
            o.put("places", places);
            JSONArray paths = new JSONArray();
            for (List<float[]> path : m.paths) {
                if (path.size() < 2) continue;
                JSONArray a = new JSONArray();
                for (float[] pt : path) { a.put(r(pt[0])); a.put(r(pt[1])); }
                paths.put(a);
            }
            o.put("paths", paths);
            JSONArray markers = new JSONArray();
            for (IndoorMap.Marker k : m.markers) {
                markers.put(new JSONObject().put("id", k.id).put("x", r(k.x)).put("z", r(k.z)).put("ang", r(k.ang)));
            }
            o.put("markers", markers);
            File tmp = new File(file.getPath() + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(o.toString().getBytes(StandardCharsets.UTF_8));
            }
            if (!tmp.renameTo(file)) Log.w(TAG, "rename failed");
        } catch (Exception e) {
            Log.e(TAG, "Couldn't save the indoor map", e);
        }
    }

    private static double r(float v) { return Math.round(v * 1000) / 1000.0; }
}
