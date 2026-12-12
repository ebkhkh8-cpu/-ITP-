package com.example.p2pmsg.call;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.media.audiofx.AcousticEchoCanceler;
import android.media.audiofx.NoiseSuppressor;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import com.example.p2pmsg.net.Peer;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Голосовые звонки: PCM 16 кГц, кадры по 20 мс, каждый кадр шифруется тем же ключом сессии (AES-GCM).
 * Все публичные методы, кроме onAudio, вызываются из главного потока.
 */
public final class CallManager {
    public enum State { IDLE, OUTGOING, INCOMING, ACTIVE }

    public interface Listener {
        void onCallChanged();
        void onCallError(String message);
    }

    private static final int RATE = 16000;
    private static final int FRAME_BYTES = 640; // 20 мс, 16 бит, моно
    private static final long RING_TIMEOUT_MS = 45_000;

    private final Context ctx;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AudioManager am;
    private final BlockingQueue<byte[]> playQ = new ArrayBlockingQueue<>(10);

    private volatile State state = State.IDLE;
    private volatile Peer peer;
    private volatile boolean muted;
    private volatile boolean running;
    private boolean speaker;
    private long activeSince;
    private int savedMode = AudioManager.MODE_NORMAL;

    private AudioRecord rec;
    private AudioTrack track;
    private AcousticEchoCanceler aec;
    private NoiseSuppressor ns;
    private Thread capThread, playThread;

    private final Runnable ringTimeout = this::hangup;

    public CallManager(Context ctx, Listener l) {
        this.ctx = ctx.getApplicationContext();
        this.listener = l;
        this.am = (AudioManager) this.ctx.getSystemService(Context.AUDIO_SERVICE);
    }

    public State state() { return state; }
    public Peer peer() { return peer; }
    public boolean isMuted() { return muted; }
    public boolean isSpeaker() { return speaker; }
    public int seconds() {
        return state == State.ACTIVE ? (int) ((SystemClock.elapsedRealtime() - activeSince) / 1000) : 0;
    }

    public void call(Peer p) {
        if (state != State.IDLE || p == null) return;
        if (!p.sendCtrl(Peer.T_CALL_INVITE)) {
            listener.onCallError("Не удалось позвонить");
            return;
        }
        peer = p;
        state = State.OUTGOING;
        main.postDelayed(ringTimeout, RING_TIMEOUT_MS);
        listener.onCallChanged();
    }

    public void accept() {
        if (state != State.INCOMING || peer == null) return;
        peer.sendCtrl(Peer.T_CALL_ACCEPT);
        startActive();
    }

    public void hangup() {
        if (state == State.IDLE) return;
        Peer p = peer;
        if (p != null) p.sendCtrl(Peer.T_CALL_END);
        finish();
    }

    public void toggleMute() { muted = !muted; }

    public void toggleSpeaker() {
        speaker = !speaker;
        applySpeaker();
    }

    public void onRemote(Peer p, byte type) {
        switch (type) {
            case Peer.T_CALL_INVITE:
                if (state != State.IDLE) {
                    p.sendCtrl(Peer.T_CALL_END); // занято
                    return;
                }
                peer = p;
                state = State.INCOMING;
                main.postDelayed(ringTimeout, RING_TIMEOUT_MS);
                listener.onCallChanged();
                break;
            case Peer.T_CALL_ACCEPT:
                if (state == State.OUTGOING && p == peer) startActive();
                break;
            case Peer.T_CALL_END:
                if (state != State.IDLE && p == peer) finish();
                break;
            default:
                break;
        }
    }

    public void onPeerLeft(Peer p) {
        if (state != State.IDLE && p == peer) finish();
    }

    /** Вызывается из сетевого потока. */
    public void onAudio(Peer p, byte[] pcm) {
        if (state != State.ACTIVE || p != peer) return;
        if (!playQ.offer(pcm)) {
            playQ.poll(); // сбрасываем самый старый кадр, чтобы не копить задержку
            playQ.offer(pcm);
        }
    }

    public void release() {
        main.removeCallbacks(ringTimeout);
        if (state != State.IDLE) hangup();
    }

    private void startActive() {
        main.removeCallbacks(ringTimeout);
        state = State.ACTIVE;
        activeSince = SystemClock.elapsedRealtime();
        savedMode = am.getMode();
        am.setMode(AudioManager.MODE_IN_COMMUNICATION);
        applySpeaker();
        try {
            startAudio();
        } catch (RuntimeException e) {
            listener.onCallError("Нет доступа к микрофону или звуку");
            hangup();
            return;
        }
        listener.onCallChanged();
    }

    private void finish() {
        main.removeCallbacks(ringTimeout);
        stopAudio();
        if (state == State.ACTIVE) {
            am.setSpeakerphoneOn(false);
            am.setMode(savedMode);
        }
        state = State.IDLE;
        peer = null;
        muted = false;
        speaker = false;
        playQ.clear();
        listener.onCallChanged();
    }

    @SuppressWarnings("deprecation")
    private void applySpeaker() {
        am.setSpeakerphoneOn(speaker);
    }

    private void startAudio() {
        int recMin = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        rec = new AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                Math.max(recMin, FRAME_BYTES * 4));
        if (rec.getState() != AudioRecord.STATE_INITIALIZED) {
            rec.release();
            rec = null;
            throw new IllegalStateException("record");
        }
        if (AcousticEchoCanceler.isAvailable()) {
            aec = AcousticEchoCanceler.create(rec.getAudioSessionId());
            if (aec != null) aec.setEnabled(true);
        }
        if (NoiseSuppressor.isAvailable()) {
            ns = NoiseSuppressor.create(rec.getAudioSessionId());
            if (ns != null) ns.setEnabled(true);
        }
        int trMin = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
        track = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(new AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(Math.max(trMin, FRAME_BYTES * 4))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build();
        playQ.clear();
        running = true;
        final AudioRecord r = rec;
        final AudioTrack t = track;
        r.startRecording();
        t.play();

        capThread = new Thread(() -> {
            byte[] buf = new byte[FRAME_BYTES];
            while (running) {
                int got = 0;
                while (got < FRAME_BYTES && running) {
                    int n = r.read(buf, got, FRAME_BYTES - got);
                    if (n <= 0) { got = -1; break; }
                    got += n;
                }
                if (got != FRAME_BYTES) break;
                Peer p = peer;
                if (!muted && p != null) p.sendAudio(buf);
            }
        }, "call-capture");
        playThread = new Thread(() -> {
            while (running) {
                try {
                    byte[] b = playQ.poll(100, TimeUnit.MILLISECONDS);
                    if (b != null) t.write(b, 0, b.length);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "call-play");
        capThread.start();
        playThread.start();
    }

    private void stopAudio() {
        running = false;
        try { if (rec != null) rec.stop(); } catch (RuntimeException ignored) {}
        try { if (track != null) track.stop(); } catch (RuntimeException ignored) {}
        if (playThread != null) playThread.interrupt();
        try { if (capThread != null) capThread.join(300); } catch (InterruptedException ignored) {}
        try { if (playThread != null) playThread.join(300); } catch (InterruptedException ignored) {}
        if (aec != null) { aec.release(); aec = null; }
        if (ns != null) { ns.release(); ns = null; }
        if (rec != null) { rec.release(); rec = null; }
        if (track != null) { track.release(); track = null; }
        capThread = null;
        playThread = null;
    }
}
