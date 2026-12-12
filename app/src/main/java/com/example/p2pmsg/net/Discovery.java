package com.example.p2pmsg.net;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import java.net.InetAddress;
import java.security.SecureRandom;

/** Регистрирует сервис и ищет других в локальной сети (mDNS). Имя сервиса случайное, без ника. */
public final class Discovery {
    public static final String TYPE = "_p2pmsg._tcp.";

    public interface Callback {
        void onPeerFound(InetAddress host, int port);
    }

    private final NsdManager nsd;
    private final Callback callback;
    private NsdManager.RegistrationListener reg;
    private NsdManager.DiscoveryListener disc;

    public Discovery(Context ctx, Callback cb) {
        this.nsd = (NsdManager) ctx.getSystemService(Context.NSD_SERVICE);
        this.callback = cb;
    }

    public void register(int port) {
        NsdServiceInfo info = new NsdServiceInfo();
        info.setServiceName("itp-" + Long.toHexString(new SecureRandom().nextLong()));
        info.setServiceType(TYPE);
        info.setPort(port);
        reg = new NsdManager.RegistrationListener() {
            public void onServiceRegistered(NsdServiceInfo i) {}
            public void onRegistrationFailed(NsdServiceInfo i, int e) {}
            public void onServiceUnregistered(NsdServiceInfo i) {}
            public void onUnregistrationFailed(NsdServiceInfo i, int e) {}
        };
        nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, reg);
    }

    public void discover(int ownPort) {
        disc = new NsdManager.DiscoveryListener() {
            public void onDiscoveryStarted(String t) {}
            public void onDiscoveryStopped(String t) {}
            public void onStartDiscoveryFailed(String t, int e) {}
            public void onStopDiscoveryFailed(String t, int e) {}
            public void onServiceLost(NsdServiceInfo i) {}
            public void onServiceFound(NsdServiceInfo info) {
                nsd.resolveService(info, new NsdManager.ResolveListener() {
                    public void onResolveFailed(NsdServiceInfo i, int e) {}
                    public void onServiceResolved(NsdServiceInfo i) {
                        if (i.getPort() != ownPort && i.getHost() != null) {
                            callback.onPeerFound(i.getHost(), i.getPort());
                        }
                    }
                });
            }
        };
        nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, disc);
    }

    public void stop() {
        try { if (reg != null) nsd.unregisterService(reg); } catch (RuntimeException ignored) {}
        try { if (disc != null) nsd.stopServiceDiscovery(disc); } catch (RuntimeException ignored) {}
    }
}
