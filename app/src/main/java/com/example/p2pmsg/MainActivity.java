package com.example.p2pmsg;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Gravity;
import android.view.inputmethod.InputMethodManager;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;
import com.example.p2pmsg.call.CallManager;
import com.example.p2pmsg.net.Msg;
import com.example.p2pmsg.net.Node;
import com.example.p2pmsg.net.Peer;
import com.example.p2pmsg.ui.UiUtil;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity implements Node.Events, CallManager.Listener {
    private static final int REQ_MIC = 1;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final SimpleDateFormat timeFmt = new SimpleDateFormat("HH:mm", Locale.getDefault());

    private Node node;
    private CallManager call;
    private String nick = "";

    private View loginV, peersV, chatV, callV;
    private EditText nickInput, msgInput;
    private TextView meLabel, statusLine, emptyView;
    private TextView chatTitle, chatSub, chatAvatar;
    private TextView callAvatar, callName, callStatus, muteBtn, speakerBtn, acceptBtn, hangBtn;
    private ListView peerList, msgList;
    private PeerAdapter peerAdapter;
    private MsgAdapter msgAdapter;
    private Peer openPeer;
    private Runnable pendingMic;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.activity_main);

        loginV = findViewById(R.id.loginScreen);
        peersV = findViewById(R.id.peersScreen);
        chatV = findViewById(R.id.chatScreen);
        callV = findViewById(R.id.callScreen);
        nickInput = findViewById(R.id.nickInput);
        msgInput = findViewById(R.id.msgInput);
        meLabel = findViewById(R.id.meLabel);
        statusLine = findViewById(R.id.statusLine);
        emptyView = findViewById(R.id.emptyView);
        chatTitle = findViewById(R.id.chatTitle);
        chatSub = findViewById(R.id.chatSub);
        chatAvatar = findViewById(R.id.chatAvatar);
        callAvatar = findViewById(R.id.callAvatar);
        callName = findViewById(R.id.callName);
        callStatus = findViewById(R.id.callStatus);
        muteBtn = findViewById(R.id.muteBtn);
        speakerBtn = findViewById(R.id.speakerBtn);
        acceptBtn = findViewById(R.id.acceptBtn);
        hangBtn = findViewById(R.id.hangBtn);
        peerList = findViewById(R.id.peerList);
        msgList = findViewById(R.id.msgList);

        peerAdapter = new PeerAdapter();
        peerList.setAdapter(peerAdapter);
        peerList.setOnItemClickListener((parent, v, pos, id) -> openChat(peerAdapter.items.get(pos)));
        msgAdapter = new MsgAdapter();
        msgList.setAdapter(msgAdapter);

        SharedPreferences sp = getSharedPreferences("itp", MODE_PRIVATE);
        nickInput.setText(sp.getString("nick", ""));
        findViewById(R.id.startBtn).setOnClickListener(v -> startApp());
        nickInput.setOnEditorActionListener((v, a, e) -> { startApp(); return true; });

        findViewById(R.id.backBtn).setOnClickListener(v -> closeChat());
        findViewById(R.id.sendBtn).setOnClickListener(v -> sendMessage());
        findViewById(R.id.callBtn).setOnClickListener(v -> {
            final Peer p = openPeer;
            if (p != null) ensureMic(() -> call.call(p));
        });
        acceptBtn.setOnClickListener(v -> ensureMic(() -> call.accept()));
        hangBtn.setOnClickListener(v -> call.hangup());
        muteBtn.setOnClickListener(v -> { call.toggleMute(); updateCallUi(); });
        speakerBtn.setOnClickListener(v -> { call.toggleSpeaker(); updateCallUi(); });

        show(loginV);
    }

    // ---------- запуск ----------

    private void startApp() {
        if (node != null) return;
        String n = nickInput.getText().toString().trim();
        if (n.isEmpty()) {
            Toast.makeText(this, "Введи никнейм", Toast.LENGTH_SHORT).show();
            return;
        }
        nick = n;
        getSharedPreferences("itp", MODE_PRIVATE).edit().putString("nick", n).apply();
        node = new Node();
        call = new CallManager(this, this);
        try {
            node.start(this, nick, this);
        } catch (Exception e) {
            node = null;
            Toast.makeText(this, "Ошибка запуска: " + e.getMessage(), Toast.LENGTH_LONG).show();
            return;
        }
        meLabel.setText("Вы: " + nick + "  ·  🔒 шифрование включено");
        hideKeyboard();
        show(peersV);
        refreshPeers();
    }

    private void show(View v) {
        loginV.setVisibility(v == loginV ? View.VISIBLE : View.GONE);
        peersV.setVisibility(v == peersV ? View.VISIBLE : View.GONE);
        chatV.setVisibility(v == chatV ? View.VISIBLE : View.GONE);
    }

    // ---------- список собеседников ----------

    private void refreshPeers() {
        if (node == null) return;
        List<Peer> list = node.peers();
        peerAdapter.items = list;
        peerAdapter.notifyDataSetChanged();
        emptyView.setVisibility(list.isEmpty() ? View.VISIBLE : View.GONE);
        statusLine.setText(list.isEmpty() ? "🔍 Ищу собеседников в Wi-Fi…" : "🟢 Онлайн: " + list.size());
        if (openPeer != null && !list.contains(openPeer)) {
            Toast.makeText(this, openPeer.getNick() + " отключился", Toast.LENGTH_SHORT).show();
            closeChat();
        }
    }

    // ---------- чат ----------

    private void openChat(Peer p) {
        openPeer = p;
        p.unread = 0;
        chatTitle.setText(p.getNick());
        UiUtil.avatar(chatAvatar, p.getNick());
        chatSub.setText("🔒 E2E · код безопасности " + node.safetyCode(p));
        msgAdapter.notifyDataSetChanged();
        show(chatV);
        scrollDown();
        peerAdapter.notifyDataSetChanged();
    }

    private void closeChat() {
        openPeer = null;
        hideKeyboard();
        show(peersV);
        peerAdapter.notifyDataSetChanged();
    }

    private void sendMessage() {
        Peer p = openPeer;
        if (p == null) return;
        String text = msgInput.getText().toString().trim();
        if (text.isEmpty()) return;
        if (node.sendText(p, text)) {
            msgInput.setText("");
            msgAdapter.notifyDataSetChanged();
            scrollDown();
        } else {
            Toast.makeText(this, "Не отправлено: нет соединения", Toast.LENGTH_SHORT).show();
        }
    }

    private void scrollDown() {
        msgList.post(() -> msgList.setSelection(msgAdapter.getCount() - 1));
    }

    private void hideKeyboard() {
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        View f = getCurrentFocus();
        if (imm != null && f != null) imm.hideSoftInputFromWindow(f.getWindowToken(), 0);
    }

    // ---------- звонки ----------

    private void ensureMic(Runnable action) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            action.run();
        } else {
            pendingMic = action;
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
        }
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        if (code != REQ_MIC) return;
        Runnable r = pendingMic;
        pendingMic = null;
        if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
            if (r != null) r.run();
        } else {
            Toast.makeText(this, "Для звонка нужен доступ к микрофону", Toast.LENGTH_LONG).show();
            if (call != null && call.state() == CallManager.State.INCOMING) call.hangup();
        }
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (call != null && call.state() == CallManager.State.ACTIVE) {
                int s = call.seconds();
                callStatus.setText(String.format(Locale.US, "%02d:%02d", s / 60, s % 60));
                ui.postDelayed(this, 1000);
            }
        }
    };

    private void updateCallUi() {
        if (call == null) return;
        CallManager.State st = call.state();
        callV.setVisibility(st == CallManager.State.IDLE ? View.GONE : View.VISIBLE);
        if (st == CallManager.State.IDLE) return;
        Peer p = call.peer();
        String name = p == null ? "?" : p.getNick();
        callName.setText(name);
        UiUtil.avatar(callAvatar, name);
        acceptBtn.setVisibility(st == CallManager.State.INCOMING ? View.VISIBLE : View.GONE);
        boolean active = st == CallManager.State.ACTIVE;
        muteBtn.setVisibility(active ? View.VISIBLE : View.GONE);
        speakerBtn.setVisibility(active ? View.VISIBLE : View.GONE);
        muteBtn.setBackgroundResource(call.isMuted() ? R.drawable.bg_circle_accent : R.drawable.bg_circle_dark);
        muteBtn.setText(call.isMuted() ? "🔇" : "🎤");
        speakerBtn.setBackgroundResource(call.isSpeaker() ? R.drawable.bg_circle_accent : R.drawable.bg_circle_dark);
        switch (st) {
            case OUTGOING: callStatus.setText("Звоним…"); break;
            case INCOMING: callStatus.setText("Входящий звонок 🔒"); break;
            default:
                ui.removeCallbacks(tick);
                ui.post(tick);
        }
    }

    @Override
    public void onCallChanged() {
        updateCallUi();
    }

    @Override
    public void onCallError(String message) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    // ---------- события сети (из фоновых потоков) ----------

    @Override
    public void onPeersChanged() {
        ui.post(this::refreshPeers);
    }

    @Override
    public void onText(Peer p, Msg m) {
        ui.post(() -> {
            if (p == openPeer && chatV.getVisibility() == View.VISIBLE) {
                msgAdapter.notifyDataSetChanged();
                scrollDown();
            } else {
                p.unread++;
                peerAdapter.notifyDataSetChanged();
            }
        });
    }

    @Override
    public void onCall(Peer p, byte type) {
        ui.post(() -> { if (call != null) call.onRemote(p, type); });
    }

    @Override
    public void onAudio(Peer p, byte[] pcm) {
        CallManager c = call;
        if (c != null) c.onAudio(p, pcm);
    }

    @Override
    public void onPeerLeft(Peer p) {
        ui.post(() -> { if (call != null) call.onPeerLeft(p); });
    }

    // ---------- системное ----------

    @Override
    public void onBackPressed() {
        if (callV.getVisibility() == View.VISIBLE) return; // из звонка выходим кнопкой «положить трубку»
        if (chatV.getVisibility() == View.VISIBLE) closeChat();
        else super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        ui.removeCallbacksAndMessages(null);
        if (call != null) call.release();
        if (node != null) node.stop();
    }

    // ---------- адаптеры ----------

    private final class PeerAdapter extends BaseAdapter {
        List<Peer> items = new ArrayList<>();

        @Override public int getCount() { return items.size(); }
        @Override public Object getItem(int i) { return items.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override
        public View getView(int i, View v, ViewGroup parent) {
            if (v == null) v = LayoutInflater.from(MainActivity.this).inflate(R.layout.item_peer, parent, false);
            Peer p = items.get(i);
            UiUtil.avatar((TextView) v.findViewById(R.id.pAvatar), p.getNick());
            ((TextView) v.findViewById(R.id.pName)).setText(p.getNick());
            List<Msg> h = p.history;
            String preview = h.isEmpty() ? "Нажми, чтобы написать" : (h.get(h.size() - 1).mine ? "Вы: " : "") + h.get(h.size() - 1).text;
            ((TextView) v.findViewById(R.id.pPreview)).setText(preview);
            TextView badge = v.findViewById(R.id.pBadge);
            badge.setVisibility(p.unread > 0 ? View.VISIBLE : View.GONE);
            badge.setText(String.valueOf(p.unread));
            return v;
        }
    }

    private final class MsgAdapter extends BaseAdapter {
        @Override public int getCount() { return openPeer == null ? 0 : openPeer.history.size(); }
        @Override public Object getItem(int i) { return openPeer.history.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override
        public View getView(int i, View v, ViewGroup parent) {
            if (v == null) v = LayoutInflater.from(MainActivity.this).inflate(R.layout.item_msg, parent, false);
            Msg m = openPeer.history.get(i);
            LinearLayout root = (LinearLayout) v;
            View bubble = v.findViewById(R.id.mBubble);
            root.setGravity(m.mine ? Gravity.END : Gravity.START);
            bubble.setBackgroundResource(m.mine ? R.drawable.bg_bubble_out : R.drawable.bg_bubble_in);
            ((TextView) v.findViewById(R.id.mText)).setText(m.text);
            ((TextView) v.findViewById(R.id.mTime)).setText(timeFmt.format(new Date(m.time)));
            return v;
        }
    }
}
