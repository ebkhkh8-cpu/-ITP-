package com.example.p2pmsg;

import android.app.Activity;
import android.os.Bundle;
import android.widget.*;
import com.example.p2pmsg.crypto.CryptoUtil;
import com.example.p2pmsg.net.Discovery;
import com.example.p2pmsg.net.Peer;
import java.net.ServerSocket;
import java.net.Socket;
import java.security.KeyPair;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

public class MainActivity extends Activity implements Peer.Listener {
    private final List<Peer> peers = new CopyOnWriteArrayList<>();
    private KeyPair identity;
    private ServerSocket server;
    private Discovery discovery;
    private EditText nickField, input;
    private TextView status, log;
    private volatile String myNick = "anon";

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.activity_main);
        nickField = findViewById(R.id.nick);
        status = findViewById(R.id.status);
        log = findViewById(R.id.log);
        input = findViewById(R.id.input);
        findViewById(R.id.send).setOnClickListener(v -> sendToAll());

        try {
            identity = CryptoUtil.generateIdentity(); // ключи только в памяти, на диск не пишутся
            server = new ServerSocket(0);
        } catch (Exception e) {
            status.setText("Ошибка запуска: " + e.getMessage());
            return;
        }
        int port = server.getLocalPort();
        myNick = nickField.getText().toString().trim();
        if (myNick.isEmpty()) myNick = "anon";

        new Thread(this::acceptLoop, "accept").start();
        discovery = new Discovery(this, (host, p) -> new Thread(() -> connect(host, p)).start());
        discovery.register(port);
        discovery.discover(port);
        status.setText("Ищу собеседников в Wi-Fi...");
    }

    private void acceptLoop() {
        while (!server.isClosed()) {
            try {
                addPeer(server.accept());
            } catch (Exception e) {
                return;
            }
        }
    }

    private void connect(String host, int p) {
        try {
            addPeer(new Socket(host, p));
        } catch (Exception ignored) {}
    }

    private void addPeer(Socket s) throws Exception {
        Peer peer = new Peer(s, identity, this);
        peers.add(peer);
        peer.start(myNick);
    }

    private void sendToAll() {
        String text = input.getText().toString();
        if (text.isEmpty()) return;
        myNick = nickField.getText().toString().trim().isEmpty() ? "anon" : nickField.getText().toString().trim();
        boolean any = false;
        for (Peer p : peers) any |= p.send(text);
        if (any) {
            append("Я: " + text);
            input.setText("");
        } else {
            append("Нет подключённых собеседников");
        }
    }

    private void append(String s) {
        runOnUiThread(() -> log.append(s + "\n"));
    }

    private void updateStatus() {
        runOnUiThread(() -> status.setText("Собеседников онлайн: " + peers.size()));
    }

    @Override
    public void onHello(Peer p, String nick) {
        append("Подключён: " + nick);
        updateStatus();
    }

    @Override
    public void onMessage(Peer p, String text) {
        append(p.getNick() + ": " + text);
    }

    @Override
    public void onClosed(Peer p) {
        peers.remove(p);
        updateStatus();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (discovery != null) discovery.stop();
        try { if (server != null) server.close(); } catch (Exception ignored) {}
    }
}
