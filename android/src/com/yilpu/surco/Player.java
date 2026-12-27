package com.yilpu.surco;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.MediaPlayer;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.util.Log;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Motor de audio. Reproduce el archivo original con el decodificador del sistema y lleva su propia
 * copia de la cola, para que la música siga aunque la pantalla esté apagada. Solo hilo principal.
 */
final class Player implements AudioManager.OnAudioFocusChangeListener {
    interface Listener { void event(String type, JSONObject data); }

    static final class Item { String id, ref, title, artist, album, art; }

    private static Player instance;
    static Player get(Context c) {
        if (instance == null) instance = new Player(c.getApplicationContext());
        return instance;
    }

    final Context ctx;
    final MediaSession session;
    Listener listener;
    List<Item> queue = new ArrayList<Item>();
    int index = -1;
    private int repeat;
    private MediaPlayer mp;
    private boolean ready, wantPlay, resumeOnFocus, stopAfter, noisyOn;
    private int pendingSeek, errors;
    /** Copia legible desde el hilo del puente JavaScript. */
    volatile int lastDuration;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AudioManager am;
    private final WifiManager.WifiLock wifi;
    private Bitmap art;
    private String artId = "";

    private final Runnable sleepTask = new Runnable() { public void run() { pause(); emit("sleep"); } };
    private final BroadcastReceiver noisy = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { pause(); }
    };

    private Player(Context c) {
        ctx = c;
        am = (AudioManager) c.getSystemService(Context.AUDIO_SERVICE);
        wifi = ((WifiManager) c.getSystemService(Context.WIFI_SERVICE)).createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "auren");
        session = new MediaSession(c, "Auren");
        session.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { resume(); }
            @Override public void onPause() { pause(); }
            @Override public void onStop() { pause(); }
            @Override public void onSkipToNext() { skip(1); }
            @Override public void onSkipToPrevious() { skip(-1); }
            @Override public void onSeekTo(long ms) { seek((int) ms); }
        }, main);
    }

    Item current() { return index >= 0 && index < queue.size() ? queue.get(index) : null; }
    private boolean radio() { Item x = current(); return x != null && x.ref.startsWith("h:"); }
    private boolean podcast() { Item x = current(); return x != null && x.ref.startsWith("p:"); }
    private boolean remote() { return radio() || podcast(); }
    private float speed = 1f;
    void setSpeed(float v) { speed = v; if (mp != null && ready && wantPlay) applySpeed(); publish(); }
    private void applySpeed() {
        float v = podcast() ? speed : 1f;
        try { if (mp.getPlaybackParams().getSpeed() != v) mp.setPlaybackParams(mp.getPlaybackParams().setSpeed(v)); }
        catch (Exception e) { Log.w("Surco", e); }
    }
    boolean playing() { return wantPlay; }
    Bitmap artwork() { return art; }

    void setQueue(String json) {
        try {
            JSONObject o = new JSONObject(json);
            JSONArray a = o.getJSONArray("items");
            List<Item> q = new ArrayList<Item>(a.length());
            for (int i = 0; i < a.length(); i++) {
                JSONArray x = a.getJSONArray(i);
                Item it = new Item();
                it.id = x.getString(0); it.ref = x.getString(1); it.title = x.getString(2);
                it.artist = x.getString(3); it.album = x.getString(4); it.art = x.getString(5);
                q.add(it);
            }
            queue = q;
            index = o.getInt("i");
            repeat = o.getInt("rep");
        } catch (Exception e) { Log.w("Surco", e); }
    }

    void open(int i, int at, boolean play) {
        index = i;
        Item it = current();
        release();
        if (it == null) return;
        pendingSeek = at;
        lastDuration = 0;
        wantPlay = play && focus();
        // Una emisora en pausa no descarga nada: se conecta de nuevo al reproducir.
        if (remote() && !wantPlay) { changed(); return; }
        final MediaPlayer p = new MediaPlayer();
        mp = p;
        try {
            p.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build());
            p.setWakeMode(ctx, PowerManager.PARTIAL_WAKE_LOCK);
            p.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                @Override public void onPrepared(MediaPlayer x) {
                    if (x != mp) return;
                    ready = true; lastDuration = Math.max(0, x.getDuration());
                    if (pendingSeek > 0) x.seekTo(pendingSeek);
                    if (wantPlay) { x.start(); applySpeed(); errors = 0; }
                    pendingSeek = 0;
                    changed();
                }
            });
            p.setOnSeekCompleteListener(new MediaPlayer.OnSeekCompleteListener() {
                @Override public void onSeekComplete(MediaPlayer x) { if (x == mp) publish(); }
            });
            p.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                @Override public void onCompletion(MediaPlayer x) { if (x == mp && ready) finished(); }
            });
            p.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                @Override public boolean onError(MediaPlayer x, int a, int b) { if (x == mp) failed(); return true; }
            });
            if (remote()) p.setDataSource(it.ref.substring(2)); else p.setDataSource(ctx, uri(ctx, it.ref));
            p.prepareAsync();
        } catch (Exception e) {
            Log.w("Surco", e);
            main.post(new Runnable() { public void run() { if (p == mp) failed(); } });
        }
        changed();
    }

    static Uri uri(Context c, String ref) {
        if (ref.startsWith("c:")) return Uri.parse(ref.substring(2));
        return Uri.fromFile(new File(new File(c.getFilesDir(), "music"), new File(ref.substring(2)).getName()));
    }

    private void finished() {
        if (radio()) { final int i = index; final MediaPlayer m = mp;
            main.postDelayed(new Runnable() { public void run() { if (m == mp && i == index && wantPlay) open(i, 0, true); } }, 2500); return; }
        if (stopAfter) {
            stopAfter = false;
            moveTo(index + 1 < queue.size() ? index + 1 : index, false);
            emit("sleep");
        } else if (repeat == 2) { mp.seekTo(0); mp.start(); publish(); }
        else if (index + 1 < queue.size()) moveTo(index + 1, true);
        else moveTo(0, repeat == 1);
    }

    private void failed() {
        boolean was = wantPlay && !remote();
        release(); wantPlay = false;
        emit("err");
        if (was && ++errors < 3 && index + 1 < queue.size()) moveTo(index + 1, true); else changed();
    }

    /** Cambio de canción decidido aquí (fin de pista, notificación, audífonos): se avisa a la pantalla. */
    private void moveTo(int i, boolean play) { open(i, 0, play); emit("track"); }

    void skip(int d) {
        if (queue.isEmpty()) return;
        if (podcast()) { seek(Math.max(0, position() + (d < 0 ? -15000 : 30000))); return; }
        if (d < 0 && position() > 3000) { seek(0); return; }
        moveTo((index + d + queue.size()) % queue.size(), wantPlay);
    }

    void resume() {
        if (current() == null) return;
        if (mp == null) { open(index, pendingSeek, true); return; }
        if (!focus()) return;
        wantPlay = true;
        if (ready) { mp.start(); applySpeed(); }
        changed();
    }

    void pause() {
        resumeOnFocus = false;
        wantPlay = false;
        if (radio()) release(); else if (mp != null && ready && mp.isPlaying()) mp.pause();
        changed();
    }

    void seek(int ms) {
        if (mp != null && ready) mp.seekTo(ms); else pendingSeek = ms;
        publish();
    }

    int position() {
        try { return mp != null && ready ? mp.getCurrentPosition() : pendingSeek; } catch (IllegalStateException e) { return 0; }
    }

    void sleep(int ms) {
        main.removeCallbacks(sleepTask);
        stopAfter = ms < 0;
        if (ms > 0) main.postDelayed(sleepTask, ms);
    }

    void stop() {
        release(); wantPlay = false; queue = new ArrayList<Item>(); index = -1;
        am.abandonAudioFocus(this);
        changed();
        ctx.stopService(new Intent(ctx, PlayerService.class));
    }

    private void release() {
        ready = false;
        if (mp != null) { MediaPlayer old = mp; mp = null; old.release(); }
    }

    private boolean focus() {
        return am.requestAudioFocus(this, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
    }

    @Override public void onAudioFocusChange(int f) {
        if (f == AudioManager.AUDIOFOCUS_GAIN) {
            if (mp != null) mp.setVolume(1, 1);
            if (resumeOnFocus) { resumeOnFocus = false; resume(); }
        } else if (f == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) {
            if (mp != null) mp.setVolume(.3f, .3f);
        } else {
            boolean r = f == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT && wantPlay;
            pause();
            resumeOnFocus = r;
        }
    }

    private void changed() {
        if (wantPlay && remote()) { if (!wifi.isHeld()) wifi.acquire(); } else if (wifi.isHeld()) wifi.release();
        if (wantPlay != noisyOn) {
            if (wantPlay) ctx.registerReceiver(noisy, new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY));
            else ctx.unregisterReceiver(noisy);
            noisyOn = wantPlay;
        }
        Item it = current();
        String a = it == null ? "" : it.art;
        if (!a.equals(artId)) {
            artId = a;
            art = a.isEmpty() ? null : BitmapFactory.decodeFile(new File(new File(ctx.getFilesDir(), "art"), new File(a).getName()).getPath());
        }
        if (it != null) {
            MediaMetadata.Builder b = new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, it.title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, it.artist)
                .putString(MediaMetadata.METADATA_KEY_ALBUM, it.album)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, lastDuration > 0 ? lastDuration : -1);
            if (art != null) b.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, art);
            session.setMetadata(b.build());
        }
        publish();
        PlayerService.update(ctx, this);
        emit("st");
    }

    private void publish() {
        session.setPlaybackState(new PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
                | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS | PlaybackState.ACTION_SEEK_TO)
            .setState(wantPlay ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED, position(), wantPlay && ready ? (podcast() ? speed : 1f) : 0f).build());
        session.setActive(current() != null);
    }

    JSONObject state(boolean full) {
        JSONObject o = new JSONObject();
        try {
            Item it = current();
            o.put("i", index).put("id", it == null ? "" : it.id).put("playing", wantPlay).put("dur", lastDuration).put("rep", repeat);
            if (full) {
                JSONArray a = new JSONArray();
                for (Item x : queue) a.put(x.id);
                o.put("ids", a);
            }
        } catch (Exception e) { Log.w("Surco", e); }
        return o;
    }

    private void emit(String type) { if (listener != null) listener.event(type, state(false)); }
}
