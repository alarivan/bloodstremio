// Reel's OpenGL ES renderer and the calls the host and Blood make into it.
#pragma once

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#include "android_renderer.h"

const BloodAndroidRendererOps *blood_android_gles_renderer_ops(void);
// The event time (CLOCK_MONOTONIC ns) of a remote press, for the next frame's latency log.
void reel_gl_mark_input(int64_t event_ns);
// A decoded image asked for through `reel_home_want_images`; `pixels` is NULL when it failed.
void reel_gl_image(const char *url, const void *pixels, uint32_t w, uint32_t h, uint32_t stride, bool rgb565);

// The scene Blood sends after anything changes, in logical dp: see `reel.android.Screen`. Items
// belong to the last group begun; a group's offset and `top`..`bottom` clip apply to them.
void reel_scene_begin(const uint8_t *backdrop, size_t len);
void reel_scene_group(uint32_t id, uint32_t lane, float dx, float dy, float top, float bottom);
void reel_scene_box(float x, float y, float w, float h, float radius, float ring, uint32_t color, uint32_t end, float soft);
void reel_scene_image(float x, float y, float w, float h, float radius, const uint8_t *url, size_t len);
void reel_scene_text(float x, float y, float size, uint32_t face, uint32_t color, const uint8_t *text, size_t len);
void reel_scene_end(void);
// The width of `text` at `size` dp in font slot `face`.
float reel_measure(const uint8_t *text, size_t len, float size, uint32_t face);
