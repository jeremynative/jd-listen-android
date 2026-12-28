package jd.listen;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaDataSource;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import java.io.IOException;

/**
 * Plays the audio the page hands over. The web view cannot do this next to music: it always takes the phone's sound for itself.
 * Every method may be called from the page's thread; what happens to the sound is told on the main one.
 */
final class Voice implements AudioManager.OnAudioFocusChangeListener {
    interface Ear {
        void heard(String what);
    }

    /** Music from other apps: "together" as loud as it was, "quieter" (its player may pause instead), or "stop". */
    private static volatile String music = "together";

    private static final AudioAttributes KIND = new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AudioManager sound;
    private final Ear ear;
    private final Runnable again = this::askAgain;
    private AudioManager.OnModeChangedListener calls;
    private MediaPlayer player;
    private AudioFocusRequest held;
    private float speed = 1;
    private boolean running, resume;

    Voice(Context c, Ear ear) {
        sound = c.getSystemService(AudioManager.class);
        this.ear = ear;
        // Playing along at full volume asks nothing of the phone, so nobody would say that a call came in.
        if (Build.VERSION.SDK_INT >= 31) {
            calls = mode -> {
                if (!music.equals("together")) return;
                if (mode == AudioManager.MODE_NORMAL) comeBack();
                else interrupt();
            };
            sound.addOnModeChangedListener(main::post, calls);
        }
    }

    /** The app closes: without this the phone would hold on to the old screen and go on telling it about calls. */
    synchronized void close() {
        unload();
        main.removeCallbacksAndMessages(null);
        letGo();
        if (Build.VERSION.SDK_INT >= 31 && calls != null) sound.removeOnModeChangedListener(calls);
        calls = null;
    }

    synchronized void music(String how) {
        if (how.equals(music) && (held != null || !running)) return;
        music = how;
        if (running) {
            letGo();
            ask();
        }
    }

    synchronized boolean load(byte[] mp3) {
        unload();
        MediaPlayer p = new MediaPlayer();
        try {
            p.setAudioAttributes(KIND);
            p.setDataSource(new Bytes(mp3));
            p.setOnCompletionListener(x -> ended(p));
            p.setOnSeekCompleteListener(x -> {
                if (p == player) ear.heard("seeked");
            });
            p.setOnErrorListener((x, what, extra) -> {
                if (p == player) {
                    unload();
                    ear.heard("error");
                }
                return true;
            });
            p.prepare();
        } catch (IOException | IllegalStateException e) {
            p.release();
            return false;
        }
        player = p;
        return true;
    }

    synchronized boolean start() {
        if (player == null || !ask()) return false;
        resume = false;
        go();
        return true;
    }

    synchronized void stop() {
        resume = false;
        if (running) player.pause();
        running = false;
        letGo();
    }

    synchronized void seek(double seconds) {
        if (player != null) player.seekTo(Math.max(0, Math.round(seconds * 1000)), MediaPlayer.SEEK_CLOSEST);
    }

    synchronized void speed(double v) {
        speed = (float) v;
        if (running) player.setPlaybackParams(new PlaybackParams().setSpeed(speed));
    }

    synchronized double at() {
        return player == null ? 0 : player.getCurrentPosition() / 1000.0;
    }

    synchronized void unload() {
        if (player != null) player.release();
        player = null;
        running = resume = false;
        // The next part of the book follows at once: only then does the music come up again.
        main.postDelayed(this::letGoIfQuiet, 3000);
    }

    private void go() {
        player.setVolume(1, 1);
        player.start();
        player.setPlaybackParams(new PlaybackParams().setSpeed(speed));
        running = true;
    }

    private void ended(MediaPlayer p) {
        synchronized (this) {
            if (p != player) return;
            running = false;
            main.postDelayed(this::letGoIfQuiet, 3000);
        }
        ear.heard("ended");
    }

    // ---------- sharing the phone's sound ----------
    private boolean ask() {
        main.removeCallbacks(again);
        if (music.equals("together")) return sound.getMode() == AudioManager.MODE_NORMAL;
        if (held != null) return true;
        AudioFocusRequest r = new AudioFocusRequest.Builder(music.equals("stop") ? AudioManager.AUDIOFOCUS_GAIN : AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(KIND).setWillPauseWhenDucked(true).setOnAudioFocusChangeListener(this, main).build();
        if (sound.requestAudioFocus(r) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return false;
        held = r;
        return true;
    }

    private synchronized void askAgain() {
        if (running) ask();
    }

    private void letGo() {
        main.removeCallbacks(again);
        if (held != null) sound.abandonAudioFocusRequest(held);
        held = null;
    }

    private synchronized void letGoIfQuiet() {
        if (!running && !resume) letGo();
    }

    @Override
    public void onAudioFocusChange(int change) {
        if (change == AudioManager.AUDIOFOCUS_GAIN) comeBack();
        else if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) {
            synchronized (this) {
                if (running) player.setVolume(0.3f, 0.3f);
            }
        } else if (change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) interrupt();
        else if (change == AudioManager.AUDIOFOCUS_LOSS) {
            synchronized (this) {
                held = null;
                resume = false;
                if (!music.equals("stop")) { // music was started: let it begin, then have it quieter again
                    if (running) main.postDelayed(again, 1500);
                    return;
                }
                if (!running) return;
                player.pause();
                running = false;
            }
            ear.heard("lost");
        }
    }

    /** A call or an alarm: wait for it to end. */
    private void interrupt() {
        synchronized (this) {
            if (!running) return;
            player.pause();
            running = false;
            resume = true;
        }
        ear.heard("lost");
    }

    private void comeBack() {
        synchronized (this) {
            if (running) player.setVolume(1, 1);
            if (!resume || player == null) return;
            resume = false;
            go();
        }
        ear.heard("back");
    }

    private static final class Bytes extends MediaDataSource {
        private final byte[] all;

        Bytes(byte[] all) {
            this.all = all;
        }

        @Override
        public int readAt(long from, byte[] to, int offset, int size) {
            if (from >= all.length) return -1;
            int n = (int) Math.min(size, all.length - from);
            System.arraycopy(all, (int) from, to, offset, n);
            return n;
        }

        @Override
        public long getSize() {
            return all.length;
        }

        @Override
        public void close() {
        }
    }
}
