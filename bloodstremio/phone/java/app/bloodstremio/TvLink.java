package app.bloodstremio;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Base64;
import android.util.Log;

import java.util.ArrayDeque;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * The connection to the paired TV: TLS that accepts exactly the certificate the pairing code named,
 * one request line and its reply at a time.
 */
final class TvLink {
    interface Listener {
        void line(String reply);

        /** The request {@code line} got no answer; {@code sent}: it had gone to the TV, which may act on it. */
        void lost(String line, boolean sent);

        void found(String host, int port);
    }

    private static final String TAG = "BloodstremioRemote";
    private static final int MAX_REPLY = 4 * 1024 * 1024;

    private final Context context;
    private final Listener listener;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    /** Whatever announces itself is checked away from the link, and cut off after a few seconds. */
    private final ExecutorService probes = Executors.newSingleThreadExecutor();
    private final ScheduledExecutorService cutoff = Executors.newSingleThreadScheduledExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    // Touched only on `io`.
    private String host, fingerprint;
    private int port;
    private SSLSocket socket;
    private InputStream in;
    private OutputStream out;
    /** When the TV last answered. */
    private long used;
    // UI thread only.
    private NsdManager.DiscoveryListener search;
    /** The certificate of the TV meant now. */
    private String wanted;
    /** Failed requests to that TV. */
    private AtomicInteger failures = new AtomicInteger();
    private boolean closed;
    private final Runnable expire = () -> {
        stopSearch();
        // A resolve may never answer: it must not block the next search.
        resolving = false;
    };

    TvLink(Context context, Listener listener) {
        this.context = context;
        this.listener = listener;
    }

    void target(String newHost, int newPort, String pin) {
        // A search for another TV is over.
        if (!pin.equals(wanted)) {
            stopSearch();
            failures = new AtomicInteger();
        }
        wanted = pin;
        io.execute(() -> {
            if (newHost.equals(host) && newPort == port && pin.equals(fingerprint)) return;
            drop();
            host = newHost;
            port = newPort;
            fingerprint = pin;
        });
    }

    /**
     * Before a request that must get an answer of its own: a new connection, on which what was sent is
     * known to have arrived, and no earlier request's failure drops it. UI thread.
     */
    void fresh() {
        failures = new AtomicInteger();
        io.execute(this::drop);
    }

    /** What comes of it is dropped if another TV is meant by then. */
    void send(String line) {
        String pin = wanted;
        AtomicInteger failed = failures;
        int before = failed.get();
        io.execute(() -> {
            // Queued behind one that failed: the phone has given up on it, so it must not run late.
            if (failed.get() != before) return;
            boolean sent = false;
            try {
                // The TV closes a link quiet for 20 s, and a request written to it would be lost.
                if (SystemClock.elapsedRealtime() - used > 15_000) drop();
                if (socket == null) {
                    socket = connect(host, port, fingerprint, null);
                    in = new BufferedInputStream(socket.getInputStream());
                    out = socket.getOutputStream();
                }
                out.write((line + "\n").getBytes(StandardCharsets.UTF_8));
                out.flush();
                sent = true;
                String reply = readLine();
                used = SystemClock.elapsedRealtime();
                // The TV closes after a refusal. (Quotes inside a value arrive escaped.)
                if (reply.contains("\"close\":true")) drop();
                main.post(() -> {
                    if (Objects.equals(pin, wanted)) listener.line(reply);
                });
            } catch (IOException | GeneralSecurityException | RuntimeException e) {
                Log.i(TAG, "link: " + e.getClass().getSimpleName());
                failed.incrementAndGet();
                drop();
                boolean gone = sent;
                main.post(() -> {
                    if (Objects.equals(pin, wanted)) listener.lost(line, gone);
                });
            }
        });
    }

    /** Drops the connection; the next request opens a new one. */
    void pause() {
        io.execute(this::drop);
        stopSearch();
    }

    /** The screen is gone: nothing more is sent or looked for. */
    void close() {
        closed = true;
        pause();
        io.shutdown();
        probes.shutdown();
        cutoff.shutdown();
    }

    private String readLine() throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') return new String(line.toByteArray(), StandardCharsets.UTF_8);
            if (line.size() >= MAX_REPLY) break;
            line.write(b);
        }
        throw new IOException("closed");
    }

    private void drop() {
        if (socket == null) return;
        try {
            socket.close();
        } catch (IOException ignored) {
            // Gone already.
        }
        socket = null;
    }

    /** With a {@code cutoff}, the connection and handshake get five seconds in all. */
    private static SSLSocket connect(String host, int port, String fingerprint, ScheduledExecutorService cutoff)
            throws IOException, GeneralSecurityException {
        byte[] pin = Base64.decode(fingerprint, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
        X509TrustManager pinned = new X509TrustManager() {
            @Override public void checkClientTrusted(X509Certificate[] chain, String type) throws CertificateException {
                throw new CertificateException("not a server");
            }

            @Override public void checkServerTrusted(X509Certificate[] chain, String type) throws CertificateException {
                try {
                    if (chain == null || chain.length == 0 || !MessageDigest.isEqual(pin,
                            MessageDigest.getInstance("SHA-256").digest(chain[0].getEncoded()))) {
                        throw new CertificateException("not the paired TV");
                    }
                } catch (java.security.NoSuchAlgorithmException e) {
                    throw new CertificateException(e);
                }
            }

            @Override public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[0];
            }
        };
        SSLContext tls = SSLContext.getInstance("TLS");
        tls.init(null, new TrustManager[] {pinned}, null);
        SSLSocket s = (SSLSocket) tls.getSocketFactory().createSocket();
        Future<?> deadline = cutoff == null ? null : cutoff.schedule(() -> {
            try {
                s.close();
            } catch (IOException ignored) {
                // Gone already.
            }
        }, 5, TimeUnit.SECONDS);
        try {
            s.connect(new InetSocketAddress(host, port), 4_000);
            // A search on the TV waits up to 15 s for a slow addon.
            s.setSoTimeout(30_000);
            s.startHandshake();
            return s;
        } catch (IOException e) {
            s.close();
            throw e;
        } finally {
            if (deadline != null) deadline.cancel(false);
        }
    }

    private final ArrayDeque<NsdServiceInfo> unresolved = new ArrayDeque<>();
    /** A resolve is in flight; it can outlive the search that asked for it. */
    private boolean resolving;

    /** Looks for the TV on the network, for when its address changed. UI thread. */
    void find() {
        if (closed || search != null || wanted == null) return;
        NsdManager nsd = context.getSystemService(NsdManager.class);
        search = new NsdManager.DiscoveryListener() {
            @Override public void onStartDiscoveryFailed(String type, int error) {}
            @Override public void onStopDiscoveryFailed(String type, int error) {}
            @Override public void onDiscoveryStarted(String type) {}
            @Override public void onDiscoveryStopped(String type) {}
            @Override public void onServiceLost(NsdServiceInfo service) {}
            @Override public void onServiceFound(NsdServiceInfo service) {
                main.post(() -> {
                    if (search != this) return;
                    unresolved.add(service);
                    resolveNext(nsd);
                });
            }
        };
        nsd.discoverServices("_bloodstremio._tcp", NsdManager.PROTOCOL_DNS_SD, search);
        main.postDelayed(expire, 10_000);
    }

    /** Android before 13 resolves one service at a time and refuses the rest. UI thread. */
    @SuppressWarnings("deprecation") // The replacement needs Android 14.
    private void resolveNext(NsdManager nsd) {
        if (resolving || unresolved.isEmpty()) return;
        resolving = true;
        // What is queued belongs to the running search, which is for the wanted TV.
        String pin = wanted;
        nsd.resolveService(unresolved.poll(), new NsdManager.ResolveListener() {
            private void done() {
                main.post(() -> {
                    resolving = false;
                    resolveNext(nsd);
                });
            }
            @Override public void onResolveFailed(NsdServiceInfo s, int error) { done(); }
            @Override public void onServiceResolved(NsdServiceInfo s) {
                done();
                if (s.getHost() == null) return;
                String at = s.getHost().getHostAddress();
                main.post(() -> {
                    if (closed) return;
                    probes.execute(() -> {
                        // Only the TV that holds the paired certificate counts, whatever announced itself.
                        try {
                            connect(at, s.getPort(), pin, cutoff).close();
                        } catch (IOException | GeneralSecurityException | RuntimeException e) {
                            return;
                        }
                        main.post(() -> {
                            if (pin.equals(wanted)) listener.found(at, s.getPort());
                        });
                    });
                });
            }
        });
    }

    private void stopSearch() {
        main.removeCallbacks(expire);
        if (search == null) return;
        try {
            context.getSystemService(NsdManager.class).stopServiceDiscovery(search);
        } catch (IllegalArgumentException ignored) {
            // Never started.
        }
        search = null;
        unresolved.clear();
    }
}
