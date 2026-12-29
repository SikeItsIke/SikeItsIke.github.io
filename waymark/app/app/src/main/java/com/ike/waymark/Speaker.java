package com.ike.waymark;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.Build;
import android.speech.tts.TextToSpeech;
import android.speech.tts.Voice;

import com.k2fsa.sherpa.onnx.GeneratedAudio;
import com.k2fsa.sherpa.onnx.OfflineTts;
import com.k2fsa.sherpa.onnx.OfflineTtsConfig;
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig;
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Says the directions. The natural voice is a neural one that runs on the phone. Making a sentence takes it a few seconds,
 * so the next turns are made ahead of time. The phone's own voice steps in when a sentence isn't ready.
 */
final class Speaker {
    private static final AudioAttributes GUIDE = new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();
    private final Context app;
    private final File dir;
    private final AudioManager audio;
    private TextToSpeech phone;
    private boolean phoneOk;
    private final Object lock = new Object();
    private List<String> wanted = new ArrayList<>();
    private String now;
    private int voice = 1;
    private boolean closed;
    private Thread maker;
    private AudioTrack playing;
    private AudioFocusRequest focus;
    private final Map<String, GeneratedAudio> made = new LinkedHashMap<String, GeneratedAudio>(32, .75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, GeneratedAudio> e) { return size() > 24; }
    };

    Speaker(Context c) {
        app = c.getApplicationContext();
        dir = new File(c.getFilesDir(), "maps/voice");
        audio = app.getSystemService(AudioManager.class);
        String google = "com.google.android.tts";
        boolean has = false;
        try { app.getPackageManager().getPackageInfo(google, 0); has = true; } catch (android.content.pm.PackageManager.NameNotFoundException ignored) { }
        phone = new TextToSpeech(app, st -> { phoneOk = st == TextToSpeech.SUCCESS; if (phoneOk) best(); }, has ? google : null);
    }

    /** The best English voice already on the phone, instead of whichever comes first. */
    private void best() {
        try {
            phone.setLanguage(Locale.US);
            phone.setAudioAttributes(GUIDE);
            Set<Voice> all = phone.getVoices();
            Voice pick = null;
            if (all != null) for (Voice v : all) {
                if (!Locale.US.equals(v.getLocale()) || v.isNetworkConnectionRequired() || v.getFeatures() != null && v.getFeatures().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)) continue;
                if (pick == null || v.getQuality() > pick.getQuality()) pick = v;
            }
            Voice cur = phone.getVoice();
            if (pick != null && (cur == null || pick.getQuality() > cur.getQuality())) phone.setVoice(pick);
        } catch (RuntimeException ignored) { }
    }

    boolean natural() { return voice >= 0 && Build.SUPPORTED_64_BIT_ABIS.length > 0 && new File(dir, "model.int8.onnx").exists(); }
    static boolean possible() { return Build.SUPPORTED_64_BIT_ABIS.length > 0; }

    /** -1 is the phone's own voice, the others are speakers of the natural one. */
    void choose(int v) { synchronized (lock) { voice = v; } }

    private String key(String t) { return voice + "|" + t; }

    /** The sentences coming up, soonest first. */
    void prepare(List<String> t) {
        if (!natural()) return;
        synchronized (lock) { wanted = new ArrayList<>(t); wake(); }
    }

    /** patient: wait for the natural voice, as when trying it out. */
    void say(String t, boolean patient) {
        GeneratedAudio a = null;
        if (natural()) synchronized (lock) {
            a = made.get(key(t));
            if (a == null && patient) { now = t; wake(); return; }
        }
        if (a != null) { play(a); return; }
        hush();
        if (phoneOk) phone.speak(t, TextToSpeech.QUEUE_FLUSH, null, "w");
    }

    void hush() {
        synchronized (lock) { now = null; }
        if (phoneOk) phone.stop();
        quiet();
    }

    private synchronized void quiet() {
        if (playing != null) { try { playing.pause(); playing.flush(); } catch (IllegalStateException ignored) { } playing.release(); playing = null; }
        if (focus != null) { audio.abandonAudioFocusRequest(focus); focus = null; }
    }

    private synchronized void play(GeneratedAudio a) {
        if (phoneOk) phone.stop();
        quiet();
        float[] s = a.getSamples();
        if (s.length == 0) return;
        AudioTrack t = new AudioTrack.Builder().setAudioAttributes(GUIDE)
                .setAudioFormat(new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setSampleRate(a.getSampleRate()).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(s.length * 4).build();
        t.write(s, 0, s.length, AudioTrack.WRITE_BLOCKING);
        // Music gets quieter while a turn is read out
        focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(GUIDE).build();
        audio.requestAudioFocus(focus);
        t.setNotificationMarkerPosition(s.length - 1);
        t.setPlaybackPositionUpdateListener(new AudioTrack.OnPlaybackPositionUpdateListener() {
            @Override public void onMarkerReached(AudioTrack x) { synchronized (Speaker.this) { if (playing == x) quiet(); } }
            @Override public void onPeriodicNotification(AudioTrack x) { }
        }, new android.os.Handler(android.os.Looper.getMainLooper()));
        playing = t;
        t.play();
    }

    private void wake() {
        if (maker == null) { maker = new Thread(this::work, "voice"); maker.setPriority(Thread.NORM_PRIORITY - 1); maker.start(); }
        lock.notifyAll();
    }

    private void work() {
        OfflineTts tts = null;
        try {
            while (true) {
                String t = null, k;
                boolean speak = false;
                int v;
                synchronized (lock) {
                    long until = System.currentTimeMillis() + 90000;
                    while (true) {
                        if (closed) { maker = null; return; }
                        if (now != null) { t = now; now = null; speak = true; break; }
                        for (String w : wanted) if (!made.containsKey(key(w))) { t = w; break; }
                        if (t != null) break;
                        long left = until - System.currentTimeMillis();
                        // The voice takes a lot of memory, so it is let go when nothing has been needed for a while.
                        if (left <= 0) { maker = null; return; }
                        lock.wait(left);
                    }
                    v = Math.max(0, voice);
                    k = key(t);
                }
                GeneratedAudio a;
                synchronized (lock) { a = made.get(k); }
                if (a == null) {
                    if (tts == null) tts = load();
                    long t0 = System.currentTimeMillis();
                    a = tts.generate(t, v, 1f);
                    android.util.Log.i("waymark", "voice made " + a.getSamples().length * 1000L / Math.max(1, a.getSampleRate()) + " ms in " + (System.currentTimeMillis() - t0));
                    synchronized (lock) { made.put(k, a); }
                }
                if (speak) play(a);
            }
        } catch (InterruptedException | RuntimeException | LinkageError | OutOfMemoryError e) {
            android.util.Log.w("waymark", "voice: " + e);
            synchronized (lock) { maker = null; wanted = new ArrayList<>(); }
        } finally {
            if (tts != null) tts.release();
        }
    }

    private OfflineTts load() {
        OfflineTtsKokoroModelConfig k = new OfflineTtsKokoroModelConfig();
        k.setModel(new File(dir, "model.int8.onnx").getPath());
        k.setVoices(new File(dir, "voices.bin").getPath());
        k.setTokens(new File(dir, "tokens.txt").getPath());
        k.setDataDir(new File(dir, "espeak-ng-data").getPath());
        k.setLang("en-us");
        OfflineTtsModelConfig m = new OfflineTtsModelConfig();
        m.setKokoro(k);
        m.setNumThreads(Math.max(2, Math.min(4, Runtime.getRuntime().availableProcessors() / 2)));
        OfflineTtsConfig c = new OfflineTtsConfig();
        c.setModel(m);
        return new OfflineTts(null, c);
    }

    void close() {
        hush();
        synchronized (lock) { closed = true; lock.notifyAll(); }
        phone.shutdown();
    }
}
