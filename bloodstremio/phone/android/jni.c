// app.bloodstremio.phone.Core: hands Java's byte arrays to Blood (`exports.blood`) and back.
#include <jni.h>
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#include "../../common/native/brain_jni.h"
#include "../../common/native/torrent_jni.h"

extern uint64_t bloodstremio_phone_open(void);
extern bool bloodstremio_phone_step(uint64_t app, const uint8_t *input, size_t len);
extern bool bloodstremio_phone_close(uint64_t app);
extern uint64_t bloodstremio_phone_watch_open(void);
extern bool bloodstremio_phone_watch_step(uint64_t watch, const uint8_t *input, size_t len);
extern bool bloodstremio_phone_watch_close(uint64_t watch);

// The frame of the step running on this thread.
static _Thread_local JNIEnv *t_env;
static _Thread_local jbyteArray t_out;

void bloodstremio_phone_emit(const uint8_t *data, size_t len) {
    if (!t_env) return;
    t_out = (*t_env)->NewByteArray(t_env, (jsize)len);
    if (t_out) (*t_env)->SetByteArrayRegion(t_env, t_out, 0, (jsize)len, (const jbyte *)data);
}

static jlong core_open(JNIEnv *env, jclass cls) {
    (void)env;
    (void)cls;
    return (jlong)bloodstremio_phone_open();
}

static jbyteArray step(JNIEnv *env, bool (*apply)(uint64_t, const uint8_t *, size_t), jlong handle, jbyteArray event) {
    jsize len = (*env)->GetArrayLength(env, event);
    jbyte *bytes = (*env)->GetByteArrayElements(env, event, NULL);
    if (!bytes) return NULL;
    t_env = env;
    t_out = NULL;
    bool ok = apply((uint64_t)handle, (const uint8_t *)bytes, (size_t)len);
    jbyteArray out = ok ? t_out : NULL;
    t_env = NULL;
    t_out = NULL;
    (*env)->ReleaseByteArrayElements(env, event, bytes, JNI_ABORT);
    return out;
}

static jbyteArray core_step(JNIEnv *env, jclass cls, jlong app, jbyteArray event) {
    (void)cls;
    return step(env, bloodstremio_phone_step, app, event);
}

static void core_close(JNIEnv *env, jclass cls, jlong app) {
    (void)env;
    (void)cls;
    bloodstremio_phone_close((uint64_t)app);
}

static jlong watch_open(JNIEnv *env, jclass cls) {
    (void)env;
    (void)cls;
    return (jlong)bloodstremio_phone_watch_open();
}

static jbyteArray watch_step(JNIEnv *env, jclass cls, jlong watch, jbyteArray event) {
    (void)cls;
    return step(env, bloodstremio_phone_watch_step, watch, event);
}

static void watch_close(JNIEnv *env, jclass cls, jlong watch) {
    (void)env;
    (void)cls;
    bloodstremio_phone_watch_close((uint64_t)watch);
}

jint bloodstremio_phone_onload(uintptr_t vm_address) {
    JavaVM *vm = (JavaVM *)vm_address;
    JNIEnv *env = NULL;
    if ((*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6) != JNI_OK) return JNI_ERR;
    jclass core = (*env)->FindClass(env, "app/bloodstremio/Core");
    if (!core) return JNI_ERR;
    const JNINativeMethod methods[] = {
        { "open", "()J", (void *)core_open },
        { "step", "(J[B)[B", (void *)core_step },
        { "close", "(J)V", (void *)core_close },
        { "watchOpen", "()J", (void *)watch_open },
        { "watchStep", "(J[B)[B", (void *)watch_step },
        { "watchClose", "(J)V", (void *)watch_close },
    };
    if ((*env)->RegisterNatives(env, core, methods, 6) != JNI_OK || !brain_register(env) || !torrent_register(env))
        return JNI_ERR;
    return JNI_VERSION_1_6;
}
