// The bridge between Java (which fetches, decodes and plays) and the native side.
//
// Java -> native: `Brain.digest` runs Blood's parsers on any thread; `HomeActivity.nativeUpdate`
// and `nativeImage` deliver results on the UI thread. Native -> Java (UI thread): the images the
// screen lacks and the screens' effects.
#include <android/bitmap.h>
#include <android/log.h>
#include <stdlib.h>
#include <string.h>

#include "gles_android.h"
#include "bloodstremio_home.h"

#define LOG(...) __android_log_print(ANDROID_LOG_INFO, "BloodstremioHome", __VA_ARGS__)

// Implemented in Blood (`android/exports.blood`); answers through `bloodstremio_emit`.
extern bool bloodstremio_digest(uint32_t op, const uint8_t *a, size_t a_len, const uint8_t *b, size_t b_len,
                        const uint8_t *c, size_t c_len);

static JavaVM *g_vm;
static jobject g_activity;
static jmethodID g_want_images, g_effect;
// Where the running `bloodstremio_digest` puts its answer on this thread.
static _Thread_local JNIEnv *t_env;
static _Thread_local jbyteArray t_out;

void bloodstremio_emit(const uint8_t *data, size_t len) {
    if (!t_env) return;
    t_out = (*t_env)->NewByteArray(t_env, (jsize)len);
    if (t_out) (*t_env)->SetByteArrayRegion(t_env, t_out, 0, (jsize)len, (const jbyte *)data);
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
    t_env = env;
    t_out = NULL;
    bool ok = bloodstremio_digest((uint32_t)op, (const uint8_t *)p[0], (size_t)n[0], (const uint8_t *)p[1], (size_t)n[1],
                          (const uint8_t *)p[2], (size_t)n[2]);
    jbyteArray out = ok ? t_out : NULL;
    t_env = NULL;
    t_out = NULL;
    for (int i = 0; i < 3; i++)
        if (p[i]) (*env)->ReleaseByteArrayElements(env, in[i], p[i], JNI_ABORT);
    return out;
}

static void native_update(JNIEnv *env, jobject self, jbyteArray update) {
    (void)self;
    jsize n = (*env)->GetArrayLength(env, update);
    jbyte *p = (*env)->GetByteArrayElements(env, update, NULL);
    if (!p) return;
    bloodstremio_host_update((const uint8_t *)p, (size_t)n);
    (*env)->ReleaseByteArrayElements(env, update, p, JNI_ABORT);
}

// URLs cross as UTF-8 bytes: JNI strings would re-encode the emoji of `txt:` lines.
static void native_image(JNIEnv *env, jobject self, jbyteArray url, jobject bitmap) {
    (void)self;
    jsize n = (*env)->GetArrayLength(env, url);
    char *u = malloc((size_t)n + 1);
    if (!u) return;
    (*env)->GetByteArrayRegion(env, url, 0, n, (jbyte *)u);
    u[n] = 0;
    AndroidBitmapInfo info;
    void *pixels = NULL;
    if (bitmap && AndroidBitmap_getInfo(env, bitmap, &info) == 0 &&
        (info.format == ANDROID_BITMAP_FORMAT_RGB_565 || info.format == ANDROID_BITMAP_FORMAT_RGBA_8888) &&
        AndroidBitmap_lockPixels(env, bitmap, &pixels) == 0) {
        bloodstremio_gl_image(u, pixels, info.width, info.height, info.stride, info.format == ANDROID_BITMAP_FORMAT_RGB_565);
        AndroidBitmap_unlockPixels(env, bitmap);
    } else {
        bloodstremio_gl_image(u, NULL, 0, 0, 0, false);
    }
    free(u);
    bloodstremio_host_redraw();
}

// `System.loadLibrary` from `Brain`, whichever activity comes first.
jint bloodstremio_jni_onload(JavaVM *vm) {
    JNIEnv *env = NULL;
    if ((*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6) != JNI_OK) return JNI_ERR;
    jclass brain = (*env)->FindClass(env, "app/bloodstremio/tv/Brain");
    const JNINativeMethod natives[] = { { "digest", "(I[B[B[B)[B", (void *)brain_digest } };
    if (!brain || (*env)->RegisterNatives(env, brain, natives, 1) != 0) return JNI_ERR;
    return JNI_VERSION_1_6;
}

void bloodstremio_home_attach(ANativeActivity *activity) {
    JNIEnv *env = activity->env;
    g_vm = activity->vm;
    jclass cls = (*env)->GetObjectClass(env, activity->clazz);
    const JNINativeMethod natives[] = {
        { "nativeUpdate", "([B)V", (void *)native_update },
        { "nativeImage", "([BLandroid/graphics/Bitmap;)V", (void *)native_image },
    };
    if ((*env)->RegisterNatives(env, cls, natives, 2) != 0) {
        (*env)->ExceptionClear(env);
        LOG("RegisterNatives failed");
    }
    g_want_images = (*env)->GetMethodID(env, cls, "wantImages", "([[B[Z)V");
    if (!g_want_images) (*env)->ExceptionClear(env);
    g_effect = (*env)->GetMethodID(env, cls, "effect", "([B)V");
    if (!g_effect) (*env)->ExceptionClear(env);
    if (g_activity) (*env)->DeleteGlobalRef(env, g_activity);
    g_activity = (*env)->NewGlobalRef(env, activity->clazz);
    (*env)->DeleteLocalRef(env, cls);
}

void bloodstremio_home_detach(ANativeActivity *activity) {
    JNIEnv *env = activity->env;
    if (g_activity && (*env)->IsSameObject(env, g_activity, activity->clazz)) {
        (*env)->DeleteGlobalRef(env, g_activity);
        g_activity = NULL;
    }
}

// The UI thread's environment, when there is an activity to call.
static JNIEnv *ui_env(void) {
    JNIEnv *env = NULL;
    if (!g_activity || !g_vm || (*g_vm)->GetEnv(g_vm, (void **)&env, JNI_VERSION_1_6) != JNI_OK) return NULL;
    return env;
}

void bloodstremio_home_want_images(const char *const *urls, const bool *wide, int n) {
    JNIEnv *env = ui_env();
    if (!env || !g_want_images || (*env)->PushLocalFrame(env, n + 8) != 0) return;
    jobjectArray list = (*env)->NewObjectArray(env, n, (*env)->FindClass(env, "[B"), NULL);
    jbooleanArray flags = (*env)->NewBooleanArray(env, n);
    for (int i = 0; list && flags && i < n; i++) {
        jsize len = (jsize)strlen(urls[i]);
        jbyteArray url = (*env)->NewByteArray(env, len);
        if (!url) break;
        (*env)->SetByteArrayRegion(env, url, 0, len, (const jbyte *)urls[i]);
        (*env)->SetObjectArrayElement(env, list, i, url);
        jboolean w = wide[i];
        (*env)->SetBooleanArrayRegion(env, flags, i, 1, &w);
    }
    if (list && flags) (*env)->CallVoidMethod(env, g_activity, g_want_images, list, flags);
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
    (*env)->PopLocalFrame(env, NULL);
}

// Called by Blood with something the screens ask of the platform (`bloodstremio.core.Effect` as JSON).
void bloodstremio_effect(const uint8_t *json, size_t len) {
    JNIEnv *env = ui_env();
    if (!env || !g_effect || (*env)->PushLocalFrame(env, 4) != 0) return;
    jbyteArray bytes = (*env)->NewByteArray(env, (jsize)len);
    if (bytes) {
        (*env)->SetByteArrayRegion(env, bytes, 0, (jsize)len, (const jbyte *)json);
        (*env)->CallVoidMethod(env, g_activity, g_effect, bytes);
    }
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
    (*env)->PopLocalFrame(env, NULL);
}
