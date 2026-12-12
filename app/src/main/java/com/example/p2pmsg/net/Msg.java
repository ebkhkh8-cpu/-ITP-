package com.example.p2pmsg.net;

public final class Msg {
    public final boolean mine;
    public final String text;
    public final long time = System.currentTimeMillis();

    public Msg(boolean mine, String text) {
        this.mine = mine;
        this.text = text;
    }
}
