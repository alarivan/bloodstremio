// Registers the GLES renderer during `dlopen`, for the zero-Java `NativeActivity` APK.
#include "android_renderer.h"
#include "gles_android.h"

__attribute__((constructor)) static void blood_android_bootstrap_gles(void) {
    blood_android_set_renderer_ops(blood_android_gles_renderer_ops());
}
