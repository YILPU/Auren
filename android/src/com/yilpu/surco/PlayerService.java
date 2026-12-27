package com.yilpu.surco;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.IBinder;
import android.util.Log;

/** Mantiene viva la reproducción en segundo plano y muestra los controles en la pantalla de bloqueo. */
public final class PlayerService extends Service {
    private static final String CHANNEL = "play";
    private static final int ID = 1;
    private static PlayerService self;
    private final Handler h = new Handler();
    private final Runnable idle = new Runnable() { public void run() { stopForeground(true); stopSelf(); } };

    static void update(Context c, Player p) {
        if (self != null) self.show(p);
        else if (p.playing()) {
            // startForegroundService es de API 26; se compila contra la 23, por eso va por reflexión.
            try { Context.class.getMethod("startForegroundService", Intent.class).invoke(c, new Intent(c, PlayerService.class)); }
            catch (Exception e) { Log.w("Surco", e); }
        }
    }

    @Override public void onCreate() {
        super.onCreate();
        self = this;
        try {
            Class<?> k = Class.forName("android.app.NotificationChannel");
            Object ch = k.getConstructor(String.class, CharSequence.class, int.class).newInstance(CHANNEL, "Reproducción", 2);
            NotificationManager.class.getMethod("createNotificationChannel", k).invoke(getSystemService(NOTIFICATION_SERVICE), ch);
        } catch (Exception e) { Log.w("Surco", e); }
        // Siempre hay que mostrar la notificación tras startForegroundService, incluso si ya se pausó.
        show(Player.get(this));
    }

    @Override public int onStartCommand(Intent i, int flags, int id) {
        Player p = Player.get(this);
        String a = i == null ? null : i.getAction();
        if ("prev".equals(a)) p.skip(-1);
        else if ("next".equals(a)) p.skip(1);
        else if ("toggle".equals(a)) { if (p.playing()) p.pause(); else p.resume(); }
        else show(p);
        return START_NOT_STICKY;
    }

    private void show(Player p) {
        startForeground(ID, build(p));
        h.removeCallbacks(idle);
        if (!p.playing()) h.postDelayed(idle, 15 * 60 * 1000);
    }

    private Notification.Action action(int icon, String title, String a) {
        PendingIntent pi = PendingIntent.getService(this, a.hashCode(), new Intent(this, PlayerService.class).setAction(a),
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(this, icon), title, pi).build();
    }

    private Notification build(Player p) {
        Notification.Builder b;
        try { b = Notification.Builder.class.getConstructor(Context.class, String.class).newInstance(this, CHANNEL); }
        catch (Exception e) { b = new Notification.Builder(this); }
        Player.Item it = p.current();
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class),
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        b.setSmallIcon(R.drawable.ic_note).setContentTitle(it == null ? "Auren" : it.title).setContentText(it == null ? "" : it.artist)
            .setContentIntent(open).setShowWhen(false).setVisibility(Notification.VISIBILITY_PUBLIC).setOngoing(p.playing())
            .addAction(action(R.drawable.ic_prev, "Anterior", "prev"))
            .addAction(p.playing() ? action(R.drawable.ic_pause, "Pausar", "toggle") : action(R.drawable.ic_play, "Reproducir", "toggle"))
            .addAction(action(R.drawable.ic_next, "Siguiente", "next"))
            .setStyle(new Notification.MediaStyle().setMediaSession(p.session.getSessionToken()).setShowActionsInCompactView(0, 1, 2));
        if (p.artwork() != null) b.setLargeIcon(p.artwork());
        return b.build();
    }

    @Override public void onTaskRemoved(Intent i) { if (!Player.get(this).playing()) { stopForeground(true); stopSelf(); } }
    @Override public void onDestroy() { h.removeCallbacks(idle); self = null; super.onDestroy(); }
    @Override public IBinder onBind(Intent i) { return null; }
}
