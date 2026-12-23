package com.example.whatson;

import android.accessibilityservice.AccessibilityService;
import android.view.accessibility.AccessibilityEvent;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Two small jobs, neither of which reads anything on screen (it only sees which app's window came to the front):
 *  1. Keeps the Home key landing on What's On: the Sony Home key opens Google TV's home, so this sends you straight back.
 *  2. Tells the What's On server when you leave a streaming app after watching for a while, so the server can have the
 *     viewing history refreshed (the scan itself runs on the NAS, not here).
 */
public class RowReaderService extends AccessibilityService {
    static final String GTV = "com.google.android.apps.tv.launcherx";
    static final String OURS = "com.example.whatson";
    static final String DREAM = "com.google.android.apps.tv.dreamx";   // the screensaver
    static final long MIN_WATCH_MS = 60 * 1000;                        // shorter visits are just browsing

    static String serviceFor(String pkg) {
        if ("com.netflix.ninja".equals(pkg)) return "netflix";
        if ("com.amazon.amazonvideo.livingroom".equals(pkg)) return "prime";
        if ("au.com.stan.and".equals(pkg)) return "stan";
        if ("au.com.streamotion.ares.tv".equals(pkg)) return "binge";
        if ("com.disney.disneyplus".equals(pkg)) return "disney";
        if ("com.plexapp.android".equals(pkg)) return "plex";
        if ("com.google.android.youtube.tv".equals(pkg)) return "youtube";
        return null;
    }

    String current = null;   // streaming service whose window was last in front, if any
    long since = 0;

    @Override
    public void onAccessibilityEvent(AccessibilityEvent e) {
        if (e == null || e.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return;
        String pkg = String.valueOf(e.getPackageName());
        String svc = serviceFor(pkg);
        if (svc != null) {
            if (!svc.equals(current)) { current = svc; since = System.currentTimeMillis(); }
            return;
        }
        // only a real hand-over counts as leaving: What's On, Google TV's home or the screensaver coming to the front
        // (system overlays such as the volume bar also raise window events and must not)
        if (current != null && (OURS.equals(pkg) || GTV.equals(pkg) || DREAM.equals(pkg))) {
            if (System.currentTimeMillis() - since >= MIN_WATCH_MS) report(current);
            current = null;
        }
        if (GTV.equals(pkg)) {
            CharSequence cls = e.getClassName();
            if (cls != null && cls.toString().endsWith("HomeActivity")) {
                try {
                    android.content.Intent i = new android.content.Intent(this, MainActivity.class);
                    i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK | android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
                    startActivity(i);
                } catch (Throwable ignored) { }
            }
        }
    }

    void report(final String service) {
        new Thread(new Runnable() {
            @Override public void run() {
                // a few tries, so a server that is briefly down (it restarts for updates) does not lose the report
                for (int attempt = 0; attempt < 4; attempt++) {
                    try {
                        HttpURLConnection c = (HttpURLConnection) new URL(MainActivity.BASE_URL + "/api/exited").openConnection();
                        c.setConnectTimeout(5000);
                        c.setReadTimeout(5000);
                        c.setRequestMethod("POST");
                        c.setDoOutput(true);
                        c.setRequestProperty("Content-Type", "application/json");
                        OutputStream o = c.getOutputStream();
                        o.write(("{\"service\":\"" + service + "\",\"from\":\"tv\"}").getBytes("UTF-8"));
                        o.close();
                        int code = c.getResponseCode();
                        c.disconnect();
                        if (code == 200) return;
                    } catch (Throwable ignored) { }
                    try { Thread.sleep(8000); } catch (InterruptedException ie) { return; }
                }
            }
        }).start();
    }

    @Override
    public void onInterrupt() { }
}
