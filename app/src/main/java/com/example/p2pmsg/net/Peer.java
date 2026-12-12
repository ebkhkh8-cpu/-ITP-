package com.example.p2pmsg.net;

import com.example.p2pmsg.crypto.CryptoUtil;
import java.io.*;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import javax.crypto.SecretKey;

/**
 * Одно TCP-соединение с собеседником.
 * Строки: "HELLO <nick> <pubkey>" (открыто, только ключ и никнейм), затем "MSG <base64>" (E2E).
 */
public final class Peer {
    public interface Listener {
        void onHello(Peer p, String nick);
        void onMessage(Peer p, String text);
        void onClosed(Peer p);
    }

    private final Socket socket;
    private final BufferedReader in;
    private final PrintWriter out;
    private final Listener listener;
    private final KeyPair identity;
    private volatile SecretKey sessionKey;
    private volatile String nick = "?";

    public Peer(Socket socket, KeyPair identity, Listener listener) throws IOException {
        this.socket = socket;
        this.identity = identity;
        this.listener = listener;
        this.in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
        this.out = new PrintWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8), true);
    }

    public String getNick() { return nick; }

    public void start(String myNick) {
        sendLine("HELLO " + sanitize(myNick) + " " + CryptoUtil.encodePublic(identity.getPublic()));
        Thread t = new Thread(this::readLoop, "peer-reader");
        t.setDaemon(true);
        t.start();
    }

    private void readLoop() {
        try {
            String line;
            while ((line = in.readLine()) != null) {
                if (line.startsWith("HELLO ")) {
                    String[] parts = line.split(" ", 3);
                    if (parts.length == 3) {
                        nick = parts[1];
                        sessionKey = CryptoUtil.deriveSessionKey(
                                identity.getPrivate(), CryptoUtil.decodePublic(parts[2]));
                        listener.onHello(this, nick);
                    }
                } else if (line.startsWith("MSG ") && sessionKey != null) {
                    try {
                        listener.onMessage(this, CryptoUtil.decrypt(sessionKey, line.substring(4)));
                    } catch (Exception bad) {
                        // Подмена или битый шифротекст: отбрасываем.
                    }
                }
            }
        } catch (IOException ignored) {
            // соединение закрыто
        } finally {
            close();
        }
    }

    public boolean send(String text) {
        SecretKey k = sessionKey;
        if (k == null) return false;
        try {
            sendLine("MSG " + CryptoUtil.encrypt(k, text));
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void sendLine(String line) {
        synchronized (out) { out.println(line); }
    }

    private static String sanitize(String s) {
        String t = s.replaceAll("\\s+", "_");
        if (t.isEmpty()) return "anon";
        return t.substring(0, Math.min(t.length(), 32));
    }

    private boolean closed = false;

    public synchronized void close() {
        if (closed) return;
        closed = true;
        try { socket.close(); } catch (IOException ignored) {}
        listener.onClosed(this);
    }
}
