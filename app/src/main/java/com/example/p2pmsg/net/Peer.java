package com.example.p2pmsg.net;

import com.example.p2pmsg.crypto.CryptoUtil;
import java.io.*;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.crypto.SecretKey;

/**
 * Одно TCP-соединение с собеседником. Бинарные кадры: [тип:1][длина:4][данные].
 * HELLO (никнейм + публичный ключ) идёт открыто, всё остальное шифруется AES-256-GCM.
 */
public final class Peer {
    public static final byte T_HELLO = 1, T_MSG = 2, T_CALL_INVITE = 3, T_CALL_ACCEPT = 4,
            T_CALL_END = 5, T_AUDIO = 6;
    private static final int MAX_FRAME = 64 * 1024;

    public interface Listener {
        /** Вернуть false, чтобы отклонить соединение (например, дубликат). */
        boolean onHello(Peer p);
        void onText(Peer p, String text);
        void onCall(Peer p, byte type);
        void onAudio(Peer p, byte[] pcm);
        void onClosed(Peer p);
    }

    private final Socket socket;
    private final DataInputStream in;
    private final DataOutputStream out;
    private final Listener listener;
    private final KeyPair identity;
    private final String myPub;
    private boolean closed;

    public final boolean initiator;
    public volatile String endpoint;
    private volatile String nick = "?";
    private volatile String pubKey;
    private volatile SecretKey sessionKey;
    private volatile boolean ready;
    public volatile List<Msg> history = new CopyOnWriteArrayList<>();
    public volatile int unread;

    public Peer(Socket socket, KeyPair identity, boolean initiator, Listener listener) throws IOException {
        this.socket = socket;
        this.identity = identity;
        this.initiator = initiator;
        this.listener = listener;
        this.myPub = CryptoUtil.encodePublic(identity.getPublic());
        socket.setTcpNoDelay(true);
        this.in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));
        this.out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));
    }

    public String getNick() { return nick; }
    public String getPubKey() { return pubKey; }
    public boolean isReady() { return ready; }

    public void start(String myNick) {
        try {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            DataOutputStream d = new DataOutputStream(bo);
            d.writeUTF(clean(myNick));
            d.writeUTF(myPub);
            sendFrame(T_HELLO, bo.toByteArray());
        } catch (IOException e) {
            close();
            return;
        }
        Thread t = new Thread(this::readLoop, "peer-reader");
        t.setDaemon(true);
        t.start();
    }

    private void readLoop() {
        try {
            while (true) {
                int type = in.readUnsignedByte();
                int len = in.readInt();
                if (len < 0 || len > MAX_FRAME) break;
                byte[] payload = new byte[len];
                in.readFully(payload);
                if (type == T_HELLO) {
                    if (!handleHello(payload)) break;
                    continue;
                }
                if (!ready) continue;
                byte[] plain;
                try {
                    plain = CryptoUtil.decrypt(sessionKey, payload);
                } catch (GeneralSecurityException bad) {
                    continue; // подмена или битый кадр: отбрасываем
                }
                switch (type) {
                    case T_MSG:
                        listener.onText(this, new String(plain, StandardCharsets.UTF_8));
                        break;
                    case T_CALL_INVITE:
                    case T_CALL_ACCEPT:
                    case T_CALL_END:
                        listener.onCall(this, (byte) type);
                        break;
                    case T_AUDIO:
                        listener.onAudio(this, plain);
                        break;
                    default:
                        break;
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // соединение закрыто или кривые данные
        } finally {
            close();
        }
    }

    private boolean handleHello(byte[] payload) {
        if (ready) return false;
        try {
            DataInputStream d = new DataInputStream(new ByteArrayInputStream(payload));
            String n = clean(d.readUTF());
            String pub = d.readUTF();
            SecretKey k = CryptoUtil.deriveSessionKey(identity.getPrivate(), myPub, pub);
            nick = n;
            pubKey = pub;
            sessionKey = k;
            ready = true;
            return listener.onHello(this);
        } catch (IOException | GeneralSecurityException | RuntimeException e) {
            return false;
        }
    }

    public boolean sendText(String text) {
        return sendEncrypted(T_MSG, text.getBytes(StandardCharsets.UTF_8));
    }

    public boolean sendCtrl(byte type) {
        return sendEncrypted(type, new byte[0]);
    }

    public boolean sendAudio(byte[] pcm) {
        return sendEncrypted(T_AUDIO, pcm);
    }

    private boolean sendEncrypted(byte type, byte[] plain) {
        SecretKey k = sessionKey;
        if (!ready || k == null) return false;
        try {
            return sendFrame(type, CryptoUtil.encrypt(k, plain));
        } catch (GeneralSecurityException e) {
            return false;
        }
    }

    private boolean sendFrame(byte type, byte[] payload) {
        if (payload.length > MAX_FRAME) return false;
        try {
            synchronized (out) {
                out.writeByte(type);
                out.writeInt(payload.length);
                out.write(payload);
                out.flush();
            }
            return true;
        } catch (IOException e) {
            close();
            return false;
        }
    }

    private static String clean(String s) {
        String t = s == null ? "" : s.replaceAll("\\p{Cntrl}", "").trim();
        if (t.length() > 24) t = t.substring(0, 24);
        return t.isEmpty() ? "anon" : t;
    }

    public void close() {
        synchronized (this) {
            if (closed) return;
            closed = true;
        }
        try { socket.close(); } catch (IOException ignored) {}
        listener.onClosed(this);
    }
}
