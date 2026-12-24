package app.bloodstremio;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** Requests with the platform's TLS, and the small files that cache their answers. */
final class Http {
    private Http() {}

    static byte[] get(String url) throws IOException {
        HttpURLConnection c = open(url);
        // The platform follows redirects only within one scheme; an http addon may send us on to https.
        int code = c.getResponseCode();
        String to = c.getHeaderField("Location");
        if (code >= 300 && code < 400 && to != null && to.startsWith("https://")) {
            c.disconnect();
            c = open(to);
        }
        return read(c);
    }

    static byte[] post(String url, JSONObject body) throws IOException {
        HttpURLConnection c = open(url);
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "application/json");
        try (OutputStream out = c.getOutputStream()) {
            out.write(body.toString().getBytes(StandardCharsets.UTF_8));
        }
        return read(c);
    }

    private static HttpURLConnection open(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(10_000);
        c.setReadTimeout(20_000);
        c.setRequestProperty("User-Agent", "bloodstremio");
        return c;
    }

    private static byte[] read(HttpURLConnection c) throws IOException {
        // Not disconnected: the pool keeps the TLS session for the next request.
        int code = c.getResponseCode();
        if (code != 200) {
            InputStream error = c.getErrorStream();
            if (error != null) error.close();
            throw new IOException("status " + code);
        }
        try (InputStream in = c.getInputStream()) {
            return readAll(in);
        }
    }

    static byte[] read(File f) throws IOException {
        return Files.readAllBytes(f.toPath());
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(64 * 1024);
        byte[] buf = new byte[32 * 1024];
        for (int n; (n = in.read(buf)) > 0;) out.write(buf, 0, n);
        return out.toByteArray();
    }

    /** Replaces `f` whole or not at all. */
    static void write(File f, byte[] data) throws IOException {
        File dir = f.getParentFile();
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("no directory");
        File tmp = new File(dir, f.getName() + ".tmp");
        try (OutputStream out = new FileOutputStream(tmp)) {
            out.write(data);
        }
        if (!tmp.renameTo(f)) throw new IOException("not renamed");
    }

    /** A file name for any string. */
    static String name(String of) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-1").digest(of.getBytes(StandardCharsets.UTF_8));
            StringBuilder s = new StringBuilder(40);
            for (byte b : d) s.append(Character.forDigit((b >> 4) & 15, 16)).append(Character.forDigit(b & 15, 16));
            return s.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }
}
