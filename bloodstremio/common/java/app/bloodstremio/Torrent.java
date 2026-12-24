package app.bloodstremio;

import android.content.Context;
import android.net.Uri;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * A torrent streamed by Blood's engine ({@code bloodstremio/torrent}). The player reads {@link #url()}, which
 * the engine serves on 127.0.0.1. One thread runs the engine; host names are resolved on others, with the
 * platform's resolver.
 */
final class Torrent {
    static {
        System.loadLibrary("bloodstremio");
    }

    /** The DHT's usual entry points. */
    private static final String[][] BOOTSTRAP = {
            {"router.bittorrent.com", "6881"}, {"router.utorrent.com", "6881"},
            {"dht.transmissionbt.com", "6881"}, {"dht.libtorrent.org", "25401"}};
    /** The session opened last: until it has ended, its data still takes up the space it is giving back. */
    private static Torrent last;

    private final long room;
    private volatile boolean ended;
    private final long session;
    private final String url;
    private final ConcurrentLinkedQueue<String> resolved = new ConcurrentLinkedQueue<>();
    private volatile String status = "Finding peers…";
    private final CountDownLatch closed = new CountDownLatch(1);

    /** Starts streaming {@code link}; null when it is not one. Does not wait for the network. */
    static Torrent open(Context context, String link) {
        File dir = new File(context.getCacheDir(), "torrent");
        if (link.indexOf('\n') >= 0 || (!dir.isDirectory() && !dir.mkdirs())) return null;
        // Asked before measuring: it may end in between.
        boolean busy = last != null && !last.ended;
        // Half of what is free, 2 GiB at most.
        long room = Math.min(2L << 30, dir.getUsableSpace() / 2);
        if (busy) room = Math.max(room, last.room);
        byte[] url = new byte[64];
        long session = nativeOpen((link + "\n" + dir.getPath() + "\n" + room).getBytes(StandardCharsets.UTF_8), url);
        if (session == 0) return null;
        int end = 0;
        while (end < url.length && url[end] != 0) end++;
        Torrent torrent = new Torrent(session, room, new String(url, 0, end, StandardCharsets.US_ASCII));
        last = torrent;
        torrent.resolve(link);
        new Thread(torrent::run, "torrent").start();
        return torrent;
    }

    private Torrent(long session, long room, String url) {
        this.session = session;
        this.room = room;
        this.url = url;
    }

    String url() {
        return url;
    }

    /** One short line for the viewer. */
    String status() {
        return status;
    }

    /** Stops the session and deletes its data, on the engine's thread. */
    void close() {
        closed.countDown();
    }

    private void run() {
        byte[] line = new byte[128];
        ByteArrayOutputStream hosts = new ByteArrayOutputStream();
        try {
            while (closed.getCount() > 0) {
                hosts.reset();
                String next;
                // The engine takes at most 2 KiB a step.
                while (hosts.size() < 1700 && (next = resolved.poll()) != null) {
                    byte[] b = next.getBytes(StandardCharsets.UTF_8);
                    if (b.length < 300) hosts.write(b, 0, b.length);
                }
                int n = nativeStep(session, hosts.toByteArray(), line);
                status = new String(line, 0, n, StandardCharsets.UTF_8);
            }
        } finally {
            nativeClose(session);
            ended = true;
        }
    }

    /** Resolves the link's tracker hosts and the DHT's entry points, each on its own thread. */
    private void resolve(String link) {
        Set<String> trackers = new LinkedHashSet<>();
        int query = link.indexOf('?');
        if (query >= 0) {
            for (String part : link.substring(query + 1).split("&")) {
                if (!part.startsWith("tr=")) continue;
                String host = Uri.parse(Uri.decode(part.substring(3))).getHost();
                if (host != null && trackers.size() < 20) trackers.add(host);
            }
        }
        for (String host : trackers) lookup(host, a -> "host " + host + " " + a + "\n");
        for (String[] node : BOOTSTRAP) lookup(node[0], a -> "dht " + a + " " + node[1] + "\n");
    }

    private interface Line {
        String of(String address);
    }

    /** Queues a line for the first IPv4 and the first IPv6 address of {@code host}. */
    private void lookup(String host, Line line) {
        Thread thread = new Thread(() -> {
            // The network may not be up yet (a TV just woken): ask again, less and less often, until closed.
            for (long pause = 1; closed.getCount() > 0; pause = Math.min(pause * 2, 30)) {
                try {
                    boolean v4 = false, v6 = false;
                    for (InetAddress a : InetAddress.getAllByName(host)) {
                        boolean four = a instanceof Inet4Address;
                        if (four ? v4 : v6) continue;
                        if (four) v4 = true;
                        else v6 = true;
                        resolved.add(line.of(a.getHostAddress()));
                    }
                    return;
                } catch (UnknownHostException failed) {
                    try {
                        closed.await(pause, TimeUnit.SECONDS);
                    } catch (InterruptedException stop) {
                        return;
                    }
                }
            }
        }, "torrent-dns");
        thread.setDaemon(true);
        thread.start();
    }

    private static native long nativeOpen(byte[] config, byte[] url);

    private static native int nativeStep(long session, byte[] hosts, byte[] status);

    private static native void nativeClose(long session);
}
