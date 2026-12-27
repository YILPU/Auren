package com.yilpu.surco;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.Color;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.util.Base64;
import android.util.Log;
import android.view.View;
import android.view.WindowInsets;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import org.json.JSONArray;
import org.json.JSONObject;

/** Pantalla: la misma interfaz web de docs/, con el audio y los archivos en manos de Android. */
public final class MainActivity extends Activity implements Player.Listener {
    private static final String HOST = "appassets.androidplatform.net";
    private static final int PICK = 1, IMAGE = 2, PERM = 3;
    private static final String READ_AUDIO = "android.permission.READ_MEDIA_AUDIO";

    private WebView web;
    private Player player;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private ValueCallback<Uri[]> imageCb;
    private int pickReq, scanReq;
    private volatile float insetTop, insetBottom;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        player = Player.get(this);
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
        web = new WebView(this);
        web.setBackgroundColor(dark() ? Color.BLACK : Color.WHITE);
        setContentView(web);
        bars(false);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setTextZoom(100);
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);
        web.addJavascriptInterface(new Bridge(), "Nat");
        web.setWebViewClient(new Client());
        web.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
                if (imageCb != null) imageCb.onReceiveValue(null);
                imageCb = cb;
                try { startActivityForResult(new Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"), IMAGE); }
                catch (ActivityNotFoundException e) { imageCb = null; return false; }
                return true;
            }
        });
        web.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override public WindowInsets onApplyWindowInsets(View v, WindowInsets in) {
                float d = getResources().getDisplayMetrics().density;
                int bottom = in.getSystemWindowInsetBottom();
                boolean keyboard = bottom > 150 * d;
                ((View) v.getParent()).setPadding(in.getSystemWindowInsetLeft(), 0, in.getSystemWindowInsetRight(), keyboard ? bottom : 0);
                insetTop = in.getSystemWindowInsetTop() / d;
                insetBottom = keyboard ? 0 : bottom / d;
                js("window.natInsets&&natInsets(" + insetTop + "," + insetBottom + ")");
                return in.consumeSystemWindowInsets();
            }
        });
        player.listener = this;
        web.loadUrl("https://" + HOST + "/index.html");
    }

    private boolean dark() {
        return (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }

    private void bars(boolean overColor) {
        int f = View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;
        if (!dark() && !overColor) f |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | 0x10 /* LIGHT_NAVIGATION_BAR, API 26 */;
        getWindow().getDecorView().setSystemUiVisibility(f);
    }

    private void js(final String code) {
        main.post(new Runnable() { public void run() { if (web != null) web.evaluateJavascript(code, null); } });
    }
    private void answer(int req, Object json) { js("natCb(" + req + "," + JSONObject.quote(String.valueOf(json)) + ")"); }
    @Override public void event(String type, JSONObject data) {
        js("window.natEv&&natEv(" + JSONObject.quote(type) + "," + JSONObject.quote(data.toString()) + ")");
    }

    @Override public void onBackPressed() {
        web.evaluateJavascript("window.natBack?natBack():false", new ValueCallback<String>() {
            @Override public void onReceiveValue(String v) {
                if ("true".equals(v) || web == null) return;
                if (web.canGoBack()) web.goBack(); else moveTaskToBack(true);
            }
        });
    }

    @Override protected void onDestroy() {
        if (player.listener == this) player.listener = null;
        io.shutdown();
        WebView w = web; web = null;
        ((android.view.ViewGroup) w.getParent()).removeView(w);
        w.destroy();
        super.onDestroy();
    }

    @Override protected void onActivityResult(int code, int result, Intent data) {
        if (code == IMAGE) {
            if (imageCb != null) imageCb.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(result, data));
            imageCb = null;
        } else if (code == PICK) {
            final List<Uri> u = new ArrayList<Uri>();
            if (result == RESULT_OK && data != null) {
                ClipData c = data.getClipData();
                if (c != null) for (int i = 0; i < c.getItemCount(); i++) u.add(c.getItemAt(i).getUri());
                else if (data.getData() != null) u.add(data.getData());
            }
            final int req = pickReq;
            io.execute(new Runnable() { public void run() {
                JSONArray a = new JSONArray();
                for (Uri x : u) {
                    Cursor c = null;
                    try {
                        c = getContentResolver().query(x, null, null, null, null);
                        String name = "audio"; long size = 0;
                        if (c != null && c.moveToFirst()) {
                            int n = c.getColumnIndex(OpenableColumns.DISPLAY_NAME), z = c.getColumnIndex(OpenableColumns.SIZE);
                            if (n >= 0 && !c.isNull(n)) name = c.getString(n);
                            if (z >= 0) size = c.getLong(z);
                        }
                        a.put(entry("c:" + x, name, size, getContentResolver().getType(x)));
                    } catch (Exception e) { Log.w("Surco", e); }
                    finally { if (c != null) c.close(); }
                }
                answer(req, a);
            } });
        }
    }

    private static JSONObject entry(String ref, String name, long size, String type) throws org.json.JSONException {
        return new JSONObject().put("ref", ref).put("name", name).put("size", size).put("type", type == null ? "" : type);
    }

    @Override public void onRequestPermissionsResult(int code, String[] p, int[] r) {
        if (code != PERM) return;
        if (r.length > 0 && r[0] == PackageManager.PERMISSION_GRANTED) scan(scanReq); else answer(scanReq, "{\"err\":\"perm\"}");
    }

    private void scan(final int req) {
        io.execute(new Runnable() { public void run() {
            JSONArray a = new JSONArray();
            Cursor c = null;
            try {
                Uri base = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;
                c = getContentResolver().query(base, new String[]{"_id", "_display_name", "_size", "mime_type"}, "is_music!=0 AND duration>=30000", null, "_display_name");
                while (c != null && c.moveToNext())
                    a.put(entry("c:" + Uri.withAppendedPath(base, c.getString(0)), String.valueOf(c.getString(1)), c.getLong(2), c.getString(3)));
            } catch (Exception e) { Log.w("Surco", e); }
            finally { if (c != null) c.close(); }
            answer(req, a);
        } });
    }

    private File music() { File d = new File(getFilesDir(), "music"); d.mkdirs(); return d; }
    private ParcelFileDescriptor fd(String ref) throws IOException {
        return getContentResolver().openFileDescriptor(Player.uri(this, ref), "r");
    }

    /** Sirve la interfaz (assets) y trozos de los archivos de audio. Internet solo se usa para emisoras y para enlazar dispositivos. */
    private final class Client extends WebViewClient {
        @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
            Uri u = r.getUrl();
            if (!HOST.equals(u.getHost())) return "https".equals(u.getScheme()) ? null : blank();
            String path = u.getPath() == null ? "" : u.getPath().substring(1);
            try {
                if (path.equals("f")) {
                    ParcelFileDescriptor p = fd(u.getQueryParameter("r"));
                    try {
                        FileInputStream in = new FileInputStream(p.getFileDescriptor());
                        long size = in.getChannel().size(), a = Math.min(size, Long.parseLong(u.getQueryParameter("a"))), b = Math.min(size, Long.parseLong(u.getQueryParameter("b")));
                        byte[] buf = new byte[(int) Math.max(0, Math.min(b - a, 64L << 20))];
                        in.getChannel().position(a);
                        int n = 0, k;
                        while (n < buf.length && (k = in.read(buf, n, buf.length - n)) > 0) n += k;
                        return new WebResourceResponse("application/octet-stream", null, new ByteArrayInputStream(buf, 0, n));
                    } finally { p.close(); }
                }
                String t = path.endsWith(".html") ? "text/html" : path.endsWith(".js") ? "text/javascript" : path.endsWith(".png") ? "image/png" : "application/json";
                return new WebResourceResponse(t, t.endsWith("png") ? null : "utf-8", getAssets().open(path));
            } catch (Exception e) { return blank(); }
        }
        private WebResourceResponse blank() {
            WebResourceResponse r = new WebResourceResponse("text/plain", "utf-8", new ByteArrayInputStream(new byte[0]));
            r.setStatusCodeAndReasonPhrase(404, "Not Found");
            return r;
        }
        // Existe desde API 24; se compila contra la 23, por eso va sin @Override.
        public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) { return !HOST.equals(r.getUrl().getHost()); }
    }

    /** Lo que la interfaz puede pedir. Estos métodos llegan en un hilo aparte. */
    private final class Bridge {
        private <T> T onMain(Callable<T> c, T def) {
            FutureTask<T> t = new FutureTask<T>(c);
            main.post(t);
            try { return t.get(1500, java.util.concurrent.TimeUnit.MILLISECONDS); } catch (Exception e) { return def; }
        }
        @JavascriptInterface public String insets() { return "[" + insetTop + "," + insetBottom + "]"; }
        @JavascriptInterface public void bars(final boolean over) { main.post(new Runnable() { public void run() { MainActivity.this.bars(over); } }); }
        @JavascriptInterface public void queue(final String j) { main.post(new Runnable() { public void run() { player.setQueue(j); } }); }
        @JavascriptInterface public void play(final int i, final int at, final boolean go) { main.post(new Runnable() { public void run() { player.open(i, at, go); } }); }
        @JavascriptInterface public void resume() { main.post(new Runnable() { public void run() { player.resume(); } }); }
        @JavascriptInterface public void pause() { main.post(new Runnable() { public void run() { player.pause(); } }); }
        @JavascriptInterface public void stop() { main.post(new Runnable() { public void run() { player.stop(); } }); }
        @JavascriptInterface public void seek(final int ms) { main.post(new Runnable() { public void run() { player.seek(ms); } }); }
        @JavascriptInterface public void sleep(final int ms) { main.post(new Runnable() { public void run() { player.sleep(ms); } }); }
        @JavascriptInterface public void speed(final float v) { main.post(new Runnable() { public void run() { player.setSpeed(v); } }); }
        @JavascriptInterface public int pos() { return onMain(new Callable<Integer>() { public Integer call() { return player.position(); } }, 0); }
        @JavascriptInterface public String state() { return onMain(new Callable<String>() { public String call() { return player.state(true).toString(); } }, "{}"); }

        @JavascriptInterface public void pick(final int req) {
            main.post(new Runnable() { public void run() {
                pickReq = req;
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                    .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                    .putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"audio/*", "application/ogg", "application/x-flac", "application/octet-stream", "text/plain"});
                try { startActivityForResult(i, PICK); } catch (ActivityNotFoundException e) { answer(req, "[]"); }
            } });
        }
        @JavascriptInterface public void scan(final int req) {
            main.post(new Runnable() { public void run() {
                String p = Build.VERSION.SDK_INT >= 33 ? READ_AUDIO : Manifest.permission.READ_EXTERNAL_STORAGE;
                if (checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED) MainActivity.this.scan(req);
                else { scanReq = req; requestPermissions(new String[]{p}, PERM); }
            } });
        }
        /** Copia el archivo elegido, byte por byte, al almacenamiento propio de la app. */
        @JavascriptInterface public void copy(final int req, final String ref, final String name) {
            io.execute(new Runnable() { public void run() {
                String e = name.replaceAll("^.*\\.", "").replaceAll("[^A-Za-z0-9]", "");
                File f = new File(music(), UUID.randomUUID() + (e.isEmpty() || e.length() > 5 ? "" : "." + e));
                try {
                    InputStream in = getContentResolver().openInputStream(Player.uri(MainActivity.this, ref));
                    try {
                        OutputStream out = new FileOutputStream(f);
                        try { byte[] b = new byte[1 << 16]; int n; while ((n = in.read(b)) > 0) out.write(b, 0, n); } finally { out.close(); }
                    } finally { in.close(); }
                    answer(req, new JSONObject().put("ref", "f:" + f.getName()));
                } catch (Exception x) {
                    Log.w("Surco", x); f.delete();
                    answer(req, getFilesDir().getUsableSpace() < (64L << 20) ? "{\"err\":\"full\"}" : "{\"err\":\"io\"}");
                }
            } });
        }
        @JavascriptInterface public void dur(final int req, final String ref) {
            io.execute(new Runnable() { public void run() {
                long ms = -1;
                MediaMetadataRetriever m = new MediaMetadataRetriever();
                try {
                    ParcelFileDescriptor p = fd(ref);
                    try { m.setDataSource(p.getFileDescriptor()); String d = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION); if (d != null) ms = Long.parseLong(d); }
                    finally { p.close(); }
                } catch (Exception e) { Log.w("Surco", e); }
                try { m.release(); } catch (Exception e) { Log.w("Surco", e); }
                answer(req, "{\"ms\":" + ms + "}");
            } });
        }
        @JavascriptInterface public String save(String ext, String b64) {
            File f = new File(music(), UUID.randomUUID() + "." + ext.replaceAll("[^a-z0-9]", ""));
            return write(f, b64) ? "f:" + f.getName() : "";
        }
        /** Agrega un trozo a un archivo recibido de otro dispositivo. */
        @JavascriptInterface public boolean append(String ref, String b64) {
            try {
                FileOutputStream o = new FileOutputStream(new File(music(), new File(ref.substring(2)).getName()), true);
                try { o.write(Base64.decode(b64, Base64.DEFAULT)); } finally { o.close(); }
                return true;
            } catch (Exception e) { Log.w("Surco", e); return false; }
        }
        @JavascriptInterface public void art(String id, String b64) {
            File d = new File(getFilesDir(), "art"); d.mkdirs();
            write(new File(d, new File(id).getName()), b64);
        }
        private boolean write(File f, String b64) {
            try { FileOutputStream o = new FileOutputStream(f); try { o.write(Base64.decode(b64, Base64.DEFAULT)); } finally { o.close(); } return true; }
            catch (Exception e) { Log.w("Surco", e); f.delete(); return false; }
        }
        /** Borra solo copias propias; la música del teléfono nunca se toca. */
        @JavascriptInterface public void del(String ref) { if (ref.startsWith("f:")) new File(music(), new File(ref.substring(2)).getName()).delete(); }
        @JavascriptInterface public void delArt(String id) { new File(new File(getFilesDir(), "art"), new File(id).getName()).delete(); }
        @JavascriptInterface public void wipe() {
            for (String n : new String[]{"music", "art"}) { File[] l = new File(getFilesDir(), n).listFiles(); if (l != null) for (File f : l) f.delete(); }
        }
        @JavascriptInterface public String free() { return String.valueOf(getFilesDir().getUsableSpace()); }
    }
}
