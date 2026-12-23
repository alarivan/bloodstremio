// `app.bloodstremio.Brain`: the data operations of `bloodstremio.core.answer`, callable from any Java
// thread. Included by the one C file of each app's library.
#include <jni.h>
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

// Implemented in Blood (the app's `exports.blood`); answers through `bloodstremio_emit`.
extern bool bloodstremio_digest(uint32_t op, const uint8_t *a, size_t a_len, const uint8_t *b, size_t b_len,
                                const uint8_t *c, size_t c_len);

// Where the running `bloodstremio_digest` puts its answer on this thread.
static _Thread_local JNIEnv *brain_env;
static _Thread_local jbyteArray brain_out;

void bloodstremio_emit(const uint8_t *data, size_t len) {
    if (!brain_env) return;
    brain_out = (*brain_env)->NewByteArray(brain_env, (jsize)len);
    if (brain_out) (*brain_env)->SetByteArrayRegion(brain_env, brain_out, 0, (jsize)len, (const jbyte *)data);
}

static jbyteArray brain_digest(JNIEnv *env, jclass cls, jint op, jbyteArray a, jbyteArray b, jbyteArray c) {
    (void)cls;
    jbyteArray in[3] = { a, b, c };
    jbyte *p[3] = { NULL, NULL, NULL };
    jsize n[3] = { 0, 0, 0 };
    for (int i = 0; i < 3; i++) {
        if (!in[i]) continue;
        n[i] = (*env)->GetArrayLength(env, in[i]);
        p[i] = (*env)->GetByteArrayElements(env, in[i], NULL);
        if (!p[i]) n[i] = 0;
    }
    brain_env = env;
    brain_out = NULL;
    bool ok = bloodstremio_digest((uint32_t)op, (const uint8_t *)p[0], (size_t)n[0], (const uint8_t *)p[1], (size_t)n[1],
                                  (const uint8_t *)p[2], (size_t)n[2]);
    jbyteArray out = ok ? brain_out : NULL;
    brain_env = NULL;
    brain_out = NULL;
    for (int i = 0; i < 3; i++)
        if (p[i]) (*env)->ReleaseByteArrayElements(env, in[i], p[i], JNI_ABORT);
    return out;
}

static bool brain_register(JNIEnv *env) {
    jclass brain = (*env)->FindClass(env, "app/bloodstremio/Brain");
    const JNINativeMethod natives[] = { { "digest", "(I[B[B[B)[B", (void *)brain_digest } };
    return brain && (*env)->RegisterNatives(env, brain, natives, 1) == 0;
}
