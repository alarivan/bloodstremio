package app.bloodstremio;

/** Blood's parsers and account edits ({@code android/exports.blood}), callable from any thread. */
final class Brain {
    static {
        System.loadLibrary("bloodstremio");
    }

    // Ops of `bloodstremio_digest`.
    static final int PLAN = 0, CONTINUE = 1, CATALOG = 2, META_CARD = 3, META_URLS = 4, LIBRARY = 5,
            TITLE = 6, MINE = 7, STREAM_ADDONS = 8, SOURCES = 9, ADD = 10, REMOVE = 11, NEW_ITEM = 12,
            PUT_BODY = 13, PROGRESS = 14, STOPPED = 15, NEXT_VIDEO = 16, FIRST_ITEM = 17, PREVIOUS_VIDEO = 18,
            ACCENT = 19, DISMISS = 20, MARK = 21, UPCOMING = 22, 
            SEARCH = 23, REMOTE = 24, PAIRING_URL = 25, MARK_EPISODE = 26, CARRY = 27, MOVED = 28;

    private Brain() {}

    /** The op's answer, or null when it has none. {@code c} is "now" for the ops that write or go by date. */
    static native byte[] digest(int op, byte[] a, byte[] b, byte[] c);
}
