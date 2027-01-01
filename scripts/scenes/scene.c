// SPDX-License-Identifier: GPL-3.0-or-later
// Replaces the scene of the emulated camera (libgooglecamerahwl_impl.so, Android 14 x86_64) by an all-round picture
// with real light. Built without any library and linked at the address of the code that it replaces. See scene.py.
#include <immintrin.h>
#pragma GCC visibility push(hidden)
typedef unsigned char u8; typedef unsigned int u32; typedef unsigned long u64; typedef long i64;

struct Head {                       // the first page of the file, written by scene.py
    double start;                   // when the turning starts, in seconds of the system's uptime
    float seconds, yaw, turn;       // the direction then, and how far it turns, in radians
    float pitch, roll;
    float gain;                     // electrons per second for a value of 1
    float shot, read;               // noise: variance = shot * electrons + read^2
    float amp[2][3], freq[2][3];    // shake of the hand in radians and Hz: to the side, up and down
    float focal, bend, dark;        // of the lens, for the corner of the picture
    float readout;                  // seconds from the first line to the last
    float longest;                  // seconds above which automatic exposure raises ISO
    float ae[37];                   // seconds at ISO 100 that automatic exposure chooses, every 10 degrees
    int w, h;                       // the picture is wound around a cylinder, w pixels all round
    int sw, sh, phases;             // somebody who walks through, in several phases of a step
    float sx, sy, speed, period, rate;      // from sx on, in pixels and seconds, and phases per second
    u32 gauss, pixels, sprite;      // where these start
};
struct Mine {
    u64 mark; const u8 *base; u64 random; int n; float cx, cy, corner, scale, noise2;
    float m[3][3], yaw, vu, vv, du[8], dv[8], su[8]; const u8 *walker; };
#define F(s, at) (*(float *)((u8 *)(s) + (at)))
#define I(s, at) (*(int *)((u8 *)(s) + (at)))
#define L(s, at) (*(i64 *)((u8 *)(s) + (at)))
#define MARK 0x5245414c43414d32ul
#define PI 3.14159265f

extern int find(const void *metadata, u32 tag, void *entry);
extern float exp2f(float), sinf(float);

static __attribute__((noinline)) i64 sys(i64 n, i64 a, i64 b, i64 c, i64 d, i64 e) {
    register i64 r10 asm("r10") = d, r8 asm("r8") = e, r9 asm("r9") = 0; i64 r;
    asm volatile("syscall" : "=a"(r) : "a"(n), "D"(a), "S"(b), "d"(c), "r"(r10), "r"(r8), "r"(r9) : "rcx", "r11", "memory");
    return r;
}
static __attribute__((noinline)) const struct Head *map(void) {
    i64 fd = sys(257, -100, (i64)"/dev/scene/scene.bin", 0, 0, 0);
    if (fd < 0) return 0;
    i64 p = sys(9, 0, 88 << 20, 1, 1, fd);
    sys(3, fd, 0, 0, 0, 0);
    return p < 0 && p > -4096 ? 0 : (const struct Head *)p;
}
static __attribute__((noinline)) float side(const struct Head *h, double t) {
    float part = (float)(t - h->start) / h->seconds;
    return h->yaw + h->turn * (part < 0 ? 0 : part > 1 ? 1 : part);
}
static __attribute__((noinline)) float shake(const struct Head *h, int axis, double t) {
    float sum = 0;
    for (int k = 0; k < 3; k++) {
        double turns = t * h->freq[axis][k];
        sum += h->amp[axis][k] * sinf(2 * PI * (float)(turns - (double)(i64)turns));
    }
    return sum;
}

// EmulatedScene::CalculateScene, once per picture
void calculate(void *s, i64 now, int steady) {
    struct Mine *m = s;
    if (m->mark != MARK) { m->mark = MARK; m->base = (const u8 *)map(); }
    const struct Head *h = (const struct Head *)m->base;
    if (!h) return;
    m->random = (now | 1) * 6364136223846793005ul;
    float exposure = F(s, 0x6cc), k = h->w / (2 * PI);
    int n = 1 + (int)(exposure * 150);
    m->n = n = n > 8 ? 8 : n;
    double t = now * 1e-9;
    float still = steady > 1 ? 1.f / steady : 1;
    float yaw = m->yaw = side(h, t), up0 = 0;
    for (int i = 0; i < n; i++, t += exposure / n) {
        m->du[i] = (side(h, t) - yaw + still * shake(h, 0, t)) * k;
        m->dv[i] = still * shake(h, 1, t) * k;
        double u = t / h->period;
        m->su[i] = h->sx + h->speed * (float)((u - (double)(i64)u) * h->period);
    }
    t = now * 1e-9;
    m->vu = (side(h, t + 0.01) - yaw + still * (shake(h, 0, t + 0.01) - shake(h, 0, t))) * k * 100 * h->readout;
    m->vv = still * (shake(h, 1, t + 0.01) - shake(h, 1, t)) * k * 100 * h->readout;
    if (h->phases) m->walker = m->base + h->sprite + (i64)((i64)(t * h->rate) % h->phases) * h->sw * h->sh * 8;
    float sr = sinf(h->roll), cr = sinf(h->roll + PI / 2), sp = sinf(h->pitch), cp = sinf(h->pitch + PI / 2);
    m->m[0][0] = cr; m->m[0][1] = -sr; m->m[0][2] = 0;
    m->m[1][0] = sr * cp; m->m[1][1] = cr * cp; m->m[1][2] = -sp;
    m->m[2][0] = sr * sp; m->m[2][1] = cr * sp; m->m[2][2] = cp;
    m->cx = (I(s, 0x69c) - 1) / 2.f;
    m->cy = (I(s, 0x6a0) - 1) / 2.f;
    m->corner = 1 / (m->cx * m->cx + m->cy * m->cy);
    m->scale = h->gain * exposure / n;
    m->noise2 = h->read * h->read;
}

static inline __m128 unpack(u32 p) {            // nine bits for each colour and five for their common exponent
    union { u32 i; float f; } e = { ((p >> 27) + 103) << 23 };
    __m128 v = _mm_cvtepi32_ps(_mm_and_si128(_mm_set1_epi32(p), _mm_setr_epi32(511, 511 << 9, 511 << 18, 0)));
    return _mm_mul_ps(_mm_mul_ps(v, _mm_setr_ps(1, 1.f / 512, 1.f / 262144, 0)), _mm_set1_ps(e.f));
}
static inline __m128 half(const u8 *p) { return _mm_cvtph_ps(_mm_loadl_epi64((const __m128i *)p)); }
static inline __m128 mix(__m128 a, __m128 b, __m128 c, __m128 d, float x, float y) {
    __m128 fx = _mm_set1_ps(x);
    a = _mm_add_ps(a, _mm_mul_ps(fx, _mm_sub_ps(b, a)));
    c = _mm_add_ps(c, _mm_mul_ps(fx, _mm_sub_ps(d, c)));
    return _mm_add_ps(a, _mm_mul_ps(_mm_set1_ps(y), _mm_sub_ps(c, a)));
}
static __attribute__((noinline)) __m128 look(const struct Head *h, float u, float v) {
    const u32 *p = (const u32 *)((const u8 *)h + h->pixels);
    if (v < 0) v = 0;
    if (v > h->h - 1.01f) v = h->h - 1.01f;
    int x = _mm_cvttss_si32(_mm_floor_ps(_mm_set_ss(u))), y = (int)v;
    float fx = u - x;
    int a = x & (h->w - 1), b = (x + 1) & (h->w - 1);           // w is a power of two
    p += (i64)y * h->w;
    return mix(unpack(p[a]), unpack(p[b]), unpack(p[h->w + a]), unpack(p[h->w + b]), fx, v - y);
}
static __attribute__((noinline)) __m128 pass(const struct Head *h, const u8 *p, __m128 v, float x, float y) {
    if (x < 0 || y < 0 || x >= h->sw - 1 || y >= h->sh - 1) return v;
    int ix = (int)x, iy = (int)y;
    i64 w = h->sw * 8;
    p += iy * w + ix * 8;
    __m128 c = mix(half(p), half(p + 8), half(p + w), half(p + w + 8), x - ix, y - iy);     // colour * cover, cover
    return _mm_add_ps(c, _mm_mul_ps(v, _mm_sub_ps(_mm_set1_ps(1), _mm_shuffle_ps(c, c, 0xff))));
}

static __attribute__((noinline)) int *pixel(void *s, int noisy) {
    struct Mine *m = s;
    const struct Head *h = (const struct Head *)m->base;
    int *out = &I(s, 0x6e8);
    if (m->mark != MARK || !h) { _mm_storeu_si128((__m128i *)out, _mm_set1_epi32(400)); return out; }
    // The sensor lies on its side in an upright phone.
    float line = I(s, 0x6a8) - m->cy, x = -line, y = I(s, 0x6a4) - m->cx;
    float r2 = (x * x + y * y) * m->corner, grow = (1 - h->bend * r2) / h->focal;
    __m128 q = _mm_add_ps(_mm_mul_ps(_mm_set1_ps(x * grow), _mm_setr_ps(m->m[0][0], m->m[1][0], m->m[2][0], 0)),
               _mm_add_ps(_mm_mul_ps(_mm_set1_ps(y * grow), _mm_setr_ps(m->m[0][1], m->m[1][1], m->m[2][1], 0)),
                          _mm_setr_ps(m->m[0][2], m->m[1][2], m->m[2][2], 0)));
    float right = q[0], down = q[1], ahead = q[2];
    float a = right / ahead, b = a * a, k = h->w / (2 * PI);
    // The angle to the side, within 0.00001 for up to 45 degrees.
    a *= 0.99997726f + b * (-0.33262347f + b * (0.19354346f + b * (-0.11643287f + b * (0.05265332f - b * 0.0117212f))));
    float u = (a + m->yaw + PI) * k - 0.5f, v = down / _mm_cvtss_f32(_mm_sqrt_ss(_mm_set_ss(right * right + ahead * ahead)));
    v = v * k + h->h * 0.5f - 0.5f;
    float at = line * 0.5f / m->cy;             // later lines see the phone where it has moved to
    u += m->vu * at;
    v += m->vv * at;
    __m128 sum = _mm_setzero_ps();
    for (int i = 0; i < m->n; i++) {
        float su = u + m->du[i], sv = v + m->dv[i];
        __m128 c = look(h, su, sv);
        if (h->phases) {
            float off = su - m->su[i];
            off -= h->w * _mm_cvtss_f32(_mm_floor_ps(_mm_set_ss(off / h->w)));
            c = pass(h, m->walker, c, off, sv - h->sy);
        }
        sum = _mm_add_ps(sum, c);
    }
    __m128 e = _mm_mul_ps(sum, _mm_set1_ps(m->scale * (1 - h->dark * r2)));
    e = _mm_min_ps(e, _mm_set1_ps(4000));
    if (noisy) {
        u64 r = m->random = m->random * 6364136223846793005ul + 1442695040888963407ul;
        const float *g = (const float *)(m->base + h->gauss);
        __m128 z = _mm_setr_ps(g[r >> 48], g[(r >> 32) & 0xffff], g[(r >> 16) & 0xffff], 0);
        __m128 var = _mm_add_ps(_mm_mul_ps(e, _mm_set1_ps(h->shot)), _mm_set1_ps(m->noise2));
        e = _mm_add_ps(e, _mm_mul_ps(z, _mm_sqrt_ps(var)));
    }
    __m128i w = _mm_cvtps_epi32(_mm_max_ps(e, _mm_setzero_ps()));
    _mm_storeu_si128((__m128i *)out, _mm_shuffle_epi32(w, 0x94));       // red, green, green, blue
    return out;
}

// GetPixelElectrons and GetPixelElectronsColumn. CaptureRaw adds noise of its own, so it gets none from here.
extern char raw_start[], raw_end[];
int *across(void *s) {
    char *from = __builtin_return_address(0);
    int *r = pixel(s, from < raw_start || from >= raw_end);
    I(s, 0x6a4)++;
    return r;
}
int *down(void *s) { int *r = pixel(s, 1); I(s, 0x6a8)++; return r; }

// EmulatedRequestState::CompensateAE: takes the exposure for the present direction, plus the app's correction.
struct Entry { u64 index; u32 tag, type; u64 count; const int *data; };
int expose(void *s) {
    struct Entry e;
    float want = 0.01f, longest = 1 / 15.f;
    const struct Head *h = map();
    if (h) {
        i64 now[2];
        sys(228, 1, (i64)now, 0, 0, 0);
        float at = side(h, now[0] + now[1] * 1e-9) * (18 / PI) + 18;
        at -= 36 * _mm_cvtss_f32(_mm_floor_ps(_mm_set_ss(at / 36)));
        int i = (int)at;
        want = h->ae[i] + (at - i) * (h->ae[i + 1] - h->ae[i]);
        longest = h->longest;
        sys(11, (i64)h, 88 << 20, 0, 0, 0);
    }
    if (((u8 *)s)[0x2ce] == 1) want = L(s, 0x330) * 1e-9f;      // locked by the app
    else L(s, 0x330) = (i64)(want * 1e9f);
    if (((u8 *)s)[0x26c]) {
        if (!find((void *)L(s, 0x30), 0x10001, &e) && e.count == 1) I(s, 0x270) = *e.data;
        want *= exp2f((float)I(s, 0x270) * I(s, 0x264) / I(s, 0x268));
    }
    int most = I(s, 0x350), iso = 100;
    float time = want;
    if (time > longest) {
        iso = (int)(100 * want / longest);
        if (iso > most) iso = most;
        time = want * 100 / iso;
    }
    i64 ns = (i64)(time * 1e9f);
    if (ns > L(s, 0x360)) ns = L(s, 0x360);
    if (ns < L(s, 0x358)) ns = L(s, 0x358);
    L(s, 0x370) = ns;
    I(s, 0x380) = iso;
    if (L(s, 0x378) < ns) L(s, 0x378) = ns;
    return 0;
}
