package app.bloodstremio;

/** The app's brain ({@code bloodstremio.phone.core}, through {@code phone/android/exports.blood}). */
final class Core {
    static {
        System.loadLibrary("bloodstremio");
    }

    private Core() {}

    static native long open();

    /** Applies one event (JSON) and returns what to draw and do (JSON). */
    static native byte[] step(long app, byte[] event);

    /** Frees the app; its handle is dead afterwards. */
    static native void close(long app);
}
