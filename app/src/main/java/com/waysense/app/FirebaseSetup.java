package com.waysense.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import com.google.firebase.FirebaseApp;
import com.google.firebase.FirebaseOptions;
import com.google.firebase.appcheck.FirebaseAppCheck;
import com.google.firebase.appcheck.debug.DebugAppCheckProviderFactory;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Starts Firebase from assets/google-services.json (kept out of Git: the repo is public), so
 * the build needs no Google Services Gradle plugin and works without the file too.
 */
final class FirebaseSetup {

    private static final String TAG = "WaySense";
    private static final String ASSET = "google-services.json";
    private static final Pattern UUID = Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

    private static boolean ready;
    private static String problem = "Firebase config not added yet (assets/google-services.json).";

    static synchronized boolean init(Context ctx) {
        if (ready) return true;
        try {
            if (!FirebaseApp.getApps(ctx).isEmpty()) { ready = true; return true; }
            String json;
            try (InputStream in = ctx.getAssets().open(ASSET)) {
                byte[] b = new byte[in.available()];
                int n = 0;
                while (n < b.length) { int r = in.read(b, n, b.length - n); if (r < 0) break; n += r; }
                json = new String(b, 0, n, StandardCharsets.UTF_8);
            }
            JSONObject root = new JSONObject(json);
            JSONObject project = root.getJSONObject("project_info");
            JSONArray clients = root.getJSONArray("client");
            JSONObject client = null;
            for (int i = 0; i < clients.length(); i++) {
                JSONObject c = clients.getJSONObject(i);
                String pkg = c.getJSONObject("client_info").getJSONObject("android_client_info").optString("package_name");
                if (ctx.getPackageName().equals(pkg)) { client = c; break; }
            }
            if (client == null) {
                problem = "google-services.json has no Android app with package " + ctx.getPackageName() + ".";
                return false;
            }
            FirebaseOptions options = new FirebaseOptions.Builder()
                    .setApplicationId(client.getJSONObject("client_info").getString("mobilesdk_app_id"))
                    .setApiKey(client.getJSONArray("api_key").getJSONObject(0).getString("current_key"))
                    .setProjectId(project.getString("project_id"))
                    .setGcmSenderId(project.optString("project_number"))
                    .setStorageBucket(project.optString("storage_bucket"))
                    .build();
            FirebaseApp app = FirebaseApp.initializeApp(ctx, options);
            seedDebugToken(ctx, app);
            // App Check (Firebase enforces it for AI Logic by default). This sideloaded build uses
            // the debug provider: its token has to be added once in the Firebase console.
            FirebaseAppCheck.getInstance().installAppCheckProviderFactory(DebugAppCheckProviderFactory.getInstance());
            FirebaseAppCheck.getInstance().getAppCheckToken(false);   // creates the debug token
            ready = true;
            return true;
        } catch (java.io.FileNotFoundException e) {
            return false;
        } catch (Exception e) {
            Log.e(TAG, "Firebase setup failed", e);
            problem = "Firebase setup failed: " + e.getMessage();
            return false;
        }
    }

    /**
     * The debug token registered in the Firebase console ships in assets/appcheck_debug_token.txt
     * (gitignored). The App Check debug provider keeps its secret in its own preferences; putting
     * ours there first means nobody has to copy a token off the phone.
     */
    private static void seedDebugToken(Context ctx, FirebaseApp app) {
        try (InputStream in = ctx.getAssets().open("appcheck_debug_token.txt")) {
            byte[] b = new byte[64];
            int n = in.read(b);
            String token = n > 0 ? new String(b, 0, n, StandardCharsets.UTF_8).trim() : "";
            if (!UUID.matcher(token).matches()) return;
            ctx.getSharedPreferences("com.google.firebase.appcheck.debug.store." + app.getPersistenceKey(), Context.MODE_PRIVATE)
                    .edit().putString("com.google.firebase.appcheck.debug.DEBUG_SECRET", token).apply();
        } catch (Exception ignored) {
            // no token file: the debug provider makes its own (shown in WaySense settings)
        }
    }

    static boolean isReady() { return ready; }

    static String problem() { return problem; }

    /** The App Check debug token to add in the Firebase console, or null if not created yet. */
    static String debugToken(Context ctx) {
        File dir = new File(ctx.getApplicationInfo().dataDir, "shared_prefs");
        File[] files = dir.listFiles();
        if (files == null) return null;
        for (File f : files) {
            String name = f.getName();
            if (!name.contains("appcheck") || !name.endsWith(".xml")) continue;
            SharedPreferences p = ctx.getSharedPreferences(name.substring(0, name.length() - 4), Context.MODE_PRIVATE);
            for (Map.Entry<String, ?> e : p.getAll().entrySet()) {
                if (e.getKey().toLowerCase().contains("debug") && e.getValue() instanceof String
                        && UUID.matcher((String) e.getValue()).matches()) return (String) e.getValue();
            }
        }
        return null;
    }

    private FirebaseSetup() {}
}
