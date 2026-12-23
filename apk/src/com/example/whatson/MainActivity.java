package com.example.whatson;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.LruCache;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** What's On: native Android TV home for new and upcoming titles on your streaming services. */
public class MainActivity extends Activity {
    // Set by build.ps1 -Server http://your-server:8787
    static final String BASE_URL = "http://YOUR-SERVER:8787";

    static final int BG = 0xFF0B0D12, CARD = 0xFF161A22, TEXT = 0xFFF2F4F8, MUTED = 0xFF9AA3B2,
            ACCENT = 0xFFFFB347, PANEL = 0xFF10131A, BTN = 0xFF2A2F3D;

    static final String[] GAMING = {"com.valvesoftware.steamlink", "com.limelight", "com.playstation.remoteplay.tv"};
    static final Set<String> HIDE = new HashSet<String>(Arrays.asList(
            "com.example.whatson", "com.spocky.projengmenu", "com.vewd.core.browser",
            "com.android.tv.settings", "com.android.vending", "com.sony.dtv.ecodashboard",
            "com.sony.dtv.livingfit", "com.sony.dtv.notificationcenter", "com.sony.dtv.smartmediaapp",
            "com.sony.dtv.timers", "com.sony.dtv.tvlin"));

    static final String[][] SERVICES = { // name in data, short name, badge colour, text colour, package
            {"Netflix", "Netflix", "#E50914", "#FFFFFF", "com.netflix.ninja"},
            {"Amazon Prime Video", "Prime", "#00A8E1", "#000000", "com.amazon.amazonvideo.livingroom"},
            {"Stan", "Stan", "#0A6CFF", "#FFFFFF", "au.com.stan.and"},
            {"Binge", "Binge", "#7B2FF7", "#FFFFFF", "com.amazon.amazonvideo.livingroom"},
            {"Disney Plus", "Disney+", "#113CCF", "#FFFFFF", "com.disney.disneyplus"},
            {"Paramount+", "Paramount+", "#0064FF", "#FFFFFF", "com.amazon.amazonvideo.livingroom"},   // channels inside Prime Video
            {"HBO Max", "HBO Max", "#5822B4", "#FFFFFF", "com.amazon.amazonvideo.livingroom"},
            {"AMC+", "AMC+", "#1A1A1A", "#FFFFFF", "com.amazon.amazonvideo.livingroom"},
            {"BritBox", "BritBox", "#0B2A5B", "#FFFFFF", "com.amazon.amazonvideo.livingroom"},
            {"Plex", "Plex", "#E5A00D", "#000000", "com.plexapp.android"}};

    static final String[][] MENU = {{"home", "Home"}, {"search", "Search"}, {"find", "Find"}, {"apps", "Apps"}, {"movies", "Movies"}, {"tv", "TV"}, {"services", "Services"}, {"youtube", "YouTube"}, {"plex", "Plex"}, {"gaming", "Gaming"}};

    float S = 1f;
    static final int SIDE = 96, POSTER_W = 228, POSTER_H = 342, PER_ROW = 10;   // side margin = 5% of a 1920 screen
    final Handler ui = new Handler(Looper.getMainLooper());
    final ExecutorService pool = Executors.newFixedThreadPool(4);
    LruCache<String, Bitmap> cache;

    FrameLayout root;
    ScrollView scroll;
    LinearLayout content;
    View scrim;
    LinearLayout drawer;
    FrameLayout detail;
    final List<TextView> menuItems = new ArrayList<TextView>();
    final List<Section> sections = new ArrayList<Section>();

    String view = "home";
    android.widget.EditText searchBox;   // kept between rebuilds so the typed text survives
    JSONObject searchResult;             // last answer from /api/search
    String searchMsg = "";
    String lastRaw;
    JSONObject data;
    long loadedAt;
    Tile firstTile;
    String allTitle = "", allFrom = "home", returnRow = null;   // the "See all" page
    View returnTile = null;
    static final int PREVIEW_H = 260;
    LinearLayout preview;                       // details of the highlighted poster, above the rows
    TextView pvTitle, pvView, pvMeta, pvScores, pvText;
    List<JSONObject> pickPool = null;           // "Pick for me": the shuffled list while its dialog is open
    int pickAt = 0;
    // the Find page: chosen filters and which chip has the highlight
    static final String[][] CHIPS = {
        {"Any", "Movies", "Series"},
        {"Any", "Comedy", "Crime", "Drama", "Action", "Thriller", "Mystery", "Horror", "Sci-Fi", "Family", "Animation", "Documentary"},
        {"Any", "Under 45 min", "Under 100 min", "Under 2 hours"}};
    static final String[] CHIP_LABELS = {"Type", "Genre", "Length"};
    final int[] filter = {0, 0, 0};
    String chipFocus = "chip:0:0";
    final java.util.Set<String> hidden = new java.util.HashSet<String>();   // "Not interested" titles ("tv123")
    View lastFocus;
    JSONArray hist = new JSONArray();   // watch history, kept on this TV and sent to the server with each refresh

    int px(float v) { return Math.round(v * S); }

    // ------------------------------------------------------------------ watch history
    File histFile() { return new File(getFilesDir(), "history.json"); }

    void loadHist() {
        try {
            FileInputStream in = new FileInputStream(histFile());
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            in.close();
            hist = new JSONArray(out.toString("UTF-8"));
        } catch (Exception e) { hist = new JSONArray(); }
    }

    /** One-off import: entries in import-history.json (app's external files folder) are merged in, then the file is removed. */
    void importHist() {
        try {
            File dir = getExternalFilesDir(null);   // also creates the folder so a file can be pushed into it
            if (dir == null) return;
            File f = new File(dir, "import-history.json");
            if (!f.exists()) return;
            FileInputStream in = new FileInputStream(f);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            in.close();
            JSONArray add = new JSONArray(out.toString("UTF-8"));
            for (int i = 0; i < add.length(); i++) {
                JSONObject e = add.optJSONObject(i);
                if (e == null || !e.has("id") || !e.has("type")) continue;
                removeHist(e);
                hist.put(e);
            }
            saveHist();
            f.delete();
        } catch (Exception ignored) { }
    }

    /** If this TV has no history (new TV, reinstall, data cleared), ask the server for its saved copy. */
    void restoreFromServer() {
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    HttpURLConnection c = (HttpURLConnection) new URL(BASE_URL + "/api/history").openConnection();
                    c.setConnectTimeout(8000);
                    c.setReadTimeout(20000);
                    if (c.getResponseCode() >= 400) return;
                    InputStream in = c.getInputStream();
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    in.close();
                    final JSONArray saved = new JSONObject(out.toString("UTF-8")).getJSONArray("history");
                    if (saved.length() == 0) return;
                    ui.post(new Runnable() {
                        @Override public void run() {
                            if (hist.length() != 0) return;   // the user added something meanwhile
                            hist = saved;
                            saveHist();
                            load();
                        }
                    });
                } catch (Exception ignored) { }
            }
        }).start();
    }

    static String norm(String s) { return s == null ? "" : s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", ""); }

    void saveHist() {
        try { FileOutputStream o = new FileOutputStream(histFile()); o.write(hist.toString().getBytes("UTF-8")); o.close(); } catch (Exception ignored) { }
    }

    JSONObject findHist(JSONObject it) {
        for (int i = 0; i < hist.length(); i++) {
            JSONObject h = hist.optJSONObject(i);
            if (h != null && h.optInt("id") == it.optInt("id") && h.optString("type").equals(it.optString("type"))) return h;
        }
        return null;
    }

    void removeHist(JSONObject it) {
        JSONArray n = new JSONArray();
        for (int i = 0; i < hist.length(); i++) {
            JSONObject h = hist.optJSONObject(i);
            if (h != null && !(h.optInt("id") == it.optInt("id") && h.optString("type").equals(it.optString("type")))) n.put(h);
        }
        hist = n;
    }

    /** Record that the user has watched up to this season/episode (0/0 for a movie). */
    void setHist(JSONObject it, int season, int episode) {
        removeHist(it);
        try {
            JSONObject h = new JSONObject();
            h.put("id", it.optInt("id"));
            h.put("type", it.optString("type"));
            h.put("title", it.optString("title"));
            h.put("season", season);
            h.put("episode", episode);
            h.put("ts", System.currentTimeMillis());
            hist.put(h);
        } catch (Exception ignored) { }
        saveHist();
        load();   // the server works out the new "Up next" row
    }

    void dropHist(JSONObject it) {
        removeHist(it);
        saveHist();
        load();
    }

    // ------------------------------------------------------------------ lifecycle
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        S = getResources().getDisplayMetrics().widthPixels / 1920f;
        cache = new LruCache<String, Bitmap>(24 * 1024 * 1024) {
            @Override protected int sizeOf(String k, Bitmap v) { return v.getByteCount(); }
        };
        getWindow().getDecorView().setBackgroundColor(BG);

        root = new FrameLayout(this);
        root.setBackgroundColor(BG);

        scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setClipChildren(false);
        scroll.setClipToPadding(false);
        scroll.setVerticalFadingEdgeEnabled(true);
        scroll.setFadingEdgeLength(px(70));
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setClipChildren(false);
        scroll.addView(content, new ViewGroup.LayoutParams(-1, -2));
        root.addView(scroll, new FrameLayout.LayoutParams(-1, -1));

        buildPreview();

        scrim = new View(this);
        scrim.setBackgroundColor(0xB0000000);
        scrim.setVisibility(View.GONE);
        root.addView(scrim, new FrameLayout.LayoutParams(-1, -1));

        buildDrawer();
        detail = new FrameLayout(this);
        detail.setBackgroundColor(0xDD000000);
        detail.setVisibility(View.GONE);
        detail.setClickable(true);
        root.addView(detail, new FrameLayout.LayoutParams(-1, -1));

        setContentView(root);
        loadHist();
        importHist();
        if (hist.length() == 0) restoreFromServer();
        load();
    }

    @Override
    protected void onResume() {
        super.onResume();
        repairHomeService();
        // Refresh when coming back (you may have just watched something), and again after the server's quick
        // scans have had time to finish (about 1.5 and 6.5 minutes after leaving a streaming app).
        if (data != null && System.currentTimeMillis() - loadedAt > 15 * 1000) load();
        ui.removeCallbacks(recheck1); ui.removeCallbacks(recheck2);
        ui.postDelayed(recheck1, 90 * 1000);
        ui.postDelayed(recheck2, 390 * 1000);
    }

    final Runnable recheck1 = new Runnable() { @Override public void run() { load(); } };
    final Runnable recheck2 = new Runnable() { @Override public void run() { load(); } };

    @Override
    protected void onPause() {
        ui.removeCallbacks(recheck1);
        ui.removeCallbacks(recheck2);
        super.onPause();
    }

    /** Android switches an accessibility service off when its app is force-stopped or updated. If the one-off ADB grant
     *  (pm grant com.example.whatson android.permission.WRITE_SECURE_SETTINGS) was given, switch ours back on. */
    void repairHomeService() {
        try {
            if (checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") != PackageManager.PERMISSION_GRANTED) return;
            String me = getPackageName() + "/" + getPackageName() + ".RowReaderService";
            android.content.ContentResolver cr = getContentResolver();
            String cur = android.provider.Settings.Secure.getString(cr, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            boolean listed = false;
            if (cur != null) for (String s : cur.split(":")) if (s.equals(me)) listed = true;
            if (!listed) android.provider.Settings.Secure.putString(cr, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, (cur == null || cur.isEmpty()) ? me : cur + ":" + me);
            if (android.provider.Settings.Secure.getInt(cr, android.provider.Settings.Secure.ACCESSIBILITY_ENABLED, 0) != 1)
                android.provider.Settings.Secure.putInt(cr, android.provider.Settings.Secure.ACCESSIBILITY_ENABLED, 1);
        } catch (Exception ignored) { }
    }

    @Override
    protected void onDestroy() {
        pool.shutdownNow();
        super.onDestroy();
    }

    // ------------------------------------------------------------------ keys
    boolean drawerOpen() { return drawer.getVisibility() == View.VISIBLE && drawer.getTranslationX() > -drawer.getWidth() / 2f; }
    boolean detailOpen() { return detail.getVisibility() == View.VISIBLE; }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int k = e.getKeyCode();
        if (k == KeyEvent.KEYCODE_MENU) {
            if (e.getAction() == KeyEvent.ACTION_UP && !detailOpen()) { if (drawerOpen()) closeDrawer(true); else openDrawer(); }
            return true;
        }
        if (e.getAction() == KeyEvent.ACTION_DOWN && detailOpen()) {
            View f = getCurrentFocus();
            if (f instanceof Spin && k == KeyEvent.KEYCODE_DPAD_LEFT) { ((Spin) f).bump(-1); return true; }
            if (f instanceof Spin && k == KeyEvent.KEYCODE_DPAD_RIGHT) { ((Spin) f).bump(1); return true; }
        }
        if (e.getAction() == KeyEvent.ACTION_DOWN && !detailOpen()) {
            View cur = getCurrentFocus();
            if (!drawerOpen() && k == KeyEvent.KEYCODE_DPAD_RIGHT && cur instanceof Tile && cur.getParent() instanceof LinearLayout
                    && ((LinearLayout) cur.getParent()).indexOfChild(cur) == ((LinearLayout) cur.getParent()).getChildCount() - 1) return true;
            if (drawerOpen()) {
                if (k == KeyEvent.KEYCODE_DPAD_RIGHT) { closeDrawer(true); return true; }
            } else if (k == KeyEvent.KEYCODE_DPAD_LEFT) {
                View f = getCurrentFocus();
                if (f instanceof Tile && f.getParent() instanceof LinearLayout
                        && ((LinearLayout) f.getParent()).indexOfChild(f) == 0) { openDrawer(); return true; }
                if (f != null && String.valueOf(f.getTag()).startsWith("chip:") && String.valueOf(f.getTag()).endsWith(":0")) { openDrawer(); return true; }
            }
        }
        return super.dispatchKeyEvent(e);
    }

    @Override
    public void onBackPressed() {
        if (detailOpen()) closeDetail();
        else if (drawerOpen()) closeDrawer(true);
        else if ("all".equals(view)) { returnRow = allTitle; setView(allFrom); }
        else if (firstTile != null && (scroll.getScrollY() > 0 || getCurrentFocus() != firstTile) && getCurrentFocus() instanceof Tile) toTop();
        else if (!"home".equals(view)) setView("home");
        // else: already at the top of the home screen, so Back does nothing
    }

    // ------------------------------------------------------------------ drawer
    void buildDrawer() {
        drawer = new LinearLayout(this);
        drawer.setOrientation(LinearLayout.VERTICAL);
        drawer.setBackgroundColor(PANEL);
        drawer.setPadding(0, px(40), 0, 0);
        TextView brand = text("What's On", 38, TEXT, true);
        brand.setPadding(px(36), 0, 0, px(26));
        drawer.addView(brand);
        for (final String[] m : MENU) {
            final TextView t = text(m[1], 28, MUTED, false);
            t.setTag(m[0]);
            t.setPadding(px(36), px(20), px(20), px(20));
            t.setFocusable(true);
            t.setClickable(true);
            t.setOnFocusChangeListener(new View.OnFocusChangeListener() {
                @Override public void onFocusChange(View v, boolean f) { styleMenu(); }
            });
            t.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (m[0].equals(view) && "home".equals(m[0])) { closeDrawer(false); load(); } else setView(m[0]);
                }
            });
            drawer.addView(t, new LinearLayout.LayoutParams(-1, -2));
            menuItems.add(t);
        }
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(px(360), -1);
        drawer.setVisibility(View.GONE);
        drawer.setTranslationX(-px(380));
        root.addView(drawer, lp);
    }

    void styleMenu() {
        for (TextView t : menuItems) {
            boolean cur = t.getTag().equals(view);
            if (t.hasFocus()) { t.setBackgroundColor(0xFF1D2230); t.setTextColor(ACCENT); }
            else { t.setBackgroundColor(0); t.setTextColor(cur ? TEXT : MUTED); }
            t.setTypeface(null, cur ? Typeface.BOLD : Typeface.NORMAL);
        }
    }

    void openDrawer() {
        View f = getCurrentFocus();
        if (f instanceof Tile) lastFocus = f;
        content.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        drawer.setVisibility(View.VISIBLE);
        scrim.setVisibility(View.VISIBLE);
        scrim.setAlpha(0f);
        scrim.animate().alpha(1f).setDuration(180);
        drawer.animate().translationX(0).setDuration(200);
        for (TextView t : menuItems) if (t.getTag().equals("all".equals(view) ? allFrom : view)) { t.requestFocus(); break; }
        styleMenu();
    }

    void closeDrawer(boolean refocus) {
        content.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        scrim.animate().alpha(0f).setDuration(160).withEndAction(new Runnable() {
            @Override public void run() { if (!drawerOpen()) scrim.setVisibility(View.GONE); }
        });
        drawer.animate().translationX(-px(380)).setDuration(180).withEndAction(new Runnable() {
            @Override public void run() { if (!drawerOpen()) drawer.setVisibility(View.GONE); }
        });
        if (refocus) {
            View t = (lastFocus != null && lastFocus.isAttachedToWindow()) ? lastFocus : firstTile;
            if (t != null) t.requestFocus();
        }
    }

    void toTop() {
        rewind(scroll);
        activate(0);
        lastFocus = firstTile;
        firstTile.requestFocus();
        scroll.post(new Runnable() { @Override public void run() { scroll.scrollTo(0, 0); } });
    }

    void rewind(ViewGroup g) {
        for (int i = 0; i < g.getChildCount(); i++) {
            View c = g.getChildAt(i);
            if (c instanceof android.widget.HorizontalScrollView) c.scrollTo(0, 0);
            else if (c instanceof ViewGroup) rewind((ViewGroup) c);
        }
    }

    void setView(String v) {
        view = v;
        closeDrawer(false);
        buildContent();
        styleMenu();
    }

    // ------------------------------------------------------------------ data
    void load() {
        if (data == null) {
            String cached = readCache();
            if (cached != null) {
                try { data = new JSONObject(cached); lastRaw = cached; readHidden(); buildContent(); } catch (Exception ignored) { }
            }
            if (data == null) showStatus("Loading…", false);
        }
        final String payload = "{\"history\":" + hist.toString() + "}";
        new Thread(new Runnable() {
            @Override public void run() {
                String body = null, err = null;
                try {
                    HttpURLConnection c = (HttpURLConnection) new URL(BASE_URL + "/api/home").openConnection();
                    c.setConnectTimeout(8000);
                    c.setReadTimeout(120000);
                    c.setRequestMethod("POST");
                    c.setDoOutput(true);
                    c.setRequestProperty("Content-Type", "application/json");
                    c.getOutputStream().write(payload.getBytes("UTF-8"));
                    int code = c.getResponseCode();
                    InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    in.close();
                    if (code >= 400) err = "Server returned " + code; else body = out.toString("UTF-8");
                } catch (Exception ex) {
                    err = "Cannot reach " + BASE_URL;
                }
                final String fb = body, fe = err;
                ui.post(new Runnable() {
                    @Override public void run() {
                        if (fb != null) {
                            try {
                                JSONObject j = new JSONObject(fb);
                                loadedAt = System.currentTimeMillis();
                                if (mergeFeed(j.optJSONArray("feed"))) { load(); return; }   // rebuild rows from the updated history
                                if (!fb.equals(lastRaw)) { lastRaw = fb; data = j; readHidden(); writeCache(fb); buildContent(); }
                            } catch (Exception ex) { if (data == null) showStatus("Bad data from server. Press OK to retry.", true); }
                        } else if (data == null) showStatus(fe + ". Press OK to retry.", true);
                    }
                });
            }
        }).start();
    }

    /** History sent to the server by an outside source. An entry replaces ours only when it is newer (TV marks stay put). */
    boolean mergeFeed(JSONArray feed) {
        if (feed == null) return false;
        boolean changed = false;
        for (int i = 0; i < feed.length(); i++) {
            JSONObject f = feed.optJSONObject(i);
            if (f == null || !f.has("id") || !f.has("type")) continue;
            JSONObject mine = null;
            for (int j = 0; j < hist.length(); j++) {
                JSONObject x = hist.optJSONObject(j);
                if (x != null && x.optInt("id") == f.optInt("id") && x.optString("type").equals(f.optString("type"))) { mine = x; break; }
            }
            if (mine != null) {
                long mt = mine.optLong("ts"), ft = f.optLong("ts");
                boolean furtherOn = ft == mt && (f.optInt("season") > mine.optInt("season")
                        || (f.optInt("season") == mine.optInt("season") && f.optInt("episode") > mine.optInt("episode")));
                if (mt > ft || (mt == ft && !furtherOn)) continue;   // ours is newer (or the same and not behind): keep it
            }
            try {
                JSONObject e = new JSONObject();
                e.put("id", f.optInt("id")); e.put("type", f.optString("type")); e.put("title", f.optString("title"));
                e.put("season", f.optInt("season")); e.put("episode", f.optInt("episode")); e.put("ts", f.optLong("ts"));
                // the feed does not always know the episode (Prime lists seasons only): keep ours within the same season
                if (mine != null && f.optInt("episode") == 0 && "tv".equals(f.optString("type")) && mine.optInt("season") == f.optInt("season")) e.put("episode", mine.optInt("episode"));
                if (mine != null) removeHist(mine);
                hist.put(e);
                changed = true;
            } catch (Exception ignored) { }
        }
        if (changed) saveHist();
        return changed;
    }

    File cacheFile() { return new File(getFilesDir(), "home.json"); }

    String readCache() {
        try {
            // TMDB's terms: nothing cached longer than six months
            if (System.currentTimeMillis() - cacheFile().lastModified() > 150L * 86400000L) return null;
            FileInputStream in = new FileInputStream(cacheFile());
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            in.close();
            return out.toString("UTF-8");
        } catch (Exception e) { return null; }
    }

    void writeCache(String s) {
        try { FileOutputStream o = new FileOutputStream(cacheFile()); o.write(s.getBytes("UTF-8")); o.close(); } catch (Exception ignored) { }
    }

    // ------------------------------------------------------------------ UI building
    TextView text(String s, float sizePx, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX, px(sizePx));
        t.setTextColor(color);
        if (bold) t.setTypeface(null, Typeface.BOLD);
        return t;
    }

    GradientDrawable rr(int color, float radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(px(radius));
        return g;
    }

    void header() {
        if (previewOn()) return;
        LinearLayout h = new LinearLayout(this);
        h.setOrientation(LinearLayout.HORIZONTAL);
        h.setGravity(Gravity.BOTTOM);
        h.setPadding(px(SIDE), px(46), px(SIDE), px(6));
        h.addView(text("What's On", 44, TEXT, true));
        View sp = new View(this);
        h.addView(sp, new LinearLayout.LayoutParams(0, 1, 1f));
        if (!"home".equals(view)) {
            String name = "";
            for (String[] m : MENU) if (m[0].equals(view)) name = m[1];
            TextView vn = text(name, 28, ACCENT, true);
            vn.setPadding(0, 0, 0, px(6));
            h.addView(vn);
        }
        content.addView(h);
    }

    void showStatus(String msg, boolean retry) {
        content.removeAllViews();
        sections.clear();
        firstTile = null;
        header();
        TextView t = text(msg, 30, retry ? TEXT : MUTED, false);
        t.setPadding(px(SIDE), px(50), px(SIDE), px(50));
        if (retry) {
            t.setFocusable(true);
            t.setClickable(true);
            t.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { load(); } });
            t.setOnFocusChangeListener(new View.OnFocusChangeListener() {
                @Override public void onFocusChange(View v, boolean f) { v.setBackgroundColor(f ? 0xFF1D2230 : 0); }
            });
        }
        content.addView(t);
        if (retry) t.requestFocus();
    }

    void buildContent() {
        content.removeAllViews();
        sections.clear();
        firstTile = null;
        showPreviewArea();
        header();
        String today = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date());
        boolean any = false;
        if ("apps".equals(view) || "gaming".equals(view)) {
            List<AppInfo> apps = installedApps();
            if ("gaming".equals(view)) {
                List<AppInfo> g = new ArrayList<AppInfo>();
                for (String p : GAMING) for (AppInfo a : apps) if (a.pkg.equals(p)) g.add(a);
                apps = g;
            }
            if (!apps.isEmpty()) { any = true; addAppRows("apps".equals(view) ? "Apps" : "Gaming", apps); }
        } else if ("search".equals(view)) {
            buildSearch(today);
            any = true;
        } else if ("find".equals(view)) {
            buildFind(today);
            any = true;
        } else if ("plex".equals(view)) {
            // Kometa's collections from the Plex library, one row each
            JSONObject px = data == null ? null : data.optJSONObject("plex");
            JSONArray prows = px == null ? null : px.optJSONArray("rows");
            for (int r = 0; prows != null && r < prows.length(); r++) {
                JSONObject row = prows.optJSONObject(r);
                JSONArray items = row.optJSONArray("items");
                List<JSONObject> list = new ArrayList<JSONObject>();
                for (int i = 0; items != null && i < items.length(); i++) { JSONObject it = items.optJSONObject(i); if (it != null) list.add(it); }
                if (list.isEmpty()) continue;
                any = true;
                addPosterRow(row.optString("title"), row.optString("note", ""), list, today);
            }
        } else if ("youtube".equals(view)) {
            // YouTube has its own rows (videos, not films and series), kept out of every other view
            JSONObject yt = data == null ? null : data.optJSONObject("youtube");
            JSONArray yrows = yt == null ? null : yt.optJSONArray("rows");
            for (int r = 0; yrows != null && r < yrows.length(); r++) {
                JSONObject row = yrows.optJSONObject(r);
                JSONArray items = row.optJSONArray("items");
                if (items == null || items.length() == 0) continue;
                any = true;
                addVideoRow(row.optString("title"), row.optString("note", ""), items);
            }
        } else if ("services".equals(view) || ("all".equals(view) && "services".equals(allFrom))) {
            // each saved list and each service's trending titles, on their own
            JSONObject bx = data == null ? null : data.optJSONObject("browse");
            JSONArray brows = bx == null ? null : bx.optJSONArray("rows");
            for (int r = 0; brows != null && r < brows.length(); r++) {
                JSONObject row = brows.optJSONObject(r);
                JSONArray items = row.optJSONArray("items");
                String title = row.optString("title");
                if ("all".equals(view) && !title.equals(allTitle)) continue;
                List<JSONObject> list = new ArrayList<JSONObject>();
                for (int i = 0; items != null && i < items.length(); i++) { JSONObject it = items.optJSONObject(i); if (it != null && !(row.optString("id").startsWith("trending-") && hidden.contains(key(it)))) list.add(it); }
                if (list.isEmpty()) continue;
                any = true;
                addRow(title, row.optString("note", ""), list, today);
            }
        } else if (data != null) {
            boolean all = "all".equals(view);
            String from = all ? allFrom : view;
            String want = "movies".equals(from) ? "movie" : "tv".equals(from) ? "tv" : null;
            JSONArray rows = data.optJSONArray("rows");
            for (int r = 0; rows != null && r < rows.length(); r++) {
                JSONObject row = rows.optJSONObject(r);
                String title = row.optString("title");
                if (all && !title.equals(allTitle)) continue;
                JSONArray items = row.optJSONArray("items");
                List<JSONObject> list = new ArrayList<JSONObject>();
                for (int i = 0; items != null && i < items.length(); i++) {
                    JSONObject it = items.optJSONObject(i);
                    if (hidden.contains(key(it)) && !isOwnRow(row.optString("id"))) continue;
                    if (want == null || want.equals(it.optString("type"))) list.add(it);
                }
                if (list.isEmpty()) continue;
                any = true;
                LinearLayout strip = addRow(title, row.optString("note", ""), list, today);
                if (!all && "mylist".equals(row.optString("id")) && strip != null)
                    {
                    LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(px(POSTER_W), -1);
                    pl.rightMargin = px(20);
                    strip.addView(pickTile(list, sections.get(sections.size() - 1), "from your list"), 0, pl);
                }
            }
        }
        if (!any) {
            TextView t = text("Nothing to show here yet.", 30, MUTED, false);
            t.setPadding(px(SIDE), px(50), px(SIDE), px(50));
            content.addView(t);
        }
        TextView foot = text("Movie and TV data from TMDB. Streaming availability data provided by JustWatch via TMDB. "
                + "This product uses TMDB and the TMDB APIs but is not endorsed, certified, or otherwise approved by TMDB. "
                + "Episode data also from TheTVDB (thetvdb.com). Ratings data via MDBList (mdblist.com).", 16, MUTED, false);
        foot.setPadding(px(SIDE), px(10), px(SIDE), px(previewOn() ? 300 : 60));   // room to bring the last row to the top
        ImageView logo = new ImageView(this);   // TMDB's own logo, unaltered, as its terms ask
        logo.setImageResource(getResources().getIdentifier("tmdb_logo", "drawable", getPackageName()));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(px(185), px(24));
        lp.leftMargin = px(SIDE);
        lp.topMargin = px(10);
        content.addView(logo, lp);
        content.addView(foot);
        scroll.scrollTo(0, 0);
        if (!sections.isEmpty()) activate(0);
        if (firstTile != null) { lastFocus = firstTile; firstTile.requestFocus(); }
        if ("find".equals(view)) {
            View chip = content.findViewWithTag(chipFocus);
            if (chip != null) chip.requestFocus();
        }
        if (returnTile != null && !"all".equals(view)) {   // back from "See all": return to where you were
            final View t = returnTile;
            lastFocus = t;
            returnTile = null;
            returnRow = null;
            t.post(new Runnable() { @Override public void run() { t.requestFocus(); } });
        }
    }

    /** A home or Services row: ten posters then "See all"; on the "See all" page, the whole row seven to a line. */
    LinearLayout addRow(String title, String note, List<JSONObject> list, String today) {
        if ("all".equals(view)) {
            for (int i = 0; i < list.size(); i += 7)
                addPosterRow(i == 0 ? title : "", i == 0 ? list.size() + " titles. Press Back to return." : "", list.subList(i, Math.min(i + 7, list.size())), today);
        } else if (list.size() > PER_ROW + 1) {
            LinearLayout strip = addPosterRow(title, note, list.subList(0, PER_ROW), today);
            Tile more = seeAllTile(title, list.size(), sections.get(sections.size() - 1));
            strip.addView(more, new LinearLayout.LayoutParams(px(POSTER_W), -1));
            if (title.equals(returnRow)) returnTile = more;
            return strip;
        } else return addPosterRow(title, note, list, today);
        return null;
    }

    // ---- preview panel: what the highlighted poster is about, without pressing OK
    boolean previewOn() { return "find".equals(view) || "home".equals(view) || "movies".equals(view) || "tv".equals(view) || "services".equals(view) || "plex".equals(view) || "all".equals(view); }

    void buildPreview() {
        preview = new LinearLayout(this);
        preview.setOrientation(LinearLayout.VERTICAL);
        preview.setPadding(px(SIDE), px(36), px(SIDE), 0);
        LinearLayout top = new LinearLayout(this);
        pvTitle = text("", 40, TEXT, true);
        pvTitle.setSingleLine(true);
        pvTitle.setEllipsize(TextUtils.TruncateAt.END);
        top.addView(pvTitle, new LinearLayout.LayoutParams(0, -2, 1f));
        pvView = text("", 26, ACCENT, true);
        pvView.setPadding(px(30), px(8), 0, 0);
        top.addView(pvView);
        preview.addView(top);
        pvMeta = text("", 24, MUTED, false);
        pvMeta.setSingleLine(true);
        preview.addView(pvMeta);
        pvScores = text("", 24, ACCENT, true);
        pvScores.setSingleLine(true);
        pvScores.setPadding(0, px(4), 0, px(4));
        preview.addView(pvScores);
        pvText = text("", 24, TEXT, false);
        pvText.setMaxLines(2);
        pvText.setEllipsize(TextUtils.TruncateAt.END);
        preview.addView(pvText, new LinearLayout.LayoutParams(px(1400), -2));
        preview.setVisibility(View.GONE);
        root.addView(preview, new FrameLayout.LayoutParams(-1, px(PREVIEW_H), Gravity.TOP));
    }

    /** Shows or hides the panel for the current page and gives the rows the space underneath. */
    void showPreviewArea() {
        boolean on = previewOn();
        preview.setVisibility(on ? View.VISIBLE : View.GONE);
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) scroll.getLayoutParams();
        lp.topMargin = on ? px(PREVIEW_H) : 0;
        scroll.setLayoutParams(lp);
        scroll.setFadingEdgeLength(px(on ? 16 : 70));
        String name = "What\'s On";
        for (String[] m : MENU) if (m[0].equals("all".equals(view) ? allFrom : view) && !"home".equals(m[0])) name = m[1];
        pvView.setText(name);
        pvTitle.setText("");
        pvMeta.setText("");
        pvScores.setText("");
        pvText.setText("");
    }

    void onTileFocus(final Tile t) {
        final JSONObject it = t.item;
        if (it == null) {
            pvTitle.setText(t.label == null ? "" : t.label);
            pvMeta.setText("");
            pvScores.setText("");
            pvText.setText(t.sublabel == null ? "" : t.sublabel);
        } else {
            pvTitle.setText(it.optString("title"));
            StringBuilder where = new StringBuilder();
            JSONArray sv = it.optJSONArray("services");
            for (int i = 0; sv != null && i < sv.length(); i++)
                for (String[] sd : SERVICES) if (sd[0].equals(sv.optString(i))) where.append(where.length() > 0 ? ", " : "").append(sd[1]);
            pvMeta.setText(("tv".equals(it.optString("type")) ? "Series" : "Movie")
                    + (it.optString("year", "").isEmpty() ? "" : "  ·  " + it.optString("year"))
                    + (it.optString("cert", "").isEmpty() ? "" : "  ·  " + it.optString("cert"))
                    + (where.length() > 0 ? "  ·  On " + where : ""));
            pvScores.setText(scoreLine(it.optJSONObject("scores")));
            String why = it.optString("why", "");
            pvText.setMaxLines(why.isEmpty() ? 2 : 3);
            if (why.isEmpty()) pvText.setText(it.optString("overview", ""));
            else {
                android.text.SpannableString sp = new android.text.SpannableString(why + "\n" + it.optString("overview", ""));
                sp.setSpan(new android.text.style.ForegroundColorSpan(ACCENT), 0, why.length(), 0);
                pvText.setText(sp);
            }
        }
        // bring the focused row (heading and all) to the top of the rows area
        scroll.post(new Runnable() {
            @Override public void run() {
                View row = t;
                while (row.getParent() instanceof View && row.getParent() != content) row = (View) row.getParent();
                if (row.getParent() == content && t.hasFocus()) scroll.smoothScrollTo(0, row.getTop());
            }
        });
    }

    static String scoreLine(JSONObject sc) {
        StringBuilder sb = new StringBuilder();
        if (sc == null) return "";
        if (sc.has("imdb")) sb.append("IMDb ").append(String.format(Locale.US, "%.1f", sc.optDouble("imdb")));
        if (sc.has("rt")) sb.append(sb.length() > 0 ? "   ·   " : "").append("Rotten Tomatoes ").append(sc.optString("rt"));
        if (sc.has("mc")) sb.append(sb.length() > 0 ? "   ·   " : "").append("Metacritic ").append(sc.optString("mc"));
        return sb.toString();
    }

    // ---- Find: narrow everything on your services by type, genre and length
    void buildFind(String today) {
        for (int g = 0; g < CHIPS.length; g++) {
            LinearLayout sec = rowContainer("", "");
            LinearLayout strip = newStrip(sec, true);
            strip.setPadding(px(SIDE), px(g == 0 ? 18 : 6), px(SIDE), px(6));
            TextView label = text(CHIP_LABELS[g], 24, MUTED, false);
            label.setGravity(Gravity.CENTER_VERTICAL);
            strip.addView(label, new LinearLayout.LayoutParams(px(120), -1));
            for (int c = 0; c < CHIPS[g].length; c++) strip.addView(chip(g, c));
        }
        List<JSONObject> list = findMatches();
        TextView count = text(list.isEmpty() ? "Nothing matches. Try fewer filters." : list.size() + " matches, best rated first", 24, MUTED, false);
        count.setPadding(px(SIDE), px(14), px(SIDE), 0);
        content.addView(count);
        if (list.isEmpty()) return;
        int shown = Math.min(list.size(), 41);
        for (int at = 0; at < shown; ) {
            boolean first = at == 0;
            int n = Math.min(first ? 6 : 7, shown - at);
            LinearLayout strip = addPosterRow("", "", list.subList(at, at + n), today);
            if (first) {
                LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(px(POSTER_W), -1);
                pl.rightMargin = px(20);
                strip.addView(pickTile(list, sections.get(sections.size() - 1), "from these matches"), 0, pl);
            }
            at += n;
        }
    }

    TextView chip(final int group, final int index) {
        final TextView b = text(CHIPS[group][index], 24, filter[group] == index ? ACCENT : TEXT, filter[group] == index);
        b.setPadding(px(24), px(10), px(24), px(10));
        b.setBackground(rr(BTN, 30));
        b.setFocusable(true);
        b.setClickable(true);
        b.setTag("chip:" + group + ":" + index);
        b.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override public void onFocusChange(View v, boolean f) {
                b.setBackground(rr(f ? ACCENT : BTN, 30));
                b.setTextColor(f ? 0xFF0B0D12 : filter[group] == index ? ACCENT : TEXT);
                if (!f) return;
                chipFocus = "chip:" + group + ":" + index;
                pvTitle.setText("Find something");
                pvMeta.setText("");
                pvScores.setText("");
                pvText.setText("Choose a type, genre and length, then pick from what's left.");
                scroll.post(new Runnable() { @Override public void run() { scroll.smoothScrollTo(0, 0); } });
            }
        });
        b.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                filter[group] = index;
                chipFocus = "chip:" + group + ":" + index;
                buildContent();
            }
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.rightMargin = px(14);
        b.setLayoutParams(lp);
        return b;
    }

    /** Unwatched titles on your services, from every suggestion and saved list, that pass the filters. */
    List<JSONObject> findMatches() {
        java.util.LinkedHashMap<String, JSONObject> pool = new java.util.LinkedHashMap<String, JSONObject>();
        JSONObject bx = data == null ? null : data.optJSONObject("browse");
        JSONArray[] groups = { data == null ? null : data.optJSONArray("rows"), bx == null ? null : bx.optJSONArray("rows") };
        for (JSONArray rows : groups) for (int r = 0; rows != null && r < rows.length(); r++) {
            JSONObject row = rows.optJSONObject(r);
            String id = row.optString("id");
            if (isOwnRow(id) && !"mylist".equals(id)) continue;
            JSONArray items = row.optJSONArray("items");
            for (int i = 0; items != null && i < items.length(); i++) {
                JSONObject it = items.optJSONObject(i);
                if (it == null || hidden.contains(key(it)) || findHist(it) != null) continue;
                JSONArray sv = it.optJSONArray("services");
                if (sv == null || sv.length() == 0 || !passes(it)) continue;
                pool.put(key(it), it);
            }
        }
        List<JSONObject> out = new ArrayList<JSONObject>(pool.values());
        java.util.Collections.sort(out, new java.util.Comparator<JSONObject>() {
            @Override public int compare(JSONObject a, JSONObject b) { return Double.compare(imdb(b), imdb(a)); }
        });
        return out;
    }

    static double imdb(JSONObject it) {
        JSONObject sc = it.optJSONObject("scores");
        return sc == null ? 0 : sc.optDouble("imdb", 0);
    }

    boolean passes(JSONObject it) {
        if (filter[0] == 1 && !"movie".equals(it.optString("type"))) return false;
        if (filter[0] == 2 && !"tv".equals(it.optString("type"))) return false;
        if (filter[1] > 0) {
            String want = CHIPS[1][filter[1]];
            JSONArray g = it.optJSONArray("genres");
            boolean has = false;
            for (int i = 0; g != null && i < g.length(); i++) {
                String n = g.optString(i);   // films and series use slightly different genre names
                if ("Sci-Fi".equals(want) ? n.startsWith("Sci") : n.startsWith(want)) has = true;
            }
            if (!has) return false;
        }
        if (filter[2] > 0) {
            int limit = filter[2] == 1 ? 45 : filter[2] == 2 ? 100 : 120, run = it.optInt("runtime", 0);
            if (run <= 0 || run >= limit) return false;
        }
        return true;
    }

    /** Asks the server for the trailer and plays it in YouTube. */
    void playTrailer(final JSONObject it) {
        Toast.makeText(this, "Looking for the trailer…", Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override public void run() {
                String key = null;
                boolean reached = false;
                try {
                    HttpURLConnection c = (HttpURLConnection) new URL(BASE_URL + "/api/trailer?type=" + it.optString("type") + "&id=" + it.optInt("id")).openConnection();
                    c.setConnectTimeout(8000);
                    c.setReadTimeout(15000);
                    InputStream in = c.getInputStream();
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    byte[] buf = new byte[4096];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    in.close();
                    JSONObject j = new JSONObject(out.toString("UTF-8"));
                    reached = true;
                    if (!j.isNull("key")) key = j.optString("key");
                } catch (Exception ignored) { }
                final String k = key;
                final boolean ok = reached;
                ui.post(new Runnable() {
                    @Override public void run() {
                        if (k != null && k.matches("[A-Za-z0-9_-]{6,20}")) launch("com.google.android.youtube.tv", "https://www.youtube.com/watch?v=" + k);
                        else Toast.makeText(MainActivity.this, ok ? "No trailer found for this one." : "Couldn't reach the server.", Toast.LENGTH_LONG).show();
                    }
                });
            }
        }).start();
    }

    // ---- "Pick for me": one title from your saved list, with another if you don't fancy it
    Tile pickTile(final List<JSONObject> list, Section s, String from) {
        Tile t = new Tile(this);
        t.sec = s;
        t.setGravity(Gravity.CENTER);
        TextView a = text("Pick for me", 30, ACCENT, true);
        a.setGravity(Gravity.CENTER);
        TextView n = text(from, 22, MUTED, false);
        n.setGravity(Gravity.CENTER);
        t.addView(a);
        t.addView(n);
        t.label = "Pick for me";
        t.sublabel = "Can't decide? Press OK and one title " + from + " is chosen for you.";
        t.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                List<JSONObject> pool = new ArrayList<JSONObject>();
                for (JSONObject it : list) if (it.optJSONArray("services") != null && it.optJSONArray("services").length() > 0) pool.add(it);
                if (pool.isEmpty()) return;
                java.util.Collections.shuffle(pool);
                View back = getCurrentFocus();
                pickPool = pool;
                pickAt = 0;
                showDetail(pool.get(0));
                lastFocus = back;
            }
        });
        return t;
    }

    void pickNext() {
        View back = lastFocus;
        pickAt = (pickAt + 1) % pickPool.size();
        showDetail(pickPool.get(pickAt));
        lastFocus = back;
        View again = detail.findViewWithTag("again");
        if (again != null) again.requestFocus();
    }

    static String key(JSONObject it) { return it.optString("type") + it.optInt("id"); }

    static boolean isOwnRow(String id) { return "newseason".equals(id) || "upnext".equals(id) || "episodes".equals(id) || "watched".equals(id) || "mylist".equals(id); }

    void readHidden() {
        hidden.clear();
        JSONArray a = data == null ? null : data.optJSONArray("hidden");
        for (int i = 0; a != null && i < a.length(); i++) hidden.add(a.optString(i));
    }

    boolean inMyList(JSONObject it) {
        JSONArray rows = data == null ? null : data.optJSONArray("rows");
        for (int r = 0; rows != null && r < rows.length(); r++) {
            JSONObject row = rows.optJSONObject(r);
            if (!"mylist".equals(row.optString("id"))) continue;
            JSONArray items = row.optJSONArray("items");
            for (int i = 0; items != null && i < items.length(); i++) if (key(items.optJSONObject(i)).equals(key(it))) return true;
        }
        return false;
    }

    /** "Not interested" (or its undo): take the title off the screen now and tell the server. */
    void setNotInterested(final JSONObject it, final boolean hide) {
        final String k = key(it);
        if (hide) {
            hidden.add(k);
            View next = removeTiles(content, k, getCurrentFocus() != null ? getCurrentFocus() : lastFocus);
            if (next != null) { lastFocus = next; next.requestFocus(); }
        } else hidden.remove(k);
        Toast.makeText(this, hide ? "Won't suggest it again. Find it in Search to undo." : "It can be suggested again.", Toast.LENGTH_LONG).show();
        new Thread(new Runnable() {
            @Override public void run() {
                boolean ok = false;
                try {
                    JSONObject b = new JSONObject();
                    b.put("id", it.optInt("id")); b.put("type", it.optString("type")); b.put("title", it.optString("title")); b.put("undo", !hide);
                    HttpURLConnection c = (HttpURLConnection) new URL(BASE_URL + "/api/hide").openConnection();
                    c.setConnectTimeout(8000);
                    c.setReadTimeout(15000);
                    c.setRequestMethod("POST");
                    c.setDoOutput(true);
                    c.setRequestProperty("Content-Type", "application/json");
                    c.getOutputStream().write(b.toString().getBytes("UTF-8"));
                    ok = c.getResponseCode() == 200;
                } catch (Exception ignored) { }
                if (!ok) ui.post(new Runnable() { @Override public void run() { Toast.makeText(MainActivity.this, "That was not saved: the server could not be reached.", Toast.LENGTH_LONG).show(); } });
            }
        }).start();
    }

    /** Removes the title's tiles from suggestion rows. Returns the tile to focus if the focused one went. */
    View removeTiles(ViewGroup g, String k, View focused) {
        View next = null;
        for (int i = g.getChildCount() - 1; i >= 0; i--) {
            View c = g.getChildAt(i);
            if (c instanceof Tile) {
                if (!k.equals(c.getTag())) continue;
                g.removeViewAt(i);
                if (c == focused && g.getChildCount() > 0) next = g.getChildAt(Math.min(i, g.getChildCount() - 1));
            } else if (c instanceof ViewGroup) {
                View n = removeTiles((ViewGroup) c, k, focused);
                if (n != null) next = n;
            }
        }
        return next;
    }

    Tile seeAllTile(final String title, int count, Section s) {
        Tile t = new Tile(this);
        t.sec = s;
        t.setGravity(Gravity.CENTER);
        TextView a = text("See all", 30, TEXT, true);
        a.setGravity(Gravity.CENTER);
        TextView n = text(count + " titles", 22, MUTED, false);
        n.setGravity(Gravity.CENTER);
        t.addView(a);
        t.addView(n);
        t.label = title;
        t.sublabel = "Press OK to see all " + count + " titles.";
        t.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { allTitle = title; allFrom = view; setView("all"); }
        });
        return t;
    }

    LinearLayout rowContainer(String title, String note) {
        LinearLayout sec = new LinearLayout(this);
        sec.setOrientation(LinearLayout.VERTICAL);
        sec.setClipChildren(false);
        if (title.length() > 0) {
            TextView h = text(title, 34, TEXT, true);
            h.setPadding(px(SIDE), px(18), px(SIDE), 0);
            sec.addView(h);
        }
        if (note != null && note.length() > 0) {
            TextView n = text(note, 24, MUTED, false);
            n.setPadding(px(SIDE), px(2), px(SIDE), 0);
            sec.addView(n);
        }
        content.addView(sec, new LinearLayout.LayoutParams(-1, -2));
        return sec;
    }

    LinearLayout newStrip(LinearLayout sec, boolean scrolling) {
        LinearLayout strip = new LinearLayout(this);
        strip.setOrientation(LinearLayout.HORIZONTAL);
        strip.setClipChildren(false);
        strip.setClipToPadding(false);
        strip.setPadding(px(SIDE), px(34), px(SIDE), px(34));
        if (scrolling) {
            HorizontalScrollView hs = new HorizontalScrollView(this);
            hs.setHorizontalScrollBarEnabled(false);
            hs.setOverScrollMode(View.OVER_SCROLL_NEVER);
            hs.setClipChildren(false);
            hs.setClipToPadding(false);
            hs.setHorizontalFadingEdgeEnabled(true);
            hs.setFadingEdgeLength(px(90));
            hs.addView(strip, new ViewGroup.LayoutParams(-2, -2));
            sec.addView(hs, new LinearLayout.LayoutParams(-1, -2));
        } else {
            sec.addView(strip, new LinearLayout.LayoutParams(-1, -2));
        }
        return strip;
    }

    LinearLayout addPosterRow(String title, String note, List<JSONObject> items, String today) {
        LinearLayout sec = rowContainer(title, note);
        LinearLayout strip = newStrip(sec, true);
        Section s = new Section();
        s.index = sections.size();
        sections.add(s);
        for (final JSONObject it : items) {
            Tile t = posterTile(it, s, today);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(px(POSTER_W), -2);
            lp.rightMargin = px(20);
            strip.addView(t, lp);
            if (firstTile == null) firstTile = t;
        }
        return strip;
    }

    // ---- search: type a title; the server says whether it is included in your services, free, or only for rent/buy
    void buildSearch(String today) {
        if (searchBox == null) {
            searchBox = new android.widget.EditText(this);
            searchBox.setSingleLine(true);
            searchBox.setHint("Search films and TV shows (press OK to type)");
            searchBox.setHintTextColor(MUTED);
            searchBox.setTextColor(TEXT);
            searchBox.setTextSize(TypedValue.COMPLEX_UNIT_PX, px(30));
            searchBox.setPadding(px(24), px(14), px(24), px(14));
            searchBox.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
            searchBox.setInputType(android.text.InputType.TYPE_CLASS_TEXT);
            searchBox.setBackground(rr(CARD, 14));
            searchBox.setOnEditorActionListener(new TextView.OnEditorActionListener() {
                @Override public boolean onEditorAction(TextView v, int actionId, KeyEvent ev) {
                    doSearch(String.valueOf(v.getText()));
                    return true;
                }
            });
        }
        if (searchBox.getParent() instanceof ViewGroup) ((ViewGroup) searchBox.getParent()).removeView(searchBox);
        LinearLayout wrap = new LinearLayout(this);
        wrap.setPadding(px(SIDE), px(18), px(SIDE), px(8));
        wrap.addView(searchBox, new LinearLayout.LayoutParams(px(1100), -2));
        content.addView(wrap, new LinearLayout.LayoutParams(-1, -2));
        TextView note = text(searchMsg.isEmpty() ? "Shows where you can watch it for no extra cost: your subscriptions and Plex first, then free services. "
                + "Rent or buy options appear only when none of those have it." : searchMsg, 20, MUTED, false);
        note.setPadding(px(SIDE), px(2), px(SIDE), px(6));
        content.addView(note);
        JSONArray rows = searchResult == null ? null : searchResult.optJSONArray("rows");
        for (int r = 0; rows != null && r < rows.length(); r++) {
            JSONObject row = rows.optJSONObject(r);
            JSONArray items = row.optJSONArray("items");
            List<JSONObject> list = new ArrayList<JSONObject>();
            for (int i = 0; items != null && i < items.length(); i++) { JSONObject it = items.optJSONObject(i); if (it != null) list.add(it); }
            if (!list.isEmpty()) addPosterRow(row.optString("title"), row.optString("note", ""), list, today);
        }
        if (searchBox.getText().length() == 0 && firstTile == null) searchBox.requestFocus();
    }

    void doSearch(final String q) {
        final String query = q == null ? "" : q.trim();
        if (query.length() < 2) return;
        searchMsg = "Searching for “" + query + "”…";
        searchResult = null;
        buildContent();
        new Thread(new Runnable() {
            @Override public void run() {
                JSONObject res = null;
                try {
                    HttpURLConnection c = (HttpURLConnection) new URL(BASE_URL + "/api/search?q=" + Uri.encode(query)).openConnection();
                    c.setConnectTimeout(8000);
                    c.setReadTimeout(60000);
                    InputStream in = c.getInputStream();
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    in.close();
                    res = new JSONObject(out.toString("UTF-8"));
                } catch (Exception ex) { res = null; }
                final JSONObject fr = res;
                ui.post(new Runnable() {
                    @Override public void run() {
                        if (!"search".equals(view)) return;
                        searchResult = fr;
                        JSONArray rows = fr == null ? null : fr.optJSONArray("rows");
                        searchMsg = fr == null ? "Search failed. Check the connection and try again."
                                : (rows == null || rows.length() == 0) ? "Nothing found for “" + query + "”."
                                : "Results for “" + query + "”";
                        buildContent();
                    }
                });
            }
        }).start();
    }

    void addVideoRow(String title, String note, JSONArray items) {
        LinearLayout sec = rowContainer(title, note);
        LinearLayout strip = newStrip(sec, true);
        Section s = new Section();
        s.index = sections.size();
        sections.add(s);
        for (int i = 0; i < items.length(); i++) {
            final JSONObject it = items.optJSONObject(i);
            if (it == null) continue;
            Tile t = new Tile(this);
            t.sec = s;
            FrameLayout pf = new FrameLayout(this);
            ImageView iv = new ImageView(this);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            iv.setBackgroundColor(0xFF222222);
            pf.addView(iv, new FrameLayout.LayoutParams(-1, -1));
            s.imgs.add(iv);
            s.urls.add(it.optString("thumb", ""));
            String dur = it.optString("dur", "");
            if (!dur.isEmpty()) {
                TextView d = text(dur, 15, Color.WHITE, true);
                d.setPadding(px(8), px(3), px(8), px(3));
                d.setBackground(rr(Color.parseColor("#CC000000"), 6));
                FrameLayout.LayoutParams dl = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.RIGHT);
                dl.bottomMargin = px(8);
                dl.rightMargin = px(8);
                pf.addView(d, dl);
            }
            t.addView(pf, new LinearLayout.LayoutParams(-1, px(203)));
            TextView tt = text(it.optString("title"), 21, TEXT, true);
            tt.setMaxLines(2);
            tt.setEllipsize(TextUtils.TruncateAt.END);
            tt.setMinLines(2);
            tt.setPadding(px(12), px(10), px(12), 0);
            t.addView(tt);
            TextView ch = text(it.optString("channel"), 17, MUTED, false);
            ch.setSingleLine(true);
            ch.setEllipsize(TextUtils.TruncateAt.END);
            ch.setPadding(px(12), px(2), px(12), px(14));
            t.addView(ch);
            final String vid = it.optString("id");
            t.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { launch("com.google.android.youtube.tv", "https://www.youtube.com/watch?v=" + vid); } });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(px(360), -2);
            lp.rightMargin = px(20);
            strip.addView(t, lp);
            if (firstTile == null) firstTile = t;
        }
    }

    Tile posterTile(final JSONObject it, Section s, String today) {
        Tile t = new Tile(this);
        t.sec = s;
        t.setTag(key(it));
        t.item = it;
        FrameLayout pf = new FrameLayout(this);
        ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setBackgroundColor(0xFF222222);
        pf.addView(iv, new FrameLayout.LayoutParams(-1, -1));
        s.imgs.add(iv);
        s.urls.add(it.optString("poster", ""));
        LinearLayout badges = new LinearLayout(this);
        badges.setOrientation(LinearLayout.HORIZONTAL);
        badges.setPadding(px(8), px(8), 0, 0);
        JSONArray sv = it.optJSONArray("services");
        int shown = 0, extra = 0;   // two badges fit on a poster; the rest show as "+n"
        for (int i = 0; sv != null && i < sv.length(); i++) {
            for (String[] sd : SERVICES) {
                if (sd[0].equals(sv.optString(i))) {
                    if (shown >= 2) { extra++; continue; }
                    shown++;
                    String bt = sd[1].equals("Paramount+") ? "P+" : sd[1].equals("HBO Max") ? "HBO" : sd[1];
                    TextView b = text(bt, 18, Color.parseColor(sd[3]), true);
                    b.setPadding(px(8), px(3), px(8), px(3));
                    b.setBackground(rr(Color.parseColor(sd[2]), 6));
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
                    lp.rightMargin = px(4);
                    badges.addView(b, lp);
                }
            }
        }
        if (extra > 0) {
            TextView mb = text("+" + extra, 18, Color.WHITE, true);
            mb.setPadding(px(8), px(3), px(8), px(3));
            mb.setBackground(rr(Color.parseColor("#CC000000"), 6));
            badges.addView(mb, new LinearLayout.LayoutParams(-2, -2));
        }
        pf.addView(badges, new FrameLayout.LayoutParams(-2, -2));
        if (!it.optString("flag").isEmpty()) {
            TextView fl = text(it.optString("flag"), 20, 0xFF0B0D12, true);
            fl.setPadding(px(10), px(5), px(10), px(5));
            fl.setBackground(rr(ACCENT, 6));
            FrameLayout.LayoutParams fp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.LEFT);
            fp.bottomMargin = px(8);
            fp.leftMargin = px(8);
            pf.addView(fl, fp);
        }
        String cert = it.optString("cert", "");
        if (!cert.isEmpty()) {   // Australian classification, bottom right of the poster, clear of the service badges
            TextView cb = text(cert, 18, Color.WHITE, true);
            cb.setPadding(px(8), px(3), px(8), px(3));
            cb.setBackground(rr(Color.parseColor("#CC000000"), 6));
            FrameLayout.LayoutParams cl = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.RIGHT);
            cl.bottomMargin = px(8);
            cl.rightMargin = px(8);
            pf.addView(cb, cl);
        }
        t.addView(pf, new LinearLayout.LayoutParams(-1, px(POSTER_H)));
        TextView title = text(it.optString("title"), 24, TEXT, true);
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setMinLines(2);
        title.setBreakStrategy(0);        // simple line breaking, so long hyphenated words are not split mid-word
        title.setHyphenationFrequency(0);
        title.setPadding(px(12), px(10), px(12), 0);
        t.addView(title);
        String date = it.optString("date", "");
        String watched = it.optString("watched", "");
        String progress = it.optString("progress", "");
        String sub = !watched.isEmpty() ? "Watched " + fmt(watched).replace(" " + today.substring(0, 4), "")
                : (date.compareTo(today) > 0 ? fmt(date) : it.optString("year", ""));
        JSONObject scs = it.optJSONObject("scores");   // one rating everywhere: IMDb
        double rating = scs == null ? 0 : scs.optDouble("imdb", 0);
        String metaText;
        if (it.has("next") || it.has("flag")) metaText = progress;
        else if (!watched.isEmpty()) metaText = sub + (progress.isEmpty() ? "" : " · " + progress);
        else metaText = (sub.isEmpty() ? ("tv".equals(it.optString("type")) ? "Series" : "Movie") : sub)
                + (rating > 0 ? " · IMDb " + String.format(Locale.US, "%.1f", rating) : "");
        TextView meta = text(metaText, 22, it.has("next") || it.has("flag") ? ACCENT : MUTED, false);
        meta.setSingleLine(true);
        meta.setEllipsize(TextUtils.TruncateAt.END);
        meta.setPadding(px(12), px(2), px(12), px(14));
        if (it.has("avail")) {   // search results: where it can be watched
            meta.setText(it.optString("avail"));
            meta.setTextColor(it.optInt("tier", 2) == 0 ? ACCENT : MUTED);
            meta.setSingleLine(false);
            meta.setMaxLines(3);
        }
        t.addView(meta);
        t.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { showDetail(it); } });
        return t;
    }

    String fmt(String ymd) {
        try {
            Date d = new SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(ymd);
            return new SimpleDateFormat("d MMM yyyy", Locale.ENGLISH).format(d);
        } catch (Exception e) { return ymd; }
    }

    // ---- apps
    static class AppInfo { String name, pkg; Drawable icon; boolean banner; }

    List<AppInfo> installedApps() {
        PackageManager pm = getPackageManager();
        Intent q = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER);
        List<AppInfo> out = new ArrayList<AppInfo>();
        Set<String> seen = new HashSet<String>();
        for (ResolveInfo r : pm.queryIntentActivities(q, 0)) {
            String pkg = r.activityInfo.packageName;
            if (HIDE.contains(pkg) || !seen.add(pkg)) continue;
            AppInfo a = new AppInfo();
            a.pkg = pkg;
            a.name = String.valueOf(r.loadLabel(pm));
            Drawable d = r.activityInfo.loadBanner(pm);
            a.banner = d != null;
            a.icon = d != null ? d : r.loadIcon(pm);
            out.add(a);
        }
        Collections.sort(out, new Comparator<AppInfo>() {
            @Override public int compare(AppInfo x, AppInfo y) { return x.name.compareToIgnoreCase(y.name); }
        });
        return out;
    }

    void addAppRows(String title, List<AppInfo> apps) {
        LinearLayout sec = rowContainer(title, null);
        final int per = 6;
        for (int i = 0; i < apps.size(); i += per) {
            LinearLayout strip = newStrip(sec, false);
            for (int j = i; j < Math.min(i + per, apps.size()); j++) {
                final AppInfo a = apps.get(j);
                Tile t = new Tile(this);
                ImageView iv = new ImageView(this);
                iv.setBackgroundColor(0xFF0F1218);
                iv.setScaleType(a.banner ? ImageView.ScaleType.CENTER_CROP : ImageView.ScaleType.FIT_CENTER);
                if (!a.banner) iv.setPadding(px(30), px(10), px(30), px(10));
                iv.setImageDrawable(a.icon);
                t.addView(iv, new LinearLayout.LayoutParams(-1, px(142)));
                TextView n = text(a.name, 22, TEXT, true);
                n.setGravity(Gravity.CENTER);
                n.setSingleLine(true);
                n.setEllipsize(TextUtils.TruncateAt.END);
                n.setPadding(px(10), px(10), px(10), px(12));
                t.addView(n);
                t.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { launch(a.pkg, null); } });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(px(262), -2);
                lp.rightMargin = px(20);
                strip.addView(t, lp);
                if (firstTile == null) firstTile = t;
            }
        }
    }

    // ------------------------------------------------------------------ launching
    // Netflix's TV app only follows a title link that carries a "source" tag (the same one its own search hand-off uses).
    // If Netflix was not already running it shows its profile picker first and drops the link; it works while Netflix is open.
    boolean openNetflixTitle(String id) {
        try {
            Intent v = new Intent(Intent.ACTION_VIEW, Uri.parse("http://www.netflix.com/title/" + id));
            v.setComponent(new android.content.ComponentName("com.netflix.ninja", "com.netflix.ninja.MainActivity"));
            v.putExtra("source", "30");
            v.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(v);
            return true;
        } catch (Exception e) { return false; }
    }

    // Prime Video's TV app takes its own title id (amzn1.dv.gti...) in an app.primevideo.com link; it asks for the profile first.
    boolean openPrimeTitle(String gti) {
        try {
            Intent v = new Intent(Intent.ACTION_VIEW, Uri.parse("https://app.primevideo.com/detail?gti=" + gti));
            v.setPackage("com.amazon.amazonvideo.livingroom");
            v.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(v);
            return true;
        } catch (Exception ex) { return false; }
    }

    // Disney+ and Stan take their own title links (both ask for the profile first and keep the link).
    boolean openViewIn(String pkg, String url) {
        try {
            Intent v = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            v.setPackage(pkg);
            v.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(v);
            return true;
        } catch (Exception ex) { return false; }
    }

    void launch(String pkg, String viewUri) {
        PackageManager pm = getPackageManager();
        try {
            if (viewUri != null) {
                Intent v = new Intent(Intent.ACTION_VIEW, Uri.parse(viewUri));
                v.setPackage(pkg);
                v.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(v);
                return;
            }
        } catch (ActivityNotFoundException ignored) { }
        Intent i = pm.getLeanbackLaunchIntentForPackage(pkg);
        if (i == null) i = pm.getLaunchIntentForPackage(pkg);
        if (i != null) { i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); startActivity(i); }
        else Toast.makeText(this, "App not installed", Toast.LENGTH_SHORT).show();
    }

    // ------------------------------------------------------------------ detail overlay
    void showDetail(final JSONObject it) {
        lastFocus = getCurrentFocus();
        detail.removeAllViews();
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.HORIZONTAL);
        panel.setBackground(rr(CARD, 22));
        panel.setClipToOutline(true);
        panel.setOutlineProvider(roundOutline(22));
        ImageView poster = new ImageView(this);
        poster.setScaleType(ImageView.ScaleType.CENTER_CROP);
        poster.setBackgroundColor(0xFF222222);
        panel.addView(poster, new LinearLayout.LayoutParams(px(380), -1));
        String pu = it.optString("poster", "");
        if (!pu.isEmpty()) loadImage(poster, pu);

        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        right.setPadding(px(44), px(38), px(44), px(34));
        right.addView(text(it.optString("title"), 44, TEXT, true));
        JSONArray sv = it.optJSONArray("services");
        List<String[]> mine = new ArrayList<String[]>();
        StringBuilder where = new StringBuilder();
        for (int i = 0; sv != null && i < sv.length(); i++)
            for (String[] sd : SERVICES)
                if (sd[0].equals(sv.optString(i))) mine.add(sd);
        for (String[] sd : mine) where.append(where.length() > 0 ? ", " : "").append(sd[1]);
        TextView meta = text(("tv".equals(it.optString("type")) ? "Series" : "Movie")
                + (it.optString("year", "").isEmpty() ? "" : "  ·  " + it.optString("year"))
                + (it.optString("cert", "").isEmpty() ? "" : "  ·  " + it.optString("cert"))
                + "  ·  " + (where.length() > 0 ? "On " + where : "Not on your services yet"), 24, MUTED, false);
        meta.setPadding(0, px(8), 0, px(it.has("avail") ? 4 : it.optJSONObject("scores") == null ? 18 : 6));
        right.addView(meta);
        if (!it.optString("why").isEmpty()) right.addView(text(it.optString("why"), 24, TEXT, true));
        if (it.has("avail")) {
            String av = it.optString("avail");
            JSONArray fr = it.optJSONArray("free");
            if (it.optInt("tier", 2) == 1 && fr != null && fr.length() > 3) {
                StringBuilder all = new StringBuilder("Free to watch: ");
                for (int i = 0; i < fr.length(); i++) all.append(i > 0 ? ", " : "").append(fr.optString(i));
                av = all.toString();
            } else if (it.optInt("tier", 2) == 2 && it.optJSONArray("buy") != null && it.optJSONArray("buy").length() > 0) {
                JSONArray b = it.optJSONArray("buy");
                StringBuilder all = new StringBuilder("Not included in any of your services. Rent or buy: ");
                for (int i = 0; i < b.length(); i++) all.append(i > 0 ? ", " : "").append(b.optString(i));
                av = all.toString();
            }
            TextView at = text(av, 24, it.optInt("tier", 2) == 0 ? ACCENT : TEXT, true);
            at.setPadding(0, 0, 0, px(it.optJSONObject("scores") == null ? 18 : 6));
            right.addView(at);
        }
        JSONObject sc = it.optJSONObject("scores");   // IMDb / Rotten Tomatoes / Metacritic, when the server has them
        if (sc != null) {
            StringBuilder sb = new StringBuilder();
            if (sc.has("imdb")) sb.append("IMDb ").append(String.format(Locale.US, "%.1f", sc.optDouble("imdb")));
            if (sc.has("rt")) sb.append(sb.length() > 0 ? "   ·   " : "").append("Rotten Tomatoes ").append(sc.optString("rt"));
            if (sc.has("mc")) sb.append(sb.length() > 0 ? "   ·   " : "").append("Metacritic ").append(sc.optString("mc"));
            TextView st = text(sb.toString(), 24, ACCENT, true);
            st.setPadding(0, 0, 0, px(18));
            right.addView(st);
        }
        String ov = it.optString("overview", "");
        TextView desc = text(ov.isEmpty() ? "No description available." : ov, 26, TEXT, false);
        desc.setLineSpacing(0, 1.15f);
        desc.setMaxLines(sc != null ? 2 : 3);   // leave room for the scores line above and the buttons below
        desc.setEllipsize(TextUtils.TruncateAt.END);
        right.addView(desc, new LinearLayout.LayoutParams(-1, 0, 1f));

        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        final String q = it.optString("title");
        TextView firstBtn = null;
        for (final String[] sd : mine) {
            TextView b = button("Open " + sd[1]);
            b.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    boolean nf = "Netflix".equals(sd[1]);
                    JSONObject lk = it.optJSONObject("links");
                    String nid = lk == null ? "" : lk.optString(sd[0], "");
                    closeDetail();
                    if (nf && !nid.isEmpty() && openNetflixTitle(nid)) return;   // straight to the title
                    if (sd[4].equals("com.amazon.amazonvideo.livingroom") && !nid.isEmpty() && openPrimeTitle(nid)) return;   // Prime and its channels
                    if (sd[0].equals("Disney Plus") && !nid.isEmpty() && openViewIn("com.disney.disneyplus", "https://www.disneyplus.com/browse/entity-" + nid)) return;
                    final JSONObject px = it.optJSONObject("plex");
                    if (sd[0].equals("Plex") && px != null && px.optString("k").length() > 0) {
                        // Plex's title page; it asks for the profile first and can drop the link, so it is sent again a little later
                        final String pu = "plex://libraries/" + px.optString("m") + "/unmatched/" + ("tv".equals(it.optString("type")) ? "tv/" : "") + "%2Flibrary%2Fmetadata%2F" + px.optString("k");
                        if (openViewIn("com.plexapp.android", pu)) { ui.postDelayed(new Runnable() { public void run() { openViewIn("com.plexapp.android", pu); } }, 12000); return; }
                    }
                    if (sd[0].equals("Stan") && !nid.isEmpty() && openViewIn("au.com.stan.and", "https://play.stan.com.au/programs/" + nid)) return;
                    if (!nf) Toast.makeText(MainActivity.this, "Opening " + sd[1] + ". Search for “" + q + "”.", Toast.LENGTH_LONG).show();
                    launch(sd[4], nf ? "nflx://www.netflix.com/search?q=" + Uri.encode(q) : null);
                }
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.rightMargin = px(16);
            btns.addView(b, lp);
            if (firstBtn == null) firstBtn = b;
        }
        if (it.optInt("id") > 0) {
            TextView tb = addBtn(btns, "Trailer", false, new Runnable() { @Override public void run() { playTrailer(it); } });
            if (firstBtn == null) firstBtn = tb;
        }
        if (btns.getChildCount() > 0) right.addView(btns);

        // History buttons
        LinearLayout btns2 = new LinearLayout(this);
        btns2.setOrientation(LinearLayout.HORIZONTAL);
        btns2.setPadding(0, btns.getChildCount() > 0 ? px(14) : 0, 0, 0);
        final JSONObject h = findHist(it);
        if ("tv".equals(it.optString("type"))) {
            final JSONObject nx = it.optJSONObject("next");
            if (nx != null) {
                final int ns = nx.optInt("season"), ne = nx.optInt("episode");
                TextView b = addBtn(btns2, "Watched S" + ns + " E" + ne, true, new Runnable() { @Override public void run() { setHist(it, ns, ne); } });
                if (firstBtn == null) firstBtn = b;
            } else if (h != null && h.optInt("season") > 0) {
                final int hs = h.optInt("season"), he = h.optInt("episode") + 1;
                TextView b = addBtn(btns2, "Watched S" + hs + " E" + he, true, new Runnable() { @Override public void run() { setHist(it, hs, he); } });
                if (firstBtn == null) firstBtn = b;
            }
            TextView b = addBtn(btns2, "Watched up to…", false, new Runnable() { @Override public void run() { showPicker(it); } });
            if (firstBtn == null) firstBtn = b;
        } else if (h == null) {
            TextView b = addBtn(btns2, "Mark as watched", true, new Runnable() { @Override public void run() { setHist(it, 0, 0); } });
            if (firstBtn == null) firstBtn = b;
        }
        if (h != null) addBtn(btns2, "Remove from history", true, new Runnable() { @Override public void run() { dropHist(it); } });
        else if (hidden.contains(key(it))) addBtn(btns2, "Suggest this again", true, new Runnable() { @Override public void run() { setNotInterested(it, false); } });
        else if (!inMyList(it)) addBtn(btns2, "Not interested", true, new Runnable() { @Override public void run() { setNotInterested(it, true); } });
        if (pickPool != null && pickPool.size() > 1)
            addBtn(btns2, "Pick another", false, new Runnable() { @Override public void run() { pickNext(); } }).setTag("again");
        TextView close = addBtn(btns2, "Close", true, new Runnable() { @Override public void run() { } });
        if (firstBtn == null) firstBtn = close;
        right.addView(btns2);
        panel.addView(right, new LinearLayout.LayoutParams(0, -1, 1f));

        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(px(1500), px(600));
        plp.gravity = Gravity.CENTER;
        detail.addView(panel, plp);
        content.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        detail.setVisibility(View.VISIBLE);
        firstBtn.requestFocus();
    }

    /** Adds a button to a row; on click it optionally closes the overlay, then runs the action. */
    TextView addBtn(LinearLayout row, String label, final boolean closeFirst, final Runnable action) {
        TextView b = button(label);
        b.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (closeFirst) closeDetail();
                action.run();
            }
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.rightMargin = px(16);
        row.addView(b, lp);
        return b;
    }

    /** Season/episode chooser: Left/Right changes the focused number, OK on Save stores it. */
    void showPicker(final JSONObject it) {
        detail.removeAllViews();
        JSONObject h = findHist(it);
        JSONObject nx = it.optJSONObject("next");
        int s0 = h != null && h.optInt("season") > 0 ? h.optInt("season") : (nx != null ? nx.optInt("season") : 1);
        int e0 = h != null && h.optInt("season") > 0 ? h.optInt("episode") : (nx != null ? Math.max(1, nx.optInt("episode") - 1) : 1);
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(rr(CARD, 22));
        panel.setPadding(px(54), px(44), px(54), px(44));
        panel.addView(text("I have watched up to…", 38, TEXT, true));
        TextView sub = text(it.optString("title") + "  ·  use Left and Right to change", 22, MUTED, false);
        sub.setPadding(0, px(6), 0, px(26));
        panel.addView(sub);
        final Spin season = new Spin("Season", s0, 1, 60);
        final Spin episode = new Spin("Episode", e0, 1, 200);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(-1, -2);
        sp.bottomMargin = px(14);
        panel.addView(season, sp);
        panel.addView(episode, sp);
        LinearLayout row = new LinearLayout(this);
        row.setPadding(0, px(14), 0, 0);
        TextView save = addBtn(row, "Save", true, new Runnable() { @Override public void run() { setHist(it, season.value, episode.value); } });
        TextView cancel = addBtn(row, "Cancel", true, new Runnable() { @Override public void run() { } });
        panel.addView(row);
        // Explicit focus order: Season -> Episode -> Save <-> Cancel
        season.setId(View.generateViewId());
        episode.setId(View.generateViewId());
        save.setId(View.generateViewId());
        cancel.setId(View.generateViewId());
        season.setNextFocusDownId(episode.getId());
        episode.setNextFocusUpId(season.getId());
        episode.setNextFocusDownId(save.getId());
        save.setNextFocusUpId(episode.getId());
        cancel.setNextFocusUpId(episode.getId());
        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(px(900), -2);
        plp.gravity = Gravity.CENTER;
        detail.addView(panel, plp);
        episode.requestFocus();
    }

    class Spin extends TextView {
        final String label;
        int value;
        final int min, max;

        Spin(String label, int v, int min, int max) {
            super(MainActivity.this);
            this.label = label;
            this.value = v;
            this.min = min;
            this.max = max;
            setTextSize(TypedValue.COMPLEX_UNIT_PX, px(34));
            setTextColor(TEXT);
            setTypeface(null, Typeface.BOLD);
            setGravity(Gravity.CENTER);
            setPadding(px(30), px(20), px(30), px(20));
            setBackground(rr(BTN, 12));
            setFocusable(true);
            setOnFocusChangeListener(new View.OnFocusChangeListener() {
                @Override public void onFocusChange(View v, boolean f) {
                    setBackground(rr(f ? ACCENT : BTN, 12));
                    setTextColor(f ? 0xFF0B0D12 : TEXT);
                }
            });
            update();
        }

        void bump(int d) { value = Math.max(min, Math.min(max, value + d)); update(); }

        void update() { setText("◀     " + label + " " + value + "     ▶"); }
    }

    TextView button(String label) {
        final TextView b = text(label, 26, TEXT, true);
        b.setPadding(px(34), px(18), px(34), px(18));
        b.setBackground(rr(BTN, 12));
        b.setFocusable(true);
        b.setClickable(true);
        b.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override public void onFocusChange(View v, boolean f) {
                b.setBackground(rr(f ? ACCENT : BTN, 12));
                b.setTextColor(f ? 0xFF0B0D12 : TEXT);
            }
        });
        return b;
    }

    void closeDetail() {
        pickPool = null;
        detail.setVisibility(View.GONE);
        detail.removeAllViews();
        content.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        View t = (lastFocus != null && lastFocus.isAttachedToWindow()) ? lastFocus : firstTile;
        if (t != null) t.requestFocus();
    }

    ViewOutlineProvider roundOutline(final float r) {
        return new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline o) { o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), px(r)); }
        };
    }

    // ------------------------------------------------------------------ focusable tile
    class Tile extends LinearLayout {
        final GradientDrawable ring = new GradientDrawable();
        Section sec;
        JSONObject item;
        String label, sublabel;   // shown in the preview by tiles that are not a title

        @Override
        protected void onSizeChanged(int w, int h, int ow, int oh) {
            super.onSizeChanged(w, h, ow, oh);
            setPivotX(w / 2f);
            setPivotY(h / 2f);
        }

        Tile(Context c) {
            super(c);
            setOrientation(VERTICAL);
            setFocusable(true);
            setClickable(true);
            setBackground(rr(CARD, 14));
            ring.setColor(Color.TRANSPARENT);
            ring.setCornerRadius(px(14));
            ring.setStroke(px(8), Color.TRANSPARENT);
            setForeground(ring);
            setClipToOutline(true);
            setOutlineProvider(roundOutline(14));
            setOnFocusChangeListener(new OnFocusChangeListener() {
                @Override public void onFocusChange(View v, boolean f) {
                    ring.setStroke(px(8), f ? ACCENT : Color.TRANSPARENT);
                    animate().scaleX(f ? 1.07f : 1f).scaleY(f ? 1.07f : 1f).setDuration(110);
                    if (f && sec != null) activate(sec.index);
                    if (f && previewOn()) onTileFocus(Tile.this);
                }
            });
        }
    }

    // ------------------------------------------------------------------ lazy images
    static class Section {
        int index;
        boolean loaded;
        final List<ImageView> imgs = new ArrayList<ImageView>();
        final List<String> urls = new ArrayList<String>();
    }

    /** Keep only rows near the focused one in memory. */
    void activate(int idx) {
        for (Section s : sections) {
            boolean want = Math.abs(s.index - idx) <= 2;
            if (want && !s.loaded) {
                s.loaded = true;
                for (int i = 0; i < s.imgs.size(); i++) if (!s.urls.get(i).isEmpty()) loadImage(s.imgs.get(i), s.urls.get(i));
            } else if (!want && s.loaded) {
                s.loaded = false;
                for (ImageView iv : s.imgs) { iv.setImageDrawable(null); iv.setTag(null); }
            }
        }
    }

    void loadImage(final ImageView iv, final String url) {
        iv.setTag(url);
        Bitmap c = cache.get(url);
        if (c != null) { iv.setImageBitmap(c); return; }
        pool.submit(new Runnable() {
            @Override public void run() {
                try {
                    HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
                    h.setConnectTimeout(8000);
                    h.setReadTimeout(15000);
                    InputStream in = h.getInputStream();
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    in.close();
                    byte[] bytes = out.toByteArray();
                    BitmapFactory.Options o = new BitmapFactory.Options();
                    o.inPreferredConfig = Bitmap.Config.RGB_565;
                    final Bitmap bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, o);
                    if (bmp == null) return;
                    cache.put(url, bmp);
                    ui.post(new Runnable() {
                        @Override public void run() { if (url.equals(iv.getTag())) iv.setImageBitmap(bmp); }
                    });
                } catch (Exception ignored) { }
            }
        });
    }
}
