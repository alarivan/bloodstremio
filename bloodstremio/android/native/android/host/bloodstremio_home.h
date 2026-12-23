// The bridge between `HomeActivity` (which fetches and decodes) and the native side.
#pragma once

#include <android/native_activity.h>
#include <stdbool.h>

// Registers the Java natives on the activity's class. Called from `ANativeActivity_onCreate`.
void bloodstremio_home_attach(ANativeActivity *activity);
void bloodstremio_home_detach(ANativeActivity *activity);
// The images the screen still lacks, most urgent first; `wide` marks backdrop art.
void bloodstremio_home_want_images(const char *const *urls, const bool *wide, int n);

// Implemented by `native_activity.c`: hands a home update to Blood, and asks for a frame.
void bloodstremio_host_update(const uint8_t *data, size_t len);
void bloodstremio_host_redraw(void);
