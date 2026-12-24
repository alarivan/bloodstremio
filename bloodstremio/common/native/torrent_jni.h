// `app.bloodstremio.Torrent`: Blood's streaming torrent client (`bloodstremio.torrent`, `host.blood`).
// A session is opened on the caller's thread, then stepped and closed on Torrent's own thread.
// Included by the one C file of each app's library.
#include <jni.h>
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

extern uint64_t bloodstremio_torrent_open(const uint8_t *config, size_t config_len, uint8_t *url, size_t url_len);
extern uint64_t bloodstremio_torrent_step(uint64_t session, const uint8_t *hosts, size_t hosts_len,
                                          uint8_t *status, size_t status_len);
extern bool bloodstremio_torrent_close(uint64_t session);

static jlong torrent_open(JNIEnv *env, jclass cls, jbyteArray config, jbyteArray url) {
    (void)cls;
    jsize n = (*env)->GetArrayLength(env, config);
    jbyte *bytes = (*env)->GetByteArrayElements(env, config, NULL);
    if (!bytes) return 0;
    uint8_t out[64] = { 0 };
    uint64_t session = bloodstremio_torrent_open((const uint8_t *)bytes, (size_t)n, out, sizeof out);
    (*env)->ReleaseByteArrayElements(env, config, bytes, JNI_ABORT);
    jsize cap = (*env)->GetArrayLength(env, url);
    if (session) (*env)->SetByteArrayRegion(env, url, 0, cap < 64 ? cap : 64, (const jbyte *)out);
    return (jlong)session;
}

static jint torrent_step(JNIEnv *env, jclass cls, jlong session, jbyteArray hosts, jbyteArray status) {
    (void)cls;
    uint8_t in[2048];
    uint8_t out[128];
    jsize n = (*env)->GetArrayLength(env, hosts);
    if (n > (jsize)sizeof in) n = sizeof in;
    (*env)->GetByteArrayRegion(env, hosts, 0, n, (jbyte *)in);
    uint64_t len = bloodstremio_torrent_step((uint64_t)session, in, (size_t)n, out, sizeof out);
    jsize cap = (*env)->GetArrayLength(env, status);
    if (len > (uint64_t)cap) len = (uint64_t)cap;
    (*env)->SetByteArrayRegion(env, status, 0, (jsize)len, (const jbyte *)out);
    return (jint)len;
}

static void torrent_close(JNIEnv *env, jclass cls, jlong session) {
    (void)env;
    (void)cls;
    bloodstremio_torrent_close((uint64_t)session);
}

static bool torrent_register(JNIEnv *env) {
    jclass torrent = (*env)->FindClass(env, "app/bloodstremio/Torrent");
    const JNINativeMethod natives[] = {
        { "nativeOpen", "([B[B)J", (void *)torrent_open },
        { "nativeStep", "(J[B[B)I", (void *)torrent_step },
        { "nativeClose", "(J)V", (void *)torrent_close },
    };
    return torrent && (*env)->RegisterNatives(env, torrent, natives, 3) == 0;
}
