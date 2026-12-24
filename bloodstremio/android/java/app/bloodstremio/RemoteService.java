package app.bloodstremio;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Log;

import app.bloodstremio.tv.R;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.security.GeneralSecurityException;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.spec.ECGenParameterSpec;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import javax.security.auth.x500.X500Principal;

/**
 * The phone remote's server: TLS on the home network, one JSON line each way ({@code
 * bloodstremio.remote}). It runs only while a phone is paired or being paired; with none, the TV
 * listens on nothing. The certificate's key stays in the Android Keystore.
 */
public final class RemoteService extends Service {
    private static final String TAG = "BloodstremioRemote";
    private static final int PORT = 47400, MAX_LINE = 4096;
    private static final String ALIAS = "remote";
    /** A connection must show a token or the pairing secret this soon, and one address gets two. */
    private static final long PROVE_MS = 5_000;
    private static final int PER_ADDRESS = 2;

    private final ThreadPoolExecutor clients = new ThreadPoolExecutor(0, 8, 30, TimeUnit.SECONDS, new SynchronousQueue<>());
    private final ScheduledExecutorService deadlines = Executors.newSingleThreadScheduledExecutor();
    private final Map<InetAddress, Integer> connected = new ConcurrentHashMap<>();
    private RemoteCommands commands;
    private volatile SSLServerSocket server;
    private volatile boolean destroyed;
    private String fingerprint;
    private volatile NsdManager.RegistrationListener registration;

    /** Starts or stops the service to match whether any phone is paired or being paired. */
    static void sync(Context context) {
        Intent service = new Intent(context, RemoteService.class);
        if (Phones.any(context) || Phones.pairing()) {
            try {
                context.startForegroundService(service);
            } catch (RuntimeException e) {
                Log.w(TAG, "not started: " + e.getClass().getSimpleName());
            }
        } else {
            context.stopService(service);
        }
    }

    @Override public IBinder onBind(Intent intent) {
        return null;
    }

    @Override public void onCreate() {
        super.onCreate();
        commands = new RemoteCommands(this);
        NotificationManager notifications = getSystemService(NotificationManager.class);
        notifications.createNotificationChannel(new NotificationChannel(ALIAS, "Phone remote", NotificationManager.IMPORTANCE_LOW));
        Notification n = new Notification.Builder(this, ALIAS).setSmallIcon(R.drawable.icon)
                .setContentTitle("Phone remote is on").build();
        if (Build.VERSION.SDK_INT >= 34) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        else startForeground(1, n);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        // A restart after the process died may find the pairing gone with it.
        if (!Phones.any(this) && !Phones.pairing()) {
            stopSelf();
            return START_NOT_STICKY;
        }
        // UI thread. The key and socket are made off it.
        new Thread(this::listen, "remote-listen").start();
        return START_STICKY;
    }

    @Override public void onDestroy() {
        destroyed = true;
        unannounce();
        SSLServerSocket s = server;
        server = null;
        close(s);
        clients.shutdownNow();
        deadlines.shutdownNow();
        super.onDestroy();
    }

    private synchronized void listen() {
        try {
            SSLServerSocket s = server;
            if (s == null) {
                SSLServerSocket made = open();
                server = s = made;
                new Thread(() -> accept(made), "remote-accept").start();
                announce(made.getLocalPort());
            }
            // onDestroy may have run while the key and socket were made, and found nothing to close.
            if (destroyed) {
                unannounce();
                close(s);
                return;
            }
            Phones.listening(this, address(), s.getLocalPort(), fingerprint);
        } catch (GeneralSecurityException | IOException e) {
            Log.w(TAG, "not listening: " + e.getClass().getSimpleName());
        }
    }

    private SSLServerSocket open() throws GeneralSecurityException, IOException {
        KeyStore keys = KeyStore.getInstance("AndroidKeyStore");
        keys.load(null);
        if (!keys.containsAlias(ALIAS)) {
            KeyPairGenerator g = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore");
            g.initialize(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                    .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"))
                    // TLS signs its own digests.
                    .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA384,
                            KeyProperties.DIGEST_SHA512)
                    .setCertificateSubject(new X500Principal("CN=Bloodstremio TV"))
                    .build());
            g.generateKeyPair();
        }
        fingerprint = Phones.base64(MessageDigest.getInstance("SHA-256").digest(keys.getCertificate(ALIAS).getEncoded()));
        KeyManagerFactory managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        managers.init(keys, null);
        SSLContext tls = SSLContext.getInstance("TLS");
        tls.init(managers.getKeyManagers(), null, null);
        SSLServerSocket s = (SSLServerSocket) tls.getServerSocketFactory().createServerSocket();
        s.setReuseAddress(true);
        try {
            s.bind(new InetSocketAddress(PORT));
        } catch (IOException taken) {
            s.bind(new InetSocketAddress(0));
        }
        return s;
    }

    /** So a paired phone finds the TV again after its address changes. */
    private void announce(int port) {
        NsdServiceInfo info = new NsdServiceInfo();
        info.setServiceName("Bloodstremio " + Phones.name());
        info.setServiceType("_bloodstremio._tcp");
        info.setPort(port);
        registration = new NsdManager.RegistrationListener() {
            @Override public void onServiceRegistered(NsdServiceInfo i) {}
            @Override public void onRegistrationFailed(NsdServiceInfo i, int error) { Log.w(TAG, "not announced " + error); }
            @Override public void onServiceUnregistered(NsdServiceInfo i) {}
            @Override public void onUnregistrationFailed(NsdServiceInfo i, int error) {}
        };
        getSystemService(NsdManager.class).registerService(info, NsdManager.PROTOCOL_DNS_SD, registration);
    }

    private void unannounce() {
        if (registration == null) return;
        try {
            getSystemService(NsdManager.class).unregisterService(registration);
        } catch (IllegalArgumentException notRegistered) {
            // The announcement failed, or is already withdrawn.
        }
    }

    private void accept(SSLServerSocket accepting) {
        while (!accepting.isClosed()) {
            try {
                Socket socket = accepting.accept();
                InetAddress from = socket.getInetAddress();
                // Only the home network, whatever the router forwards.
                if (!(from.isSiteLocalAddress() || from.isLinkLocalAddress() || from.isLoopbackAddress())) {
                    close(socket);
                    continue;
                }
                if (connected.merge(from, 1, Integer::sum) > PER_ADDRESS) {
                    left(from);
                    close(socket);
                    continue;
                }
                try {
                    clients.execute(() -> {
                        try {
                            serve((SSLSocket) socket);
                        } finally {
                            left(from);
                        }
                    });
                } catch (RejectedExecutionException busy) {
                    left(from);
                    close(socket);
                }
            } catch (IOException e) {
                if (!accepting.isClosed()) Log.w(TAG, "accept: " + e.getClass().getSimpleName());
            }
        }
    }

    private void left(InetAddress from) {
        connected.computeIfPresent(from, (address, count) -> count > 1 ? count - 1 : null);
    }

    private void serve(SSLSocket socket) {
        // However slowly its bytes arrive.
        Future<?> unproved = deadlines.schedule(() -> close(socket), PROVE_MS, TimeUnit.MILLISECONDS);
        try (SSLSocket s = socket) {
            // Covers the handshake too; a phone that is open asks every second.
            s.setSoTimeout(20_000);
            s.startHandshake();
            InputStream in = s.getInputStream();
            OutputStream out = new BufferedOutputStream(s.getOutputStream());
            byte[] line;
            while ((line = line(in)) != null) {
                JSONObject reply = commands.answer(line);
                out.write(Stremio.bytes(reply.toString()));
                out.write('\n');
                out.flush();
                // A request that is refused ends the connection; any other shows who is asking.
                if (reply.optBoolean("close")) return;
                unproved.cancel(false);
            }
        } catch (IOException | JSONException e) {
            Log.i(TAG, "client gone: " + e.getClass().getSimpleName());
        } finally {
            unproved.cancel(false);
        }
    }

    /** One line without its newline; null at the end of the stream or when it is too long. */
    private static byte[] line(InputStream in) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') return line.toByteArray();
            if (line.size() >= MAX_LINE) return null;
            line.write(b);
        }
        return null;
    }

    /** This TV's address on the home network, or null. */
    private static String address() {
        String other = null;
        try {
            for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!n.isUp() || n.isLoopback()) continue;
                for (InetAddress a : Collections.list(n.getInetAddresses())) {
                    if (!(a instanceof Inet4Address) || !a.isSiteLocalAddress()) continue;
                    // Wi-Fi or Ethernet before a VPN's or a container's address.
                    if (n.getName().startsWith("wlan") || n.getName().startsWith("eth")) return a.getHostAddress();
                    other = a.getHostAddress();
                }
            }
        } catch (IOException e) {
            Log.w(TAG, "no address: " + e.getClass().getSimpleName());
        }
        return other;
    }

    private static void close(AutoCloseable c) {
        if (c == null) return;
        try {
            c.close();
        } catch (Exception ignored) {
            // Already closed.
        }
    }
}
