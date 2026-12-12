package com.example.p2pmsg.net;

import android.content.Context;
import com.example.p2pmsg.crypto.CryptoUtil;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.security.KeyPair;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/** Узел сети: принимает и устанавливает соединения, ведёт список собеседников онлайн. */
public final class Node implements Peer.Listener {

    public interface Events {
        void onPeersChanged();
        void onText(Peer p, Msg m);
        void onCall(Peer p, byte type);
        void onAudio(Peer p, byte[] pcm);
        void onPeerLeft(Peer p);
    }

    private final Set<Peer> all = ConcurrentHashMap.newKeySet();
    private final List<Peer> peers = new CopyOnWriteArrayList<>();
    private final Set<String> targets = ConcurrentHashMap.newKeySet();
    private final Map<String, List<Msg>> histories = new ConcurrentHashMap<>();

    private KeyPair identity;
    private String myPub;
    private String nick;
    private ServerSocket server;
    private Discovery discovery;
    private Events events;
    private volatile boolean running;

    public void start(Context ctx, String nick, Events ev) throws Exception {
        this.nick = nick;
        this.events = ev;
        identity = CryptoUtil.generateIdentity(); // ключи только в памяти
        myPub = CryptoUtil.encodePublic(identity.getPublic());
        server = new ServerSocket(0);
        running = true;
        int port = server.getLocalPort();
        Thread t = new Thread(this::acceptLoop, "accept");
        t.setDaemon(true);
        t.start();
        discovery = new Discovery(ctx, (host, p) -> {
            Thread c = new Thread(() -> connect(host, p), "connect");
            c.setDaemon(true);
            c.start();
        });
        discovery.register(port);
        discovery.discover(port);
    }

    public void stop() {
        running = false;
        if (discovery != null) discovery.stop();
        try { if (server != null) server.close(); } catch (IOException ignored) {}
        for (Peer p : all) p.close();
    }

    public List<Peer> peers() {
        return new ArrayList<>(peers);
    }

    public String safetyCode(Peer p) {
        return CryptoUtil.safetyCode(myPub, p.getPubKey());
    }

    public boolean sendText(Peer p, String text) {
        if (!p.sendText(text)) return false;
        p.history.add(new Msg(true, text));
        return true;
    }

    private void acceptLoop() {
        while (running) {
            try {
                register(server.accept(), false, null);
            } catch (IOException e) {
                if (!running) return;
            }
        }
    }

    private void connect(InetAddress host, int port) {
        String key = host.getHostAddress() + ":" + port;
        if (!running || !targets.add(key)) return;
        try {
            Socket s = new Socket();
            s.connect(new InetSocketAddress(host, port), 5000);
            register(s, true, key);
        } catch (IOException e) {
            targets.remove(key);
        }
    }

    private void register(Socket s, boolean initiator, String endpoint) {
        try {
            Peer p = new Peer(s, identity, initiator, this);
            p.endpoint = endpoint;
            all.add(p);
            p.start(nick);
        } catch (IOException e) {
            try { s.close(); } catch (IOException ignored) {}
            if (endpoint != null) targets.remove(endpoint);
        }
    }

    @Override
    public boolean onHello(Peer p) {
        if (p.getPubKey().equals(myPub)) return false;
        synchronized (this) {
            Peer old = null;
            for (Peer e : peers) {
                if (e.getPubKey().equals(p.getPubKey())) { old = e; break; }
            }
            if (old != null) {
                // Два соединения между одной парой: оставляем то, что установил участник с меньшим ключом.
                boolean smaller = myPub.compareTo(p.getPubKey()) < 0;
                if (p.initiator != smaller) return false;
                p.unread = old.unread;
                peers.remove(old);
                old.close();
            }
            p.history = histories.computeIfAbsent(p.getPubKey(), k -> new CopyOnWriteArrayList<>());
            peers.add(p);
        }
        events.onPeersChanged();
        return true;
    }

    @Override
    public void onText(Peer p, String text) {
        Msg m = new Msg(false, text);
        p.history.add(m);
        events.onText(p, m);
    }

    @Override
    public void onCall(Peer p, byte type) {
        events.onCall(p, type);
    }

    @Override
    public void onAudio(Peer p, byte[] pcm) {
        events.onAudio(p, pcm);
    }

    @Override
    public void onClosed(Peer p) {
        all.remove(p);
        if (p.endpoint != null) targets.remove(p.endpoint);
        if (peers.remove(p)) events.onPeersChanged();
        if (p.isReady()) events.onPeerLeft(p);
    }
}
