package jd.listen;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.Icon;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.KeyEvent;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLConnection;
import org.json.JSONException;
import org.json.JSONObject;

/** Keeps a book playing with the screen off, with its buttons on the lock screen, the headset and the car. */
public class PlayService extends Service {
    private static final String CHANNEL = "playing";
    static PlayService on;
    private static JSONObject last;

    /** From the page: what plays now, or an empty object when the book is closed. */
    static void update(MainActivity from, String json) {
        try {
            JSONObject j = new JSONObject(json);
            last = j.has("title") ? j : null;
        } catch (JSONException e) {
            return;
        }
        if (last == null) from.stopService(new Intent(from, PlayService.class));
        else if (on != null) on.show();
        else if (last.optBoolean("playing")) {
            try {
                from.startForegroundService(new Intent(from, PlayService.class));
            } catch (IllegalStateException e) {
                // Android did not allow it from the background; the next press in the app does it.
            }
        }
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable tooLong = this::stopSelf;
    private MediaSession session;
    private PowerManager.WakeLock awake;
    private String art = "", shown = "";
    private Bitmap cover;
    private double at;
    private long when, tried;

    private final BroadcastReceiver unplugged = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            press("pause", 0);
        }
    };

    private static void press(String what, double value) {
        if (MainActivity.open != null) MainActivity.open.call(what, value);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        on = this;
        NotificationChannel ch = new NotificationChannel(CHANNEL, "Now playing", NotificationManager.IMPORTANCE_LOW);
        ch.setShowBadge(false);
        getSystemService(NotificationManager.class).createNotificationChannel(ch);
        awake = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "jd.listen:playing");
        awake.setReferenceCounted(false);
        registerReceiver(unplugged, new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY));
        session = new MediaSession(this, "JD Listen");
        session.setCallback(new MediaSession.Callback() {
            @Override
            public void onPlay() {
                press("play", 0);
            }

            @Override
            public void onPause() {
                press("pause", 0);
            }

            @Override
            public void onStop() {
                press("pause", 0);
            }

            @Override
            public void onSeekTo(long ms) {
                press("seek", ms / 1000.0);
            }

            @Override
            public void onRewind() {
                press("back", 0);
            }

            @Override
            public void onFastForward() {
                press("forward", 0);
            }

            @Override
            public void onCustomAction(String a, Bundle b) {
                press(a, 0);
            }

            @Override
            public boolean onMediaButtonEvent(Intent i) {
                KeyEvent k = i.getParcelableExtra(Intent.EXTRA_KEY_EVENT);
                int c = k == null ? 0 : k.getKeyCode();
                if (c != KeyEvent.KEYCODE_MEDIA_NEXT && c != KeyEvent.KEYCODE_MEDIA_PREVIOUS) return super.onMediaButtonEvent(i);
                if (k.getAction() == KeyEvent.ACTION_DOWN) press(c == KeyEvent.KEYCODE_MEDIA_NEXT ? "forward" : "back", 0);
                return true;
            }
        });
        session.setSessionActivity(PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE));
        session.setActive(true);
    }

    @Override
    public int onStartCommand(Intent i, int flags, int id) {
        String a = i == null ? null : i.getAction();
        if (a != null) press(a, 0);
        show();
        return START_NOT_STICKY;
    }

    private void show() {
        JSONObject j = last;
        boolean playing = j != null && j.optBoolean("playing");
        String title = j == null ? "JD Listen" : j.optString("title"), author = j == null ? "" : j.optString("author");
        double pos = j == null ? 0 : j.optDouble("position", 0), total = j == null ? 0 : j.optDouble("duration", 0), speed = j == null ? 1 : j.optDouble("speed", 1);
        fetch(j == null ? "" : j.optString("cover"));
        String now = title + '|' + author + '|' + playing + '|' + Math.round(total) + '|' + speed + '|' + (cover != null);
        double expected = at + (playing ? (SystemClock.elapsedRealtime() - when) / 1000.0 * speed : 0);
        if (now.equals(shown) && Math.abs(expected - pos) < 2.5) return; // the page reports every two seconds
        shown = now;
        at = pos;
        when = SystemClock.elapsedRealtime();
        MediaMetadata.Builder m = new MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, title).putString(MediaMetadata.METADATA_KEY_ARTIST, author).putLong(MediaMetadata.METADATA_KEY_DURATION, (long) (total * 1000));
        if (cover != null) m.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, cover);
        session.setMetadata(m.build());
        session.setPlaybackState(new PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_SEEK_TO | PlaybackState.ACTION_REWIND | PlaybackState.ACTION_FAST_FORWARD | PlaybackState.ACTION_STOP)
            .addCustomAction("back", "Back 15 seconds", R.drawable.back15).addCustomAction("forward", "Forward 15 seconds", R.drawable.fwd15)
            .setState(playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED, (long) (pos * 1000), (float) speed).build());
        Notification n = new Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.note).setLargeIcon(cover).setContentTitle(title).setContentText(author).setOngoing(playing)
            .setVisibility(Notification.VISIBILITY_PUBLIC).setContentIntent(PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE))
            .addAction(button("back", R.drawable.back15, "Back 15 seconds")).addAction(button("toggle", playing ? R.drawable.pause : R.drawable.play, playing ? "Pause" : "Play")).addAction(button("forward", R.drawable.fwd15, "Forward 15 seconds"))
            .setStyle(new Notification.MediaStyle().setMediaSession(session.getSessionToken()).setShowActionsInCompactView(0, 1, 2)).build();
        startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        main.removeCallbacks(tooLong);
        if (playing) awake.acquire(12 * 3600_000L);
        else {
            awake.acquire(10 * 60_000L); // the ring or the headset may press play again soon
            main.postDelayed(tooLong, 45 * 60_000L); // paused and forgotten
        }
    }

    private Notification.Action button(String a, int icon, String label) {
        Intent i = new Intent(this, PlayService.class).setAction(a);
        return new Notification.Action.Builder(Icon.createWithResource(this, icon), label, PendingIntent.getService(this, 0, i, PendingIntent.FLAG_IMMUTABLE)).build();
    }

    private void fetch(String path) {
        // A cover that did not come (the PC was away for a moment) is asked for again after a minute.
        if (path.equals(art) && (cover != null || path.isEmpty() || SystemClock.elapsedRealtime() - tried < 60_000)) return;
        tried = SystemClock.elapsedRealtime();
        art = path;
        cover = null;
        if (path.isEmpty() || MainActivity.open == null) return;
        String url = MainActivity.open.server() + path;
        new Thread(() -> {
            Bitmap b = null;
            try {
                URLConnection c = new URL(url).openConnection();
                c.setConnectTimeout(8000);
                c.setReadTimeout(8000);
                try (InputStream in = c.getInputStream()) {
                    byte[] d = MainActivity.all(in);
                    BitmapFactory.Options o = new BitmapFactory.Options();
                    o.inJustDecodeBounds = true;
                    BitmapFactory.decodeByteArray(d, 0, d.length, o);
                    o.inJustDecodeBounds = false;
                    o.inSampleSize = Math.max(1, Integer.highestOneBit(Math.max(1, Math.max(o.outWidth, o.outHeight) / 512))); // big enough for the lock screen
                    b = BitmapFactory.decodeByteArray(d, 0, d.length, o);
                }
            } catch (IOException e) {
                // Out of reach: the player shows no cover.
            }
            Bitmap got = b;
            main.post(() -> {
                if (on == this && path.equals(art) && got != null) {
                    cover = got;
                    show();
                }
            });
        }).start();
    }

    @Override
    public void onTaskRemoved(Intent i) {
        stopSelf();
    }

    @Override
    public void onDestroy() {
        on = null;
        main.removeCallbacksAndMessages(null);
        unregisterReceiver(unplugged);
        if (awake.isHeld()) awake.release();
        session.release();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent i) {
        return null;
    }
}
