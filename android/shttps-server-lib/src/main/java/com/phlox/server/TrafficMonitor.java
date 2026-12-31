package com.phlox.server;

import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/** Bounded, in-memory HTTP outbound accounting; no body capture or network polling. */
public final class TrafficMonitor {
    public static final TrafficMonitor INSTANCE = new TrafficMonitor();
    private static final int LIMIT = 64;
    private final LinkedHashMap<String, Entry> devices = new LinkedHashMap<>(16, 0.75f, true);
    private boolean enabled;

    private static final class Entry {
        final String ip;
        final AtomicLong bytes = new AtomicLong();
        long lastSeen, sampleTime, sampledBytes, requests;
        int active;
        String path = "";
        String deviceHint = "";
        Entry(String ip) { this.ip = ip; }
    }

    public static final class Snapshot {
        public final String ip, path, deviceHint;
        public final long bytes, bytesPerSecond, requests, lastSeen;
        public final int active;
        Snapshot(Entry e, long speed) {
            ip=e.ip; path=e.path; deviceHint=e.deviceHint; bytes=e.bytes.get(); bytesPerSecond=speed;
            requests=e.requests; lastSeen=e.lastSeen; active=e.active;
        }
    }

    public synchronized void start() { devices.clear(); enabled=true; }
    public synchronized void stop() { enabled=false; devices.clear(); }

    public Transfer begin(String ip, String path, OutputStream target) {
        return begin(ip, path, null, target);
    }

    public synchronized Transfer begin(String ip, String path, String userAgent, OutputStream target) {
        if (!enabled || ip == null) return new Transfer(null, target);
        Entry e = devices.get(ip);
        if (e == null) {
            if (devices.size() >= LIMIT) {
                Iterator<Entry> oldest = devices.values().iterator();
                while (oldest.hasNext()) {
                    if (oldest.next().active == 0) { oldest.remove(); break; }
                }
                if (devices.size() >= LIMIT) return new Transfer(null, target);
            }
            e = new Entry(ip);
            e.sampleTime=System.nanoTime();
            devices.put(ip,e);
        }
        String hint = DeviceIdentity.fromUserAgent(userAgent);
        if (!hint.isEmpty()) e.deviceHint = hint;
        e.active++;
        e.requests++;
        e.lastSeen=System.currentTimeMillis();
        if (path != null) {
            String clean = path.replaceAll("[\\p{Cntrl}]", "");
            e.path = clean.substring(0, Math.min(180, clean.length()));
        }
        return new Transfer(e, target);
    }

    public final class Transfer extends OutputStream {
        private final Entry entry;
        private final OutputStream target;
        private boolean finished;
        Transfer(Entry entry, OutputStream target) { this.entry=entry; this.target=target; }
        @Override public void write(int b) throws IOException {
            target.write(b);
            if (entry != null) entry.bytes.incrementAndGet();
        }
        @Override public void write(byte[] b, int off, int len) throws IOException {
            target.write(b,off,len);
            if (entry != null) entry.bytes.addAndGet(len);
        }
        @Override public void flush() throws IOException { target.flush(); }
        /** Do not close the underlying HTTP keep-alive connection. */
        @Override public void close() {
            synchronized (TrafficMonitor.this) {
                if (!finished && entry != null) {
                    entry.active--;
                    entry.lastSeen=System.currentTimeMillis();
                }
                finished=true;
            }
        }
    }

    public synchronized List<Snapshot> snapshot() {
        long now = System.nanoTime();
        List<Snapshot> result = new ArrayList<>();
        for (Entry e : devices.values()) {
            long bytes = e.bytes.get();
            long elapsed = Math.max(1, now - e.sampleTime);
            long speed = (long) ((bytes-e.sampledBytes)*1_000_000_000.0/elapsed);
            e.sampleTime=now; e.sampledBytes=bytes;
            result.add(new Snapshot(e,speed));
        }
        result.sort((a,b)->Long.compare(b.lastSeen,a.lastSeen));
        return result;
    }
}
