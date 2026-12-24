// Bloodstremio's OpenGL ES renderer and the calls the host and Blood make into it.
//
// Blood describes each screen as a scene (`bloodstremio_scene_*`): a backdrop and groups of boxes, images
// and text at their resting places. `draw()` paints it on the UI thread at vsync rate, sliding each
// group from where the previous scene left it (matched by id), without running Blood again. Images
// are asked for by URL from Java (`bloodstremio_home.c`) and arrive as decoded bitmaps. Every entry point
// runs on the NativeActivity UI thread.
#include <EGL/egl.h>
#include <GLES3/gl3.h>
#include <android/log.h>
#include <android/native_window.h>
#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>

#include "../../ui_clips.h"
#include "android_renderer.h"
#include "gles_android.h"
#include "bloodstremio_home.h"
#include "text_android.h"
#include "text_atlas_android.h"

#define LOG(...) __android_log_print(ANDROID_LOG_INFO, "BloodstremioGl", __VA_ARGS__)
// Wide enough for the hero's title and description lines at 2 px/dp.
#define ATLAS_DIM 2048u
#define MAX_TEXT_QUADS 4096u
#define MAX_GROUPS 24u
#define MAX_ITEMS 512u
#define MAX_TEXTURES 96u
#define ARENA_BYTES 32768u
#define MEASURES 1024u
#define SLIDE_NS 180000000ll
#define WRAP_DP 480.0f // a longer sideways move is a row going round
#define FADE_NS 250000000ll
#define RETRY_NS 30000000000ll // a picture that failed is asked for again after this

typedef struct { uint32_t off, len; } Str;
enum { ITEM_BOX, ITEM_IMAGE, ITEM_TEXT };
typedef struct {
    uint8_t kind;
    float x, y, w, h; // text: w is the size
    float radius, ring, soft;
    uint32_t color, face, end;
    Str text; // an image's URL
} Item;
typedef struct {
    uint32_t id, lane;
    float dx, dy, top, bottom;
    uint32_t first, n;
} Group;

typedef struct {
    Str backdrop;
    uint32_t ngroups, nitems, used;
    Group groups[MAX_GROUPS];
    Item items[MAX_ITEMS];
    char arena[ARENA_BYTES];
} Scene;

typedef struct { float x_from, y_from, x_to, y_to; } Motion;

typedef struct {
    uint64_t hash;
    char *url;
    GLuint tex;
    uint32_t w, h;
    bool wide;
    int64_t failed_ns; // 0: has not failed
    uint32_t seen;
} Texture;

struct BloodAndroidRenderer {
    ANativeWindow *window;
    EGLDisplay dpy;
    EGLSurface surface;
    EGLContext ctx;
    uint32_t width_px, height_px;
    float scale;
    GLuint text_prog, box_prog, back_prog;
    GLint text_vp, text_aa, text_off;
    GLint box_vp, box_rect, box_uv, box_radius, box_ring, box_color, box_textured;
    GLint box_end, box_soft;
    GLint back_vp, back_uv, back_fade;
    GLuint text_vao, box_vao, text_vbo, atlas_tex;
    BloodAndroidTextAtlas *atlas;
    BloodAndroidTextQuad *quads;
    uint32_t band_first[MAX_GROUPS + 1]; // group g's text quads are [band_first[g], band_first[g + 1])
    Texture textures[MAX_TEXTURES];
    uint32_t scene_seq;
    Motion motion[MAX_GROUPS];
    uint64_t backdrop;  // hash of the backdrop on screen, 0 for none
    int64_t fade_start; // 0: fully shown
    int64_t slide_start; // 0: starts at the next draw
    bool sliding, dirty;
    uint64_t dropped;
    int64_t last_swap_ns;
    uint32_t anim_frames;
    float anim_max_ms, anim_cpu_max_ms, anim_cpu_sum_ms;
    int64_t anim_first_ns;
};

// --- process-wide state: the JVM, text shaping and the latest scene ---

static JavaVM *g_vm;
static BloodAndroidText *g_text;
static BloodAndroidRenderer *g_current;
// The scene being received, and the one on screen.
static Scene g_next, g_scene;
static int64_t g_input_ns;
static bool g_home_logged, g_images_logged;
static struct { uint64_t key; float width; } g_measures[MEASURES];

static int64_t mono_ns(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return (int64_t)t.tv_sec * 1000000000ll + t.tv_nsec;
}

// Milliseconds since this process was forked, on the boot clock.
static long since_process_start_ms(void) {
    char buf[512];
    FILE *f = fopen("/proc/self/stat", "r");
    if (!f) return -1;
    size_t n = fread(buf, 1, sizeof(buf) - 1, f);
    fclose(f);
    buf[n] = 0;
    char *p = strrchr(buf, ')');
    unsigned long long start = 0;
    if (!p) return -1;
    p += 2;
    for (int field = 3; field < 22 && p; field++) p = strchr(p, ' '), p = p ? p + 1 : p;
    if (!p || sscanf(p, "%llu", &start) != 1) return -1;
    struct timespec now;
    clock_gettime(CLOCK_BOOTTIME, &now);
    long long now_ms = now.tv_sec * 1000ll + now.tv_nsec / 1000000;
    return (long)(now_ms - (long long)(start * 1000ull / (unsigned long long)sysconf(_SC_CLK_TCK)));
}

void bloodstremio_gl_mark_input(int64_t event_ns) { g_input_ns = event_ns; }

static uint64_t hash_bytes(uint64_t h, const void *p, size_t n) {
    for (const uint8_t *b = p; n--; b++) h = (h ^ *b) * 1099511628211ull;
    return h;
}
#define HASH_SEED 1469598103934665603ull

float bloodstremio_measure(const uint8_t *text, size_t len, float size, uint32_t face) {
    if (!len) return 0.0f;
    uint64_t key = hash_bytes(hash_bytes(hash_bytes(HASH_SEED, &size, sizeof(size)), &face, sizeof(face)), text, len);
    size_t slot = (size_t)(key % MEASURES);
    if (g_measures[slot].key == key) return g_measures[slot].width;
    if (!g_text && g_vm) g_text = blood_android_text_create(g_vm);
    float width = g_text ? blood_android_text_measure(g_text, text, len, size, face, NULL, 0u) : 0.0f;
    g_measures[slot].key = key;
    g_measures[slot].width = width;
    return width;
}

// --- the scene Blood sends ---

static Str keep(const uint8_t *p, size_t n) {
    Str s = { g_next.used, 0 };
    // `used` may equal ARENA_BYTES, so nothing is subtracted past it.
    if (n >= ARENA_BYTES - g_next.used) return s;
    memcpy(g_next.arena + g_next.used, p, n);
    g_next.arena[g_next.used + n] = 0;
    s.len = (uint32_t)n;
    g_next.used += (uint32_t)n + 1u;
    return s;
}

static const char *str_of(const Scene *s, Str v) { return s->arena + v.off; }

static uint64_t url_hash(const Scene *s, Str url) { return hash_bytes(HASH_SEED, str_of(s, url), url.len); }

void bloodstremio_scene_begin(const uint8_t *backdrop, size_t len) {
    g_next.used = g_next.ngroups = g_next.nitems = 0;
    g_next.backdrop = keep(backdrop, len);
}

void bloodstremio_scene_group(uint32_t id, uint32_t lane, float dx, float dy, float top, float bottom) {
    if (g_next.ngroups == MAX_GROUPS) return;
    g_next.groups[g_next.ngroups++] = (Group){ id, lane, dx, dy, top, bottom, g_next.nitems, 0 };
}

// Items belong to the last group begun.
static Item *item(uint8_t kind, float x, float y, float w, float h) {
    if (!g_next.ngroups || g_next.nitems == MAX_ITEMS) return NULL;
    g_next.groups[g_next.ngroups - 1].n++;
    Item *it = &g_next.items[g_next.nitems++];
    *it = (Item){ .kind = kind, .x = x, .y = y, .w = w, .h = h };
    return it;
}

void bloodstremio_scene_box(float x, float y, float w, float h, float radius, float ring, uint32_t color, uint32_t end, float soft) {
    Item *it = item(ITEM_BOX, x, y, w, h);
    if (it) it->radius = radius, it->ring = ring, it->color = color, it->end = end, it->soft = soft;
}

void bloodstremio_scene_image(float x, float y, float w, float h, float radius, const uint8_t *url, size_t len) {
    Item *it = item(ITEM_IMAGE, x, y, w, h);
    if (it) it->radius = radius, it->text = keep(url, len);
}

void bloodstremio_scene_text(float x, float y, float size, uint32_t face, uint32_t color, const uint8_t *text, size_t len) {
    Item *it = item(ITEM_TEXT, x, y, size, 0.0f);
    if (it) it->face = face, it->color = color, it->text = keep(text, len);
}

// --- textures ---

static Texture *texture_find(BloodAndroidRenderer *r, uint64_t hash) {
    for (uint32_t i = 0; i < MAX_TEXTURES; i++)
        if (r->textures[i].url && r->textures[i].hash == hash) return &r->textures[i];
    return NULL;
}

// The entry for `url`, evicting the one unused for longest when the cache is full.
static Texture *texture_slot(BloodAndroidRenderer *r, const char *url, size_t len) {
    uint64_t hash = hash_bytes(HASH_SEED, url, len);
    Texture *t = texture_find(r, hash);
    if (!t) {
        for (uint32_t i = 0; i < MAX_TEXTURES; i++) {
            Texture *c = &r->textures[i];
            if (c->url && c->seen == r->scene_seq) continue;
            if (!t || !c->url || (t->url && c->seen < t->seen)) t = c;
            if (!c->url) break;
        }
        if (!t) return NULL;
        if (t->tex) glDeleteTextures(1, &t->tex);
        free(t->url);
        *t = (Texture){ .hash = hash, .url = strdup(url) };
    }
    t->seen = r->scene_seq;
    return t;
}

static bool wanted(const Texture *t, int64_t now) {
    return t && !t->tex && (!t->failed_ns || now - t->failed_ns > RETRY_NS);
}

static void want_images(BloodAndroidRenderer *r) {
    static const char *urls[1 + MAX_ITEMS];
    static bool wide[1 + MAX_ITEMS];
    int n = 0;
    r->scene_seq++;
    int64_t now = mono_ns();
    float vw = r->width_px / r->scale, vh = r->height_px / r->scale;
    if (g_scene.backdrop.len) {
        Texture *t = texture_slot(r, str_of(&g_scene, g_scene.backdrop), g_scene.backdrop.len);
        if (wanted(t, now)) { urls[n] = t->url; wide[n++] = true; }
    }
    // What is on screen first, then what one more press would bring in.
    for (int visible = 1; visible >= 0; visible--) {
        for (uint32_t g = 0; g < g_scene.ngroups; g++) {
            const Group *group = &g_scene.groups[g];
            for (uint32_t i = group->first; i < group->first + group->n; i++) {
                const Item *it = &g_scene.items[i];
                if (it->kind != ITEM_IMAGE || !it->text.len) continue;
                float x = it->x + group->dx, y = it->y + group->dy;
                bool on = x + it->w > 0.0f && x < vw && y < fminf(group->bottom, vh) && y + it->h > group->top;
                if (on != (visible == 1)) continue;
                Texture *t = texture_slot(r, str_of(&g_scene, it->text), it->text.len);
                if (wanted(t, now)) { urls[n] = t->url; wide[n++] = false; }
            }
        }
    }
    bloodstremio_home_want_images(urls, wide, n);
}

void bloodstremio_gl_image(const char *url, const void *pixels, uint32_t w, uint32_t h, uint32_t stride, bool rgb565) {
    BloodAndroidRenderer *r = g_current;
    if (!r) return;
    Texture *t = texture_find(r, hash_bytes(HASH_SEED, url, strlen(url)));
    if (!t || t->tex) return;
    r->dirty = true;
    if (!pixels) {
        t->failed_ns = mono_ns();
        return;
    }
    t->w = w;
    t->h = h;
    glGenTextures(1, &t->tex);
    glBindTexture(GL_TEXTURE_2D, t->tex);
    glTexStorage2D(GL_TEXTURE_2D, 1, rgb565 ? GL_RGB565 : GL_RGBA8, w, h);
    glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
    glPixelStorei(GL_UNPACK_ROW_LENGTH, stride / (rgb565 ? 2 : 4));
    glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, w, h, rgb565 ? GL_RGB : GL_RGBA,
                    rgb565 ? GL_UNSIGNED_SHORT_5_6_5 : GL_UNSIGNED_BYTE, pixels);
    glPixelStorei(GL_UNPACK_ROW_LENGTH, 0);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
}

// --- text ---

// Shapes every group's text at its resting place, group by group: draw band g is group g.
static void shape(BloodAndroidRenderer *r) {
    static TextRun runs[MAX_ITEMS];
    static uint8_t bytes[ARENA_BYTES];
    uint32_t n = 0, used = 0;
    for (uint32_t g = 0; g < g_scene.ngroups; g++) {
        const Group *group = &g_scene.groups[g];
        for (uint32_t i = group->first; i < group->first + group->n; i++) {
            const Item *it = &g_scene.items[i];
            if (it->kind != ITEM_TEXT || !it->text.len) continue;
            TextRun *run = &runs[n++];
            memset(run, 0, sizeof(*run));
            // The rect is what the run is clipped to: wide enough to never cut it.
            const float rect[4] = { it->x, it->y, 1000.0f, it->w * 1.4f };
            const uint32_t clip[4] = { UI_NO_CLIP, g, 0, 0 };
            memcpy(&run->rect, rect, sizeof(rect));
            memcpy(&run->clip, clip, sizeof(clip));
            memcpy(bytes + used, str_of(&g_scene, it->text), it->text.len);
            run->byte_off = used;
            run->byte_len = it->text.len;
            used += it->text.len;
            run->size_milli = (uint16_t)lroundf(it->w * 16.0f); // the atlas counts sizes in 1/16 dp
            run->face = (uint8_t)it->face;
            run->align = UI_RUN_BANDED | UI_RUN_CLIP_INDEX;
            for (int c = 0; c < 4; c++) run->rgba[c] = (uint8_t)(it->color >> (24 - 8 * c));
        }
    }
    uint32_t base = 0, over = 0;
    if (!r->atlas || !blood_android_text_atlas_shape(r->atlas, runs, n, bytes, used, NULL, 0, r->quads, MAX_TEXT_QUADS, &base, &over))
        base = 0;
    uint32_t q = 0;
    for (uint32_t band = 0; band <= MAX_GROUPS; band++) {
        while (q < base && r->quads[q].band < band) q++;
        r->band_first[band] = q;
    }
    uint32_t y0 = 0, y1 = 0;
    if (r->atlas && blood_android_text_atlas_take_dirty(r->atlas, &y0, &y1) && y1 > y0) {
        const uint8_t *px = blood_android_text_atlas_pixels(r->atlas, NULL);
        glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
        glBindTexture(GL_TEXTURE_2D, r->atlas_tex);
        glTexSubImage2D(GL_TEXTURE_2D, 0, 0, y0, ATLAS_DIM, y1 - y0, GL_RED, GL_UNSIGNED_BYTE, px + (size_t)y0 * ATLAS_DIM);
    }
    glBindBuffer(GL_ARRAY_BUFFER, r->text_vbo);
    glBufferData(GL_ARRAY_BUFFER, base * sizeof(*r->quads), r->quads, GL_STREAM_DRAW);
}

// --- motion ---

static float mix(float a, float b, float t) { return a + (b - a) * t; }

static float ease(float t) {
    float u = 1.0f - t;
    return 1.0f - u * u * u;
}

static float slide_t(const BloodAndroidRenderer *r, int64_t now) {
    if (!r->sliding || r->slide_start == 0) return r->sliding ? 0.0f : 1.0f;
    float t = (float)(now - r->slide_start) / (float)SLIDE_NS;
    return t >= 1.0f ? 1.0f : ease(t);
}

// Each group starts from where it is drawn now; groups new to the scene come along vertically with
// the others of their lane.
static void aim(BloodAndroidRenderer *r, float t) {
    Motion old[MAX_GROUPS], next[MAX_GROUPS];
    memcpy(old, r->motion, sizeof(old));
    int found[MAX_GROUPS];
    bool moving = false;
    for (uint32_t i = 0; i < g_next.ngroups; i++) {
        found[i] = -1;
        for (uint32_t j = 0; j < g_scene.ngroups; j++)
            if (g_scene.groups[j].id == g_next.groups[i].id) found[i] = (int)j;
    }
    for (uint32_t i = 0; i < g_next.ngroups; i++) {
        const Group *group = &g_next.groups[i];
        Motion *m = &next[i];
        m->x_to = group->dx;
        m->y_to = group->dy;
        if (found[i] >= 0) {
            const Motion *o = &old[found[i]];
            m->x_from = mix(o->x_from, o->x_to, t);
            m->y_from = mix(o->y_from, o->y_to, t);
        } else {
            m->x_from = m->x_to;
            m->y_from = m->y_to;
            for (uint32_t k = 0; group->lane && k < g_next.ngroups; k++) {
                if (g_next.groups[k].lane != group->lane || found[k] < 0) continue;
                m->y_from -= g_next.groups[k].dy - old[found[k]].y_to;
                break;
            }
        }
        // Going round from one end of a row to the other jumps: there is nothing drawn in between.
        if (fabsf(m->x_from - m->x_to) > WRAP_DP) m->x_from = m->x_to;
        moving |= fabsf(m->y_from - m->y_to) > 0.5f || fabsf(m->x_from - m->x_to) > 0.5f;
    }
    memcpy(r->motion, next, sizeof(next));
    r->sliding = moving;
    r->slide_start = 0;
}

static void apply_scene(BloodAndroidRenderer *r) {
    float t = slide_t(r, mono_ns());
    aim(r, t);
    memcpy(&g_scene, &g_next, offsetof(Scene, arena) + g_next.used);
    shape(r);
    want_images(r);
    r->dirty = true;
}

void bloodstremio_scene_end(void) {
    if (g_current) apply_scene(g_current);
}

// --- shaders ---

static const char *const k_text_vs =
    "#version 300 es\nprecision highp float;\n"
    "uniform vec2 vp; uniform vec2 off;\n"
    "layout(location=0) in vec4 in_rect; layout(location=1) in vec4 in_uv; layout(location=2) in vec4 in_color;\n"
    "out vec2 v_uv; flat out vec4 v_color;\n"
    "void main() {\n"
    // The atlas hands linear premultiplied colours; this surface blends in sRGB.
    "  vec3 u = in_color.a > 0.0 ? clamp(in_color.rgb / in_color.a, 0.0, 1.0) : vec3(0.0);\n"
    "  vec3 s = mix(u * 12.92, 1.055 * pow(u, vec3(1.0 / 2.4)) - 0.055, step(0.0031308, u));\n"
    "  v_color = vec4(s * in_color.a, in_color.a);\n"
    "  vec2 corner = vec2((gl_VertexID & 1), (gl_VertexID >> 1));\n"
    "  v_uv = mix(in_uv.xy, in_uv.zw, corner);\n"
    "  vec2 ndc = (in_rect.xy + off + in_rect.zw * corner) / vp * 2.0 - 1.0;\n"
    "  gl_Position = vec4(ndc.x, -ndc.y, 0.0, 1.0);\n"
    "}\n";

static const char *const k_text_fs =
    "#version 300 es\nprecision mediump float;\n"
    "uniform sampler2D atlas;\n"
    "in highp vec2 v_uv; flat in vec4 v_color; out vec4 color;\n"
    "void main() { color = v_color * texture(atlas, v_uv).r; }\n";

// A rounded rect: a flat colour, a cover-fit image (premultiplied; posters are opaque), or with
// `ring` > 0 an outline that wide.
static const char *const k_box_vs =
    "#version 300 es\nprecision highp float;\n"
    "uniform vec2 vp; uniform vec4 rect; uniform vec2 uv_scale; uniform float soft;\n"
    "out vec2 v_p, v_uv;\n"
    "void main() {\n"
    "  vec2 corner = vec2((gl_VertexID & 1), (gl_VertexID >> 1));\n"
    "  v_p = (corner - 0.5) * (rect.zw + 2.0 * soft); v_uv = 0.5 + (corner - 0.5) * uv_scale;\n"
    "  vec2 ndc = (rect.xy + rect.zw * 0.5 + v_p) / vp * 2.0 - 1.0;\n"
    "  gl_Position = vec4(ndc.x, -ndc.y, 0.0, 1.0);\n"
    "}\n";

static const char *const k_box_fs =
    "#version 300 es\nprecision highp float;\n"
    "uniform sampler2D tex; uniform vec4 rect; uniform float radius, ring, aa, textured, soft; uniform vec4 tint, tint2;\n"
    "in vec2 v_p, v_uv; out vec4 color;\n"
    "void main() {\n"
    "  vec2 q = abs(v_p) - (rect.zw * 0.5 - radius);\n"
    "  float d = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - radius;\n"
    "  float cov = clamp(0.5 - d / (2.0 * aa), 0.0, 1.0);\n"
    "  if (ring > 0.0) cov *= clamp(0.5 + (d + ring) / (2.0 * aa), 0.0, 1.0);\n"
    "  if (soft > 0.0) cov = 1.0 - smoothstep(-soft, soft, d);\n"
    "  color = (textured > 0.5 ? texture(tex, v_uv) : mix(tint, tint2, v_uv.x)) * cov;\n"
    "}\n";

// The hero art, dimmed into the background towards the text and the rows. Opaque: it replaces the clear.
static const char *const k_back_vs =
    "#version 300 es\nprecision highp float;\n"
    "uniform vec2 uv_scale;\n"
    "out vec2 v_uv, v_screen;\n"
    "void main() {\n"
    "  vec2 corner = vec2((gl_VertexID & 1), (gl_VertexID >> 1));\n"
    "  v_screen = corner; v_uv = 0.5 + (corner - 0.5) * uv_scale;\n"
    "  gl_Position = vec4(corner.x * 2.0 - 1.0, 1.0 - corner.y * 2.0, 0.0, 1.0);\n"
    "}\n";

#define BG_R 0.055f
#define BG_G 0.055f
#define BG_B 0.067f

static const char *const k_back_fs =
    "#version 300 es\nprecision mediump float;\n"
    "uniform sampler2D tex; uniform float fade;\n"
    "in highp vec2 v_uv; in highp vec2 v_screen; out vec4 color;\n"
    "void main() {\n"
    "  float k = mix(0.16, 0.62, smoothstep(0.15, 0.75, v_screen.x)) * (1.0 - smoothstep(0.34, 0.66, v_screen.y));\n"
    "  color = vec4(mix(vec3(0.055, 0.055, 0.067), texture(tex, v_uv).rgb, k * fade), 1.0);\n"
    "}\n";

static GLuint compile(GLenum kind, const char *src) {
    GLuint s = glCreateShader(kind);
    glShaderSource(s, 1, &src, NULL);
    glCompileShader(s);
    GLint ok = 0;
    glGetShaderiv(s, GL_COMPILE_STATUS, &ok);
    if (!ok) {
        char log[1024];
        glGetShaderInfoLog(s, sizeof(log), NULL, log);
        LOG("shader: %s", log);
        glDeleteShader(s);
        return 0;
    }
    return s;
}

static GLuint program(const char *vs, const char *fs) {
    GLuint v = compile(GL_VERTEX_SHADER, vs), f = compile(GL_FRAGMENT_SHADER, fs);
    if (!v || !f) return 0;
    GLuint p = glCreateProgram();
    glAttachShader(p, v);
    glAttachShader(p, f);
    glLinkProgram(p);
    glDeleteShader(v);
    glDeleteShader(f);
    GLint ok = 0;
    glGetProgramiv(p, GL_LINK_STATUS, &ok);
    if (!ok) {
        char log[1024];
        glGetProgramInfoLog(p, sizeof(log), NULL, log);
        LOG("link: %s", log);
        return 0;
    }
    return p;
}

// --- text source for the atlas ---

static bool src_rasterize(void *ctx, const uint8_t *text, uint64_t len, float pt, uint32_t face, float scale,
                          BloodAndroidTextBitmap *out) {
    return blood_android_text_rasterize(ctx, text, len, pt, face, NULL, 0u, scale, out);
}
static bool src_metrics(void *ctx, float pt, uint32_t face, float out[4]) {
    return blood_android_text_font_metrics(ctx, pt, face, out);
}

// --- ops ---

static void gl_destroy(BloodAndroidRenderer *r);

static BloodAndroidRenderer *gl_create(ANativeWindow *window, uint32_t w_px, uint32_t h_px, float scale) {
    if (!window || !w_px || !h_px || !(scale > 0.0f)) return NULL;
    BloodAndroidRenderer *r = calloc(1, sizeof(*r));
    if (!r) return NULL;
    r->window = window;
    r->width_px = w_px;
    r->height_px = h_px;
    r->scale = scale;
    r->dpy = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    const EGLint cfg_attr[] = { EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT, EGL_SURFACE_TYPE, EGL_WINDOW_BIT,
                                EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_NONE };
    const EGLint ctx_attr[] = { EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE };
    EGLConfig cfg;
    EGLint n = 0, format = 0;
    if (r->dpy == EGL_NO_DISPLAY || !eglInitialize(r->dpy, NULL, NULL) ||
        !eglChooseConfig(r->dpy, cfg_attr, &cfg, 1, &n) || n < 1) goto fail;
    eglGetConfigAttrib(r->dpy, cfg, EGL_NATIVE_VISUAL_ID, &format);
    ANativeWindow_setBuffersGeometry(window, 0, 0, format);
    r->surface = eglCreateWindowSurface(r->dpy, cfg, window, NULL);
    r->ctx = eglCreateContext(r->dpy, cfg, EGL_NO_CONTEXT, ctx_attr);
    if (r->surface == EGL_NO_SURFACE || r->ctx == EGL_NO_CONTEXT || !eglMakeCurrent(r->dpy, r->surface, r->surface, r->ctx)) goto fail;
    eglSwapInterval(r->dpy, 1);

    r->text_prog = program(k_text_vs, k_text_fs);
    r->box_prog = program(k_box_vs, k_box_fs);
    r->back_prog = program(k_back_vs, k_back_fs);
    if (!r->text_prog || !r->box_prog || !r->back_prog) goto fail;
    r->text_vp = glGetUniformLocation(r->text_prog, "vp");
    r->text_off = glGetUniformLocation(r->text_prog, "off");
    r->box_vp = glGetUniformLocation(r->box_prog, "vp");
    r->box_rect = glGetUniformLocation(r->box_prog, "rect");
    r->box_uv = glGetUniformLocation(r->box_prog, "uv_scale");
    r->box_radius = glGetUniformLocation(r->box_prog, "radius");
    r->box_ring = glGetUniformLocation(r->box_prog, "ring");
    r->box_color = glGetUniformLocation(r->box_prog, "tint");
    r->box_end = glGetUniformLocation(r->box_prog, "tint2");
    r->box_soft = glGetUniformLocation(r->box_prog, "soft");
    r->box_textured = glGetUniformLocation(r->box_prog, "textured");
    r->back_uv = glGetUniformLocation(r->back_prog, "uv_scale");
    r->back_fade = glGetUniformLocation(r->back_prog, "fade");
    glUseProgram(r->box_prog);
    glUniform1f(glGetUniformLocation(r->box_prog, "aa"), 0.5f / fmaxf(scale, 1.0f));

    GLuint vaos[2];
    glGenVertexArrays(2, vaos);
    glGenBuffers(1, &r->text_vbo);
    r->text_vao = vaos[0];
    r->box_vao = vaos[1];
    glBindVertexArray(r->text_vao);
    for (GLuint a = 0; a <= 2; a++) glEnableVertexAttribArray(a), glVertexAttribDivisor(a, 1);

    glGenTextures(1, &r->atlas_tex);
    glBindTexture(GL_TEXTURE_2D, r->atlas_tex);
    glTexStorage2D(GL_TEXTURE_2D, 1, GL_R8, ATLAS_DIM, ATLAS_DIM);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
    glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);

    if (!g_text && g_vm) g_text = blood_android_text_create(g_vm);
    if (g_text) {
        const BloodAndroidTextSource src = { g_text, src_rasterize, src_metrics, blood_android_text_free_bitmap };
        r->atlas = blood_android_text_atlas_create(ATLAS_DIM, scale, &src);
    }
    r->quads = malloc(MAX_TEXT_QUADS * sizeof(*r->quads));
    if (!r->quads) goto fail;
    LOG("GLES %s on %s", glGetString(GL_VERSION), glGetString(GL_RENDERER));
    g_current = r;
    r->dirty = true;
    return r;
fail:
    LOG("renderer creation failed: egl 0x%x", eglGetError());
    gl_destroy(r);
    return NULL;
}

static void gl_resize(BloodAndroidRenderer *r, uint32_t w_px, uint32_t h_px, float scale) {
    if (!r || !w_px || !h_px || !(scale > 0.0f)) return;
    r->width_px = w_px;
    r->height_px = h_px;
    r->scale = scale;
    r->dirty = true;
    if (r->atlas) blood_android_text_atlas_set_scale(r->atlas, scale);
}

static void gl_destroy(BloodAndroidRenderer *r) {
    if (!r) return;
    if (g_current == r) g_current = NULL;
    if (r->atlas) blood_android_text_atlas_destroy(r->atlas);
    for (uint32_t i = 0; i < MAX_TEXTURES; i++) free(r->textures[i].url); // textures die with the context
    if (r->dpy != EGL_NO_DISPLAY) {
        eglMakeCurrent(r->dpy, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
        if (r->ctx != EGL_NO_CONTEXT) eglDestroyContext(r->dpy, r->ctx);
        if (r->surface != EGL_NO_SURFACE) eglDestroySurface(r->dpy, r->surface);
        eglTerminate(r->dpy);
    }
    free(r->quads);
    free(r);
}

static void tint(GLint uniform, uint32_t color) {
    const float a = (float)(color & 255u) / 255.0f;
    glUniform4f(uniform, (float)(color >> 24) / 255.0f * a, (float)(color >> 16 & 255u) / 255.0f * a,
                (float)(color >> 8 & 255u) / 255.0f * a, a);
}

static void box(BloodAndroidRenderer *r, float x, float y, float w, float h, float radius, float ring, uint32_t color, uint32_t end, float soft) {
    glUniform4f(r->box_rect, x, y, w, h);
    glUniform1f(r->box_radius, radius);
    glUniform1f(r->box_ring, ring);
    glUniform1f(r->box_textured, 0.0f);
    glUniform1f(r->box_soft, soft);
    glUniform2f(r->box_uv, 1, 1);
    tint(r->box_color, color);
    tint(r->box_end, end);
    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
}

// The part of a `w`x`h` image that covers a box of aspect `aspect`.
static void cover(uint32_t w, uint32_t h, float aspect, float uv[2]) {
    float img = (float)w / (float)h;
    uv[0] = aspect < img ? aspect / img : 1.0f;
    uv[1] = aspect < img ? 1.0f : img / aspect;
}

static void draw_text(BloodAndroidRenderer *r, uint32_t group, float dx, float dy) {
    uint32_t first = r->band_first[group], end = r->band_first[group + 1];
    if (end <= first) return;
    const GLsizei stride = sizeof(BloodAndroidTextQuad);
    const size_t off = first * sizeof(BloodAndroidTextQuad);
    glUseProgram(r->text_prog);
    glUniform2f(r->text_off, dx, dy);
    glBindTexture(GL_TEXTURE_2D, r->atlas_tex);
    glBindVertexArray(r->text_vao);
    glBindBuffer(GL_ARRAY_BUFFER, r->text_vbo);
#define F4(loc, field) glVertexAttribPointer(loc, 4, GL_FLOAT, GL_FALSE, stride, (const void *)(off + offsetof(BloodAndroidTextQuad, field)))
    F4(0, rect); F4(1, uv); F4(2, color);
#undef F4
    glDrawArraysInstanced(GL_TRIANGLE_STRIP, 0, 4, end - first);
}

// Its boxes and images, then its text. False while an image on screen is still on its way.
static bool draw_group(BloodAndroidRenderer *r, uint32_t g, float t, float vw, float vh) {
    const Group *group = &g_scene.groups[g];
    const Motion *m = &r->motion[g];
    float dx = mix(m->x_from, m->x_to, t), dy = mix(m->y_from, m->y_to, t);
    bool ready = true;
    float top = fmaxf(group->top, 0.0f), bottom = fminf(group->bottom, vh);
    glScissor(0, (GLint)(r->height_px - ceilf(bottom * r->scale)), r->width_px,
              (GLsizei)ceilf((bottom - top) * r->scale));
    glUseProgram(r->box_prog);
    glBindVertexArray(r->box_vao);
    for (uint32_t i = group->first; i < group->first + group->n; i++) {
        const Item *it = &g_scene.items[i];
        if (it->kind == ITEM_TEXT) continue;
        float x = it->x + dx, y = it->y + dy;
        if (x >= vw || x + it->w <= 0.0f || y >= bottom || y + it->h <= top) continue;
        if (it->kind == ITEM_BOX) {
            box(r, x, y, it->w, it->h, it->radius, it->ring, it->color, it->end, it->soft);
            continue;
        }
        Texture *tex = it->text.len ? texture_find(r, url_hash(&g_scene, it->text)) : NULL;
        if (tex && tex->tex) {
            float uv[2];
            cover(tex->w, tex->h, it->w / it->h, uv);
            glBindTexture(GL_TEXTURE_2D, tex->tex);
            glUniform2fv(r->box_uv, 1, uv);
            glUniform4f(r->box_rect, x, y, it->w, it->h);
            glUniform1f(r->box_radius, it->radius);
            glUniform1f(r->box_ring, 0.0f);
            glUniform1f(r->box_soft, 0.0f);
            glUniform1f(r->box_textured, 1.0f);
            glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
        } else {
            // No placeholder behind a rendered line of text.
            if (it->radius > 0.0f) box(r, x, y, it->w, it->h, it->radius, 0.0f, 0x1E1E24FF, 0x1E1E24FF, 0);
            ready &= !it->text.len || (tex && tex->failed_ns);
        }
    }
    draw_text(r, g, dx, dy);
    return ready;
}

static bool gl_draw(BloodAndroidRenderer *r) {
    if (!r) return false;
    int64_t start = mono_ns();
    if (!r->dirty && !r->sliding && !r->fade_start) return false;
    if (r->sliding && r->slide_start == 0) {
        r->slide_start = start - 16666667; // the first frame already shows motion
        r->anim_frames = 0;
        r->anim_max_ms = r->anim_cpu_max_ms = r->anim_cpu_sum_ms = 0.0f;
        r->anim_first_ns = 0;
    }
    float t = slide_t(r, start);
    float vw = r->width_px / r->scale, vh = r->height_px / r->scale;

    // Swap the backdrop only once its art is here, so the old one never blinks out.
    Texture *back = NULL;
    uint64_t want = g_scene.backdrop.len ? url_hash(&g_scene, g_scene.backdrop) : 0;
    if (want != r->backdrop) {
        Texture *next = want ? texture_find(r, want) : NULL;
        if (!want || (next && (next->tex || next->failed_ns))) {
            r->backdrop = want;
            r->fade_start = want ? start : 0;
        }
    }
    if (r->backdrop) {
        back = texture_find(r, r->backdrop);
        if (back) back->seen = r->scene_seq;
    }

    glViewport(0, 0, r->width_px, r->height_px);
    glDisable(GL_BLEND);
    if (back && back->tex) {
        float fade = r->fade_start ? (float)(start - r->fade_start) / (float)FADE_NS : 1.0f;
        if (fade >= 1.0f) fade = 1.0f, r->fade_start = 0;
        float uv[2];
        cover(back->w, back->h, vw / vh, uv);
        glUseProgram(r->back_prog);
        glBindVertexArray(r->box_vao);
        glBindTexture(GL_TEXTURE_2D, back->tex);
        glUniform2fv(r->back_uv, 1, uv);
        glUniform1f(r->back_fade, fade);
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
    } else {
        r->fade_start = 0;
        glClearColor(BG_R, BG_G, BG_B, 1.0f);
        glClear(GL_COLOR_BUFFER_BIT);
    }
    glEnable(GL_BLEND);

    glUseProgram(r->text_prog);
    glUniform2f(r->text_vp, vw, vh);
    glUseProgram(r->box_prog);
    glUniform2f(r->box_vp, vw, vh);
    bool ready = true;
    glEnable(GL_SCISSOR_TEST);
    for (uint32_t g = 0; g < g_scene.ngroups; g++) ready &= draw_group(r, g, t, vw, vh);
    glDisable(GL_SCISSOR_TEST);

    float cpu_ms = (float)(mono_ns() - start) / 1e6f;
    if (!eglSwapBuffers(r->dpy, r->surface)) {
        r->dropped++;
        return false;
    }
    int64_t now = mono_ns();
    r->dirty = false;
    if (g_input_ns) {
        LOG("input_to_swap_ms=%.1f cpu_ms=%.1f event_ns=%lld", (double)(now - g_input_ns) / 1e6, (double)cpu_ms,
            (long long)g_input_ns);
        g_input_ns = 0;
    }
    // More than a notice on screen: the home itself.
    if (g_scene.nitems > 4 && !g_home_logged) {
        g_home_logged = true;
        LOG("home_ms=%ld", since_process_start_ms());
    }
    if (g_scene.nitems > 4 && ready && !g_images_logged) {
        g_images_logged = true;
        LOG("images_ms=%ld", since_process_start_ms());
    }
    if (r->sliding) {
        r->anim_frames++;
        r->anim_cpu_sum_ms += cpu_ms;
        if (cpu_ms > r->anim_cpu_max_ms) r->anim_cpu_max_ms = cpu_ms;
        if (r->anim_first_ns) {
            float gap = (float)(now - r->last_swap_ns) / 1e6f;
            if (gap > r->anim_max_ms) r->anim_max_ms = gap;
        } else {
            r->anim_first_ns = now;
        }
        if (t >= 1.0f) {
            r->sliding = false;
            LOG("slide frames=%u span_ms=%.1f max_gap_ms=%.1f cpu_avg_ms=%.2f cpu_max_ms=%.2f", r->anim_frames,
                (double)(now - r->anim_first_ns) / 1e6, (double)r->anim_max_ms,
                (double)(r->anim_cpu_sum_ms / r->anim_frames), (double)r->anim_cpu_max_ms);
        }
    }
    r->last_swap_ns = now;
    return r->sliding || r->fade_start;
}

static float gl_measure(BloodAndroidRenderer *r, const uint8_t *p, uint64_t n, float pt, uint32_t weight,
                        const uint8_t *family, uint64_t len) {
    return r && g_text ? blood_android_text_measure(g_text, p, n, pt, weight, family, len) : 0.0f;
}
static bool gl_font_metrics(BloodAndroidRenderer *r, float pt, uint32_t face, float out[4]) {
    return r && g_text && blood_android_text_font_metrics(g_text, pt, face, out);
}
static uint64_t gl_dropped(BloodAndroidRenderer *r) { return r ? r->dropped : 0; }
static void gl_on_activity_create(JavaVM *vm) { g_vm = vm; }

static const BloodAndroidRendererOps k_gles_ops = {
    .create = gl_create,
    .resize = gl_resize,
    .destroy = gl_destroy,
    .measure_text = gl_measure,
    .font_metrics = gl_font_metrics,
    .dropped_frames = gl_dropped,
    .on_activity_create = gl_on_activity_create,
    .draw = gl_draw,
};

const BloodAndroidRendererOps *blood_android_gles_renderer_ops(void) { return &k_gles_ops; }
