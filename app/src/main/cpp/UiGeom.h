#pragma once
#include <algorithm>
#include <cmath>
#include <cstring>
#include <cstdint>
#include <cstdio>
#include <cstdlib>

namespace mdaw::uigeom {

constexpr int EQ_NPTS = 160;
constexpr int EQ_BANDS = 16;

inline float clampf(float x, float lo, float hi) { return x < lo ? lo : (x > hi ? hi : x); }

inline float freqToNorm(float f) {
    const float v = std::max(1.f, f) / 20.f;
    return std::log(v) / std::log(1000.f);
}

inline float normToFreq(float n) {
    return 20.f * std::pow(1000.f, clampf(n, 0.f, 1.f));
}

inline int freqToMidi(float f) {
    return (int)std::lround(69.f + 12.f * std::log2(std::max(1.f, f) / 440.f));
}

// Генерирует готовые экранные вершины (x, y) для Studio EQ за один проход в C++20:
// out layout:
//   [0 .. 319]: pre spectrum (160 * 2)
//   [320 .. 639]: post spectrum (160 * 2)
//   [640 .. 959]: total response (160 * 2)
//   [960 .. 1279]: selected band response (160 * 2)
//   [1280 .. 1311]: 16 band handle (x, y) coords
inline void buildEqGeometry(
    const float* preDb, const float* postDb, const float* respDb, const float* bandDb,
    const float* bandFreqs, const float* bandGains, const float* bandUsed,
    int selBand, float rangeDb, float w, float h, float* out)
{
    const float invPts = 1.f / (float)(EQ_NPTS - 1);
    const float invRange = 1.f / std::max(0.1f, rangeDb);
    const float halfH = 0.5f * h;
    const float* selCurve = (selBand >= 0 && selBand < EQ_BANDS && bandDb)
        ? (bandDb + selBand * EQ_NPTS) : nullptr;

    for (int i = 0; i < EQ_NPTS; i++) {
        const float x = w * (float)i * invPts;
        const float yPre = h * (1.f - clampf((preDb[i] + 90.f) / 90.f, 0.f, 1.f));
        const float yPost = h * (1.f - clampf((postDb[i] + 90.f) / 90.f, 0.f, 1.f));
        const float yResp = halfH * (1.f - clampf(respDb[i] * invRange, -1.2f, 1.2f));
        const float yBand = selCurve
            ? (halfH * (1.f - clampf(selCurve[i] * invRange, -1.2f, 1.2f)))
            : halfH;

        out[i * 2] = x;             out[i * 2 + 1] = yPre;
        out[320 + i * 2] = x;       out[320 + i * 2 + 1] = yPost;
        out[640 + i * 2] = x;       out[640 + i * 2 + 1] = yResp;
        out[960 + i * 2] = x;       out[960 + i * 2 + 1] = yBand;
    }

    for (int b = 0; b < EQ_BANDS; b++) {
        if (bandUsed[b] > 0.5f) {
            const float nx = clampf(freqToNorm(bandFreqs[b]), 0.f, 1.f);
            const float ny = clampf(bandGains[b] * invRange, -1.f, 1.f);
            out[1280 + b * 2] = nx * w;
            out[1280 + b * 2 + 1] = halfH * (1.f - ny);
        } else {
            out[1280 + b * 2] = -1000.f;
            out[1280 + b * 2 + 1] = -1000.f;
        }
    }
}

// Строит экранные координаты верхней и нижней огибающих вейвформы:
// peaks: [min0, max0, min1, max1, ...] (2 * bins floats)
// out: [x0, yTop0, yBot0, x1, yTop1, yBot1, ...] (3 * bins floats)
inline void buildWaveEnvelope(const float* peaks, int bins, float x0, float w, float yTop, float h, float gain, float* out) {
    if (bins <= 0 || !peaks || !out) return;
    const float mid = yTop + 0.5f * h;
    const float amp = 0.5f * h * gain;
    const float step = w / (float)bins;
    for (int i = 0; i < bins; i++) {
        const float lo = clampf(peaks[i * 2], -1.f, 1.f);
        const float hi = clampf(peaks[i * 2 + 1], -1.f, 1.f);
        const float x = x0 + ((float)i + 0.5f) * step;
        const float yt = mid - hi * amp;
        const float yb = mid - lo * amp;
        out[i * 3] = x;
        out[i * 3 + 1] = std::min(yt, mid - 0.5f);
        out[i * 3 + 2] = std::max(yb, mid + 0.5f);
    }
}

// Snap координат/долей к сетке в C++20
inline float snapBeat(float beat, float grid, bool triplet) {
    if (grid <= 1e-6f) return std::max(0.f, beat);
    const float g = triplet ? (grid * (2.f / 3.f)) : grid;
    return std::max(0.f, std::round(beat / g) * g);
}

// Транспозиция с учётом битовой маски лада (12 бит, бит 0 = C)
inline int snapPitchToScale(int pitch, int root, int scaleMask) {
    int p = std::clamp(pitch, 0, 127);
    if (scaleMask <= 0 || scaleMask == 0xFFF) return p;
    for (int d = 0; d <= 12; d++) {
        for (int dir : {-1, 1}) {
            int cand = p + d * dir;
            if (cand < 0 || cand > 127) continue;
            int pc = ((cand - root) % 12 + 12) % 12;
            if ((scaleMask >> pc) & 1) return cand;
        }
    }
    return p;
}

// Обрезает/разрезает блоки аранжировки (stride=10: track, scene, start, len, off, fade, fadeIn, fadeOut, muted, color)
// на треке tid в диапазоне [s0, s1]. Возвращает новое количество блоков.
inline int trimPlaces(const float* in, int count, int maxOut, int tid, float s0, float s1, float* out) {
    if (!in || !out || count <= 0 || maxOut <= 0) return 0;
    int w = 0;
    for (int i = 0; i < count && w < maxOut; i++) {
        const float* b = in + i * 10;
        const int trk = (int)std::lround(b[0]);
        const float st = b[2], ln = b[3], en = st + ln;
        if (trk != tid || en <= s0 + 0.01f || st >= s1 - 0.01f) {
            for (int k = 0; k < 10; k++) out[w * 10 + k] = b[k];
            w++; continue;
        }
        if (st >= s0 - 0.01f && en <= s1 + 0.01f) continue;
        if (st < s0 - 0.01f && en > s1 + 0.01f) {
            for (int k = 0; k < 10; k++) out[w * 10 + k] = b[k];
            out[w * 10 + 3] = s0 - st;
            w++;
            if (w < maxOut) {
                for (int k = 0; k < 10; k++) out[w * 10 + k] = b[k];
                out[w * 10 + 2] = s1;
                out[w * 10 + 3] = en - s1;
                out[w * 10 + 4] = b[4] + (s1 - st);
                w++;
            }
            continue;
        }
        for (int k = 0; k < 10; k++) out[w * 10 + k] = b[k];
        if (st < s0 - 0.01f) {
            out[w * 10 + 3] = s0 - st;
        } else {
            const float d = s1 - st;
            out[w * 10 + 2] = s1;
            out[w * 10 + 3] = en - s1;
            out[w * 10 + 4] = b[4] + d;
        }
        w++;
    }
    return w;
}

// Кривая АЧХ FilterGraph (121 точка Y в экранных координатах)
inline void buildFilterCurve(float p0, float p1, float p2, float h, float* outY121) {
    if (!outY121) return;
    const float cut = 25.f * std::pow(720.f, clampf(p0, 0.f, 1.f));
    const float q = 0.6f + p1 * p1 * 14.f;
    const int mode = std::min(3, std::max(0, (int)(p2 * 4.f)));
    for (int i = 0; i <= 120; i++) {
        const float x01 = (float)i / 120.f;
        const float f = 25.f * std::pow(720.f, x01);
        const float x = f / cut;
        const float re = 1.f - x * x;
        const float im = x / q;
        const float den = std::max(1e-4f, std::sqrt(re * re + im * im));
        float mag = 1.f / den;
        if (mode == 1) mag = (x * x) / den;
        else if (mode == 2) mag = (x / q) / den;
        else if (mode >= 3) mag = std::fabs(re) / den;
        const float db = clampf(20.f * std::log10(std::max(1e-4f, mag)), -30.f, 24.f);
        outY121[i] = h * (1.f - (db + 30.f) / 54.f);
    }
}

// Кривая АЧХ EqGraph (121 точка Y + 6 floats для 3 узлов Low/Mid/High = 127 floats)
inline void buildRackEqCurve(float p0, float p1, float p2, float p3, float p4, float w, float h, float* out127) {
    if (!out127) return;
    const float gl = (p0 - 0.5f) * 30.f, gm = (p1 - 0.5f) * 30.f, gh = (p4 - 0.5f) * 30.f;
    const float fm = 200.f * std::pow(40.f, clampf(p2, 0.f, 1.f));
    const float qm = 0.3f + p3 * 4.f;
    const float sg = 0.7f / qm;
    const float invLn2 = 1.f / std::log(2.f);
    auto dbY = [&](float db) { return h * (1.f - (clampf(db, -15.f, 15.f) + 15.f) / 30.f); };
    for (int i = 0; i <= 120; i++) {
        const float f = 20.f * std::pow(1000.f, (float)i / 120.f);
        const float rLo = f / 120.f, rHi = f / 6000.f;
        const float lo = gl / (1.f + rLo * rLo);
        const float hi = gh * (rHi * rHi) / (1.f + rHi * rHi);
        const float z = std::log(f / fm) * invLn2;
        const float mid = gm * std::exp(-0.5f * (z / sg) * (z / sg));
        out127[i] = dbY(lo + mid + hi);
    }
    out127[121] = w * clampf(freqToNorm(120.f), 0.f, 1.f);  out127[122] = dbY(gl);
    out127[123] = w * clampf(freqToNorm(fm), 0.f, 1.f);    out127[124] = dbY(gm);
    out127[125] = w * clampf(freqToNorm(6000.f), 0.f, 1.f); out127[126] = dbY(gh);
}

// Кусочно-линейное отображение варп-маркеров: cb -> srcBeat (markers: [cb0, sb0, cb1, sb1, ...], уже отсортированы по cb)
inline float warpMapSorted(const float* markers, int count, float start, float cb) {
    float pa = 0.f, pb = start;
    for (int i = 0; i < count; i++) {
        const float ca = markers[i * 2], sb = markers[i * 2 + 1];
        if (cb < ca) {
            const float d = ca - pa;
            return d > 1e-6f ? (pb + (sb - pb) * (cb - pa) / d) : sb;
        }
        pa = ca; pb = sb;
    }
    return pb + (cb - pa);
}

inline float warpInvSorted(const float* markers, int count, float start, float sbIn) {
    float pa = 0.f, pb = start;
    for (int i = 0; i < count; i++) {
        const float ca = markers[i * 2], sb = markers[i * 2 + 1];
        if (sbIn < sb) {
            const float d = sb - pb;
            return std::fabs(d) > 1e-6f ? (pa + (sbIn - pb) * (ca - pa) / d) : ca;
        }
        pa = ca; pb = sb;
    }
    return pa + (sbIn - pb);
}

inline float gridStepBeats(float ppb) {
    constexpr float steps[] = {1.f/256.f, 1.f/128.f, 1.f/64.f, 1.f/32.f, 1.f/16.f, 1.f/8.f, 0.25f, 0.5f, 1.f, 2.f, 4.f, 8.f, 16.f};
    for (float st : steps) if (st * ppb >= 18.f) return st;
    return 32.f;
}

// Парсинг строки позиции/длины: "bar.beat.sub" (например "2.1.1") или десятичного числа долей. Возвращает < 0 при ошибке.
inline float parseBeatText(const char* raw) {
    if (!raw) return -1.f;
    while (*raw == ' ' || *raw == '	') ++raw;
    if (!*raw) return -1.f;
    char buf[64]{};
    int n = 0;
    for (; raw[n] && n < 63; n++) buf[n] = (raw[n] == ',') ? '.' : raw[n];
    while (n > 0 && (buf[n - 1] == ' ' || buf[n - 1] == '	')) buf[--n] = 0;
    int bar = 0, beat = 0, sub = 0;
    char tail = 0;
    if (std::sscanf(buf, "%d.%d.%d%c", &bar, &beat, &sub, &tail) == 3) {
        return std::max(0.f, (bar - 1) * 4.f + (beat - 1) + (sub - 1) * 0.25f);
    }
    char* end = nullptr;
    float v = std::strtof(buf, &end);
    return (end != buf && *end == 0) ? v : -1.f;
}

// Генерация точек автоматизации (stride=4: beat, value, hold(0/1), curve)
// shapeIdx: 1 Sine, 2 Tri, 3 SawUp, 4 SawDown, 5 Square, 6 RampUp, 7 RampDown
inline int buildAutoShape(int shapeIdx, float lo, float s0, float e0, float* outPts) {
    if (shapeIdx <= 0 || !outPts) return 0;
    const float span = std::max(0.25f, e0 - s0);
    auto mapV = [&](float u) { return lo + clampf(u, 0.f, 1.f) * (1.f - lo); };
    auto put = [&](int idx, float b, float v, float hold, float curve) {
        outPts[idx * 4 + 0] = b; outPts[idx * 4 + 1] = v;
        outPts[idx * 4 + 2] = hold; outPts[idx * 4 + 3] = curve;
    };
    if (shapeIdx == 1) {
        for (int k = 0; k <= 16; k++) {
            const float f = (float)k / 16.f;
            put(k, s0 + f * span, mapV(0.5f - 0.5f * std::cos(f * 6.28318530718f)), 0.f, 0.f);
        }
        return 17;
    }
    if (shapeIdx == 2) { put(0, s0, mapV(0.f), 0.f, 0.f); put(1, s0 + span * 0.5f, mapV(1.f), 0.f, 0.f); put(2, e0, mapV(0.f), 0.f, 0.f); return 3; }
    if (shapeIdx == 3) { put(0, s0, mapV(0.f), 0.f, 0.f); put(1, e0 - 0.01f, mapV(1.f), 0.f, 0.f); put(2, e0, mapV(0.f), 1.f, 0.f); return 3; }
    if (shapeIdx == 4) { put(0, s0, mapV(1.f), 0.f, 0.f); put(1, e0 - 0.01f, mapV(0.f), 0.f, 0.f); put(2, e0, mapV(1.f), 1.f, 0.f); return 3; }
    if (shapeIdx == 5) { put(0, s0, mapV(1.f), 1.f, 0.f); put(1, s0 + span * 0.5f, mapV(0.f), 1.f, 0.f); put(2, e0, mapV(1.f), 0.f, 0.f); return 3; }
    if (shapeIdx == 6) { put(0, s0, mapV(0.f), 0.f, 0.45f); put(1, e0, mapV(1.f), 0.f, 0.f); return 2; }
    put(0, s0, mapV(1.f), 0.f, -0.45f); put(1, e0, mapV(0.f), 0.f, 0.f); return 2;
}

// Разрезает блоки (stride=10) в точке at на треке trackId (-1 = все треки)
inline int splitPlacesAtBeat(const float* in, int count, int maxOut, int trackId, float at, bool autoFade, float* out) {
    if (!in || !out || count <= 0) return 0;
    int w = 0;
    for (int i = 0; i < count && w < maxOut; i++) {
        const float* b = in + i * 10;
        const int trk = (int)std::lround(b[0]);
        const float st = b[2], ln = b[3], en = st + ln;
        for (int k = 0; k < 10; k++) out[w * 10 + k] = b[k];
        if ((trackId < 0 || trk == trackId) && at > st + 0.05f && at < en - 0.05f && w + 1 < maxOut) {
            out[w * 10 + 3] = at - st;
            w++;
            for (int k = 0; k < 10; k++) out[w * 10 + k] = b[k];
            out[w * 10 + 2] = at;
            out[w * 10 + 3] = en - at;
            out[w * 10 + 4] = b[4] + (at - st);
            out[w * 10 + 5] = autoFade ? 1.f : 0.f;
        }
        w++;
    }
    return w;
}

inline bool inScaleMask(int mask, int pitch) {
    int pc = ((pitch % 12) + 12) % 12;
    return ((mask >> pc) & 1) != 0;
}

inline int snapPitchToScale(int pitch, int low, int high, int mask, bool scaleLock) {
    int q = std::max(low, std::min(high - 1, pitch));
    if (!scaleLock) return q;
    for (int d = 0; d < 7; d++) {
        if (q + d < high && inScaleMask(mask, q + d)) return q + d;
        if (q - d >= low && inScaleMask(mask, q - d)) return q - d;
    }
    return q;
}

// mode: 0 = full [high-1..low], 1 = fold (used + scale neighbors), 2 = scaleOnly (inKey || used)
inline int buildRollRows(const int* usedPitches, int nUsed, int low, int high, int mask, int mode, int* outRows) {
    if (!outRows || high <= low) return 0;
    bool used[128]{};
    int lo = 127, hi = 0;
    for (int i = 0; i < nUsed; i++) {
        int p = usedPitches[i];
        if (p >= low && p < high) { used[p] = true; lo = std::min(lo, p); hi = std::max(hi, p); }
    }
    bool keep[128]{};
    if (mode == 1) {
        if (lo > hi) {
            for (int p = std::max(low, 48); p <= std::min(high - 1, 84); p++) if (inScaleMask(mask, p)) keep[p] = true;
        } else {
            for (int p = low; p < high; p++) if (used[p]) keep[p] = true;
            for (int p = std::max(low, lo - 3); p <= std::min(high - 1, hi + 3); p++) if (inScaleMask(mask, p)) keep[p] = true;
        }
        bool any = false;
        for (int p = low; p < high; p++) if (keep[p]) any = true;
        if (!any && 60 >= low && 60 < high) keep[60] = true;
    } else if (mode == 2) {
        for (int p = low; p < high; p++) if (inScaleMask(mask, p) || used[p]) keep[p] = true;
    } else {
        for (int p = low; p < high; p++) keep[p] = true;
    }
    int w = 0;
    for (int p = high - 1; p >= low; p--) if (keep[p]) outRows[w++] = p;
    return w;
}

inline float macroCurve(int curve, float x) {
    float v = std::clamp(x, 0.f, 1.f);
    switch (curve) {
        case 1: return v * v;
        case 2: return std::sqrt(v);
        case 3: return v * v * (3.f - 2.f * v);
        case 4: return std::floor(v * 3.99f) / 3.f;
        default: return v;
    }
}

inline int modRouteBase(int r) { return 132 + r * 5; }

inline int findModRoute(const float* cfg, int len, int src, int tgt, int slot, int param) {
    if (!cfg) return -1;
    for (int r = 0; r < 24; r++) {
        int q = modRouteBase(r);
        if (q + 4 >= len) break;
        if ((int)cfg[q + 1] == tgt && (int)cfg[q] == src && (tgt < 6 || ((int)cfg[q + 3] == param && (tgt != 6 || (int)cfg[q + 2] == slot))))
            return r;
    }
    return -1;
}

inline int findFreeModRoute(const float* cfg, int len) {
    if (!cfg) return -1;
    for (int r = 0; r < 24; r++) {
        int q = modRouteBase(r);
        if (q + 4 >= len) break;
        if ((int)cfg[q + 1] == 0) return r;
    }
    return -1;
}

inline int collectKnobMods(const float* cfg, int len, int tgt, int slot, int param, float scale, float* outPairs) {
    if (!cfg || !outPairs) return 0;
    int cnt = 0;
    for (int r = 0; r < 24; r++) {
        int q = modRouteBase(r);
        if (q + 4 >= len) break;
        if ((int)cfg[q + 1] == tgt && (tgt < 6 || ((int)cfg[q + 3] == param && (tgt != 6 || (int)cfg[q + 2] == slot)))) {
            outPairs[cnt * 2] = cfg[q];
            outPairs[cnt * 2 + 1] = cfg[q + 4] * scale;
            cnt++;
        }
    }
    return cnt;
}

inline void layoutTree(const int* ids, const int* parents, const int* flags, int n, float* outXYH) {
    if (!ids || !parents || !flags || !outXYH || n <= 0) return;
    constexpr float CW = 168.f, CH = 74.f, FH = 46.f, GX = 56.f, GY = 14.f;
    std::vector<int> seen(n, 0);
    float row = 0.f;
    auto findIdx = [&](int id) { for (int i = 0; i < n; i++) if (ids[i] == id) return i; return -1; };
    auto place = [&](auto& self, int idx, int d) -> float {
        if (idx < 0 || idx >= n || seen[idx]) return row;
        seen[idx] = 1;
        int myId = ids[idx];
        std::vector<int> kids;
        for (int i = 0; i < n; i++) if (parents[i] == myId) kids.push_back(i);
        std::sort(kids.begin(), kids.end(), [&](int a, int b) {
            int fa = (flags[a] & 2) != 0 ? 1 : 0, fb = (flags[b] & 2) != 0 ? 1 : 0;
            return fa != fb ? fa < fb : ids[a] < ids[b];
        });
        float h = (flags[idx] & 2) != 0 ? FH : CH;
        float x = d * (CW + GX);
        float y = 0.f;
        if (kids.empty()) {
            y = row;
            row += h + GY;
        } else {
            float firstY = 0.f, lastY = 0.f;
            for (size_t k = 0; k < kids.size(); k++) {
                float ky = self(self, kids[k], d + 1);
                if (k == 0) firstY = ky;
                lastY = ky;
            }
            y = 0.5f * (firstY + lastY);
        }
        outXYH[idx * 3] = x; outXYH[idx * 3 + 1] = y; outXYH[idx * 3 + 2] = h;
        return y;
    };
    std::vector<int> roots;
    for (int i = 0; i < n; i++) if (findIdx(parents[i]) < 0) roots.push_back(i);
    std::sort(roots.begin(), roots.end(), [&](int a, int b) { return ids[a] < ids[b]; });
    for (int r : roots) place(place, r, 0);
    for (int i = 0; i < n; i++) if (!seen[i]) place(place, i, 0);
}

// Flat state layout (1695 floats):
// [0..7]: bass, mid, treb, time, web, seedBits, 0, 0
// [8..31]: spk[24]
// [32..57]: ringZ[26], [58..83]: ringRot[26], [84..109]: ringHue[26], [110..135]: ringBass[26]
// [136..1383]: ringShape[26 * 48]
// [1384..1455]: stA[72], [1456..1527]: stZ[72], [1528..1599]: stL[72], [1600..1671]: stH[72]
inline void tunnelInit(float* st) {
    if (!st) return;
    std::memset(st, 0, 1695 * sizeof(float));
    uint32_t seed = 12345u;
    auto rnd = [&]() { seed = seed * 1664525u + 1013904223u; return (float)((seed >> 8) & 0xFFFFFFu) / 16777216.f; };
    for (int r = 0; r < 26; r++) st[32 + r] = (float)r / 26.f;
    for (int i = 0; i < 72; i++) {
        st[1384 + i] = rnd() * 6.2831853f;
        st[1456 + i] = rnd();
        st[1528 + i] = 0.05f + rnd() * 0.16f;
        st[1600 + i] = rnd();
    }
    st[5] = (float)(seed & 0xFFFFu);
}

inline void tunnelStep(float* st, const float* spec, int nb, float speedMul, float dt) {
    if (!st || !spec || nb <= 1) return;
    dt = std::clamp(dt, 0.004f, 0.06f);
    st[3] += dt;
    float time = st[3];
    auto band = [&](int a, int b) {
        int lo = std::clamp(a, 0, nb - 1);
        int hi = std::clamp(b, lo + 1, nb);
        float s = 0.f;
        for (int i = lo; i < hi; i++) s += spec[i];
        return std::clamp((s / (float)(hi - lo) + 72.f) / 64.f, 0.f, 1.f);
    };
    float k = 1.f - std::exp(-dt * 12.f);
    st[0] += (band(1, 18) - st[0]) * k;
    st[1] += (band(18, 110) - st[1]) * k;
    st[2] += (band(110, 230) - st[2]) * k;
    float k2 = 1.f - std::exp(-dt * 18.f);
    for (int i = 0; i < 24; i++) {
        int bi = std::clamp((int)(2 + i * (nb * 0.6f) / 24.f), 0, nb - 1);
        float target = std::clamp((spec[bi] + 72.f) / 66.f, 0.f, 1.f);
        st[8 + i] += (target - st[8 + i]) * k2;
    }
    st[4] = std::clamp((std::sin(time * 0.21f) - 0.15f) / 0.6f, 0.f, 1.f);
    float vel = (0.30f + st[0] * 0.8f + st[2] * 0.2f) * speedMul;
    for (int r = 0; r < 26; r++) {
        st[32 + r] += dt * vel;
        if (st[32 + r] >= 1.f) {
            st[32 + r] -= 1.f;
            st[58 + r] = time * (0.25f + st[1] * 0.6f);
            st[84 + r] = st[2];
            st[110 + r] = st[0];
            for (int i = 0; i < 48; i++) st[136 + r * 48 + i] = st[8 + ((i / 2) % 24)];
        }
    }
    uint32_t seed = (uint32_t)st[5] * 2654435761u + 1013904223u;
    auto rnd = [&]() { seed = seed * 1664525u + 1013904223u; return (float)((seed >> 8) & 0xFFFFFFu) / 16777216.f; };
    for (int i = 0; i < 72; i++) {
        st[1456 + i] += dt * vel * (1.6f + st[1528 + i] * 6.f);
        if (st[1456 + i] - st[1528 + i] > 1.f) {
            st[1384 + i] = rnd() * 6.2831853f;
            st[1456 + i] = rnd() * 0.15f;
            st[1528 + i] = 0.05f + rnd() * 0.16f;
            st[1600 + i] = rnd();
        }
    }
    st[5] = (float)(seed & 0xFFFFu);
}


inline float evalAutoCurve(float f, float cv) {
    if (std::fabs(cv) < 1e-4f) return f;
    if (cv > 0.f) return 1.f - std::pow(std::max(0.f, 1.f - f), 1.f + cv * 3.f);
    return std::pow(std::max(0.f, f), 1.f - cv * 3.f);
}

// Разрешает перекрытия блоков аранжировки вокруг блока keepIdx (stride=10).
// Возвращает новое количество блоков в out (макс. count + 1).
inline int trimOverlappedPlaces(const float* in, int count, int maxOut, int keepIdx, bool autoFade, float* out) {
    if (!in || !out || count <= 0 || maxOut <= 0) return 0;
    if (keepIdx < 0 || keepIdx >= count) {
        int n = std::min(count, maxOut);
        for (int i = 0; i < n * 10; i++) out[i] = in[i];
        return n;
    }
    std::vector<float> buf(in, in + count * 10);
    float* p = buf.data() + keepIdx * 10;
    const int trk = (int)std::lround(p[0]);
    const float s0 = p[2], e0 = p[2] + p[3];
    std::vector<float> extra;
    int w = 0;
    for (int i = 0; i < count && w < maxOut; i++) {
        if (i == keepIdx) continue;
        float* o = buf.data() + i * 10;
        if ((int)std::lround(o[0]) != trk) {
            for (int k = 0; k < 10; k++) out[w * 10 + k] = o[k];
            w++; continue;
        }
        const float os = o[2], oe = o[2] + o[3];
        if (oe <= s0 + 1e-3f || os >= e0 - 1e-3f) {
            for (int k = 0; k < 10; k++) out[w * 10 + k] = o[k];
            w++; continue;
        }
        if (os >= s0 - 1e-3f && oe <= e0 + 1e-3f) {
            continue;
        } else if (os < s0 - 1e-3f && oe > e0 + 1e-3f) {
            float r[10];
            for (int k = 0; k < 10; k++) r[k] = o[k];
            r[2] = e0; r[3] = oe - e0; r[4] = o[4] + (e0 - os);
            o[3] = s0 - os;
            if (autoFade) {
                float xf = std::min(0.125f, std::min(o[3], p[3]) * 0.4f);
                o[5] = 1.f; o[7] = xf; p[5] = 1.f; p[6] = xf;
            }
            for (int k = 0; k < 10; k++) out[w * 10 + k] = o[k];
            w++;
            for (int k = 0; k < 10; k++) extra.push_back(r[k]);
        } else if (os < s0 - 1e-3f) {
            o[3] = std::max(0.0625f, s0 - os);
            if (autoFade) {
                float xf = std::min(0.125f, std::min(o[3], p[3]) * 0.4f);
                o[5] = 1.f; o[7] = xf; p[5] = 1.f; p[6] = xf;
            }
            for (int k = 0; k < 10; k++) out[w * 10 + k] = o[k];
            w++;
        } else {
            const float cut = e0 - os;
            o[2] = e0; o[4] += cut; o[3] = std::max(0.0625f, oe - e0);
            if (autoFade) {
                float xf = std::min(0.125f, std::min(o[3], p[3]) * 0.4f);
                p[5] = 1.f; p[7] = xf; o[5] = 1.f; o[6] = xf;
            }
            for (int k = 0; k < 10; k++) out[w * 10 + k] = o[k];
            w++;
        }
    }
    if (w < maxOut) {
        for (int k = 0; k < 10; k++) out[w * 10 + k] = p[k];
        w++;
    }
    int nExtra = (int)extra.size() / 10;
    for (int i = 0; i < nExtra && w < maxOut; i++) {
        for (int k = 0; k < 10; k++) out[w * 10 + k] = extra[i * 10 + k];
        w++;
    }
    return w;
}

// Строит полилинию (beat, v) огибающей автоматизации из точек pts (stride=4: beat, v, hold, curve).
// Возвращает число точек в outBV (пары float: beat, v).
inline int buildAutoPoly(const float* pts, int count, float maxBeat, float* outBV, int maxOut) {
    if (!pts || !outBV || count <= 0 || maxOut < 3) return 0;
    struct Pt { float b, v, h, c; };
    std::vector<Pt> sp(count);
    for (int i = 0; i < count; i++) sp[i] = {pts[i * 4], pts[i * 4 + 1], pts[i * 4 + 2], pts[i * 4 + 3]};
    std::stable_sort(sp.begin(), sp.end(), [](const Pt& a, const Pt& b) { return a.b < b.b; });
    int w = 0;
    auto push = [&](float b, float v) {
        if (w < maxOut) { outBV[w * 2] = b; outBV[w * 2 + 1] = v; w++; }
    };
    push(0.f, sp[0].v);
    for (int i = 0; i < count; i++) {
        const Pt& p = sp[i];
        if (i > 0) {
            const Pt& prev = sp[i - 1];
            if (prev.h > 0.5f) {
                push(p.b, prev.v);
                push(p.b, p.v);
            } else if (std::fabs(prev.c) > 1e-3f) {
                for (int st = 1; st <= 12; st++) {
                    float f = (float)st / 12.f;
                    float bx = prev.b + (p.b - prev.b) * f;
                    float vy = prev.v + (p.v - prev.v) * evalAutoCurve(f, prev.c);
                    push(bx, vy);
                }
            } else {
                push(p.b, p.v);
            }
        } else {
            push(p.b, p.v);
        }
    }
    push(std::max(maxBeat, sp.back().b), sp.back().v);
    return w;
}

// Хит-тест огибающей: outHit[0] = индекс ближайшей точки (< 1.5 beat) или -1,
// outHit[1] = исходный индекс левой точки не-hold сегмента или -1.
inline void hitAutoLane(const float* pts, int count, float beat, int* outHit2) {
    if (!outHit2) return;
    outHit2[0] = -1; outHit2[1] = -1;
    if (!pts || count <= 0) return;
    int bi = -1; float bd = 1e9f;
    struct IdxPt { int idx; float b, h; };
    std::vector<IdxPt> sp(count);
    for (int i = 0; i < count; i++) {
        float b = pts[i * 4];
        float d = std::fabs(b - beat);
        if (d < bd) { bd = d; bi = i; }
        sp[i] = {i, b, pts[i * 4 + 2]};
    }
    if (bd < 1.5f) outHit2[0] = bi;
    std::stable_sort(sp.begin(), sp.end(), [](const IdxPt& a, const IdxPt& b) { return a.b < b.b; });
    for (int i = 0; i < count - 1; i++) {
        if (sp[i].h <= 0.5f && beat > sp[i].b + 0.1f && beat < sp[i + 1].b - 0.1f) {
            outHit2[1] = sp[i].idx;
            break;
        }
    }
}


// Кривая передаточной характеристики CompGraph (41 точка Y в экранных координатах)
inline void buildCompCurve(float p0, float p1, float kneeDb, int subMode, float h, float* outY41) {
    if (!outY41) return;
    const float th = -60.f + p0 * 60.f;
    const float ratio = 1.f + p1 * p1 * 19.f;
    const float halfK = kneeDb * 0.5f;
    for (int i = 0; i <= 40; i++) {
        const float din = -60.f + 60.f * (float)i / 40.f;
        float gr = 0.f;
        if (subMode == 2) {
            const float under = th - din;
            if (under > 0.f) gr = clampf(under * (1.f - 1.f / std::max(1.01f, ratio * 0.5f)), 0.f, 48.f);
        } else {
            const float over = din - th;
            if (over > halfK) gr = over * (1.f - 1.f / ratio);
            else if (over > -halfK && kneeDb > 0.01f) {
                const float k = over + halfK;
                gr = k * k / (2.f * kneeDb) * (1.f - 1.f / ratio);
            }
        }
        outY41[i] = h * (1.f - clampf((din - gr + 60.f) / 60.f, 0.f, 1.f));
    }
}

// 5 пар (x, y) для превью огибающей ADSR в SamplerAdsrPreview (10 float)
inline void buildAdsrPreview(float a, float d, float s, float r, float w, float h, float pad, float* outXY10) {
    if (!outXY10) return;
    const float uw = std::max(8.f, w - pad * 2.f);
    const float uh = std::max(8.f, h - pad * 2.f);
    const float xA = pad + uw * (0.04f + a * 0.28f);
    const float xD = xA + uw * (0.06f + d * 0.28f);
    const float xS = xD + uw * 0.16f;
    const float xR = std::min(w - pad, xS + uw * (0.06f + r * 0.26f));
    const float yBot = h - pad;
    const float yTop = pad;
    const float ySus = yBot - uh * clampf(s, 0.f, 1.f);
    outXY10[0] = pad; outXY10[1] = yBot;
    outXY10[2] = xA;  outXY10[3] = yTop;
    outXY10[4] = xD;  outXY10[5] = ySus;
    outXY10[6] = xS;  outXY10[7] = ySus;
    outXY10[8] = xR;  outXY10[9] = yBot;
}

// 7 слоёв по 37 точек (x, y) для мини-превью Wavetable (7 * 37 * 2 = 518 float)
inline void buildWtMiniLayers(float x0, float tw, float h, float pos, float warp, float* outXY518) {
    if (!outXY518) return;
    const float pi = 3.14159265358979323846f;
    for (int l = 0; l < 7; l++) {
        const float tNorm = (float)l / 6.f;
        const float yBase = h * (0.28f + tNorm * 0.48f);
        for (int s = 0; s <= 36; s++) {
            const float u = (float)s / 36.f;
            const float uw = clampf(u + warp * 0.25f * std::sin(u * pi * 2.f), 0.f, 1.f);
            const float ph = uw * pi * (2.f + tNorm * 6.f);
            const float y = yBase - (std::sin(ph) * (1.f - tNorm * 0.35f) + 0.35f * std::sin(ph * 2.f + pos * 4.f)) * h * 0.16f;
            const float x = x0 + 6.f + u * (tw - 12.f);
            const int idx = (l * 37 + s) * 2;
            outXY518[idx] = x;
            outXY518[idx + 1] = y;
        }
    }
}


// Хит-тест ноты (notes3: start, dur, pitch): возвращает последний индекс совпавшей ноты или -1
inline int hitNote(const float* notes3, int count, float beat, int pitch, float tol) {
    if (!notes3 || count <= 0) return -1;
    for (int i = count - 1; i >= 0; i--) {
        const float st = notes3[i * 3];
        const float du = notes3[i * 3 + 1];
        const int pt = (int)std::lround(notes3[i * 3 + 2]);
        if (pt == pitch && beat >= st - tol * 0.3f && beat <= st + du + tol) return i;
    }
    return -1;
}

// Лассо-выделение нот (notes3: start, dur, pitch) в экранном прямоугольнике [l, t, r, b].
// Возвращает число выделенных индексов в outIdx (макс. maxOut).
inline int lassoNotes(const float* notes3, int count, const int* rowOf128, float bw, float sx, float rh, float sy,
                      float l, float t, float r, float b, int* outIdx, int maxOut) {
    if (!notes3 || !rowOf128 || !outIdx || count <= 0 || maxOut <= 0) return 0;
    int w = 0;
    for (int k = 0; k < count && w < maxOut; k++) {
        const int pt = (int)std::lround(notes3[k * 3 + 2]);
        if (pt < 0 || pt >= 128) continue;
        const int ri = rowOf128[pt];
        if (ri < 0) continue;
        const float x0 = notes3[k * 3] * bw - sx;
        const float x1 = x0 + notes3[k * 3 + 1] * bw;
        const float y0 = ri * rh - sy;
        const float y1 = y0 + rh;
        if (x1 >= l && x0 <= r && y1 >= t && y0 <= b) outIdx[w++] = k;
    }
    return w;
}

// Попиксельный расчёт огибающей волны через warp-маркеры (mk: count*2, waveMinMax: nb*2).
// Записывает widthPx пар [mn, mx] в outMinMax2; если пиксель пустой/вне клипа -> mn = 2.f, mx = -2.f.
inline void buildWarpedWaveCols(const float* mk, int mkCount, const float* waveMinMax, int nb,
                                int fa, int fb, float srcFpb, float vs, float ppb, float len,
                                int widthPx, float* outMinMax2) {
    if (!outMinMax2 || widthPx <= 0) return;
    if (!waveMinMax || nb <= 0 || fb <= fa || ppb <= 1e-6f) {
        for (int px = 0; px < widthPx; px++) { outMinMax2[px * 2] = 2.f; outMinMax2[px * 2 + 1] = -2.f; }
        return;
    }
    const bool silentLead = (mk && mkCount > 0 && mk[1] <= 1e-5f);
    const float firstBeat = silentLead ? mk[0] : 0.f;
    const float invSpan = (float)nb / (float)(fb - fa);
    for (int px = 0; px < widthPx; px++) {
        const float beatHere = vs + (float)px / ppb;
        if (beatHere < 0.f || beatHere > len || (silentLead && beatHere < firstBeat - 1e-4f)) {
            outMinMax2[px * 2] = 2.f;
            outMinMax2[px * 2 + 1] = -2.f;
            continue;
        }
        const float s0 = warpMapSorted(mk, mkCount, 0.f, beatHere) * srcFpb;
        const float s1 = warpMapSorted(mk, mkCount, 0.f, beatHere + 1.f / ppb) * srcFpb;
        int b0 = std::clamp((int)((std::min(s0, s1) - (float)fa) * invSpan), 0, nb - 1);
        int b1 = std::clamp((int)((std::max(s0, s1) - (float)fa) * invSpan), b0, nb - 1);
        int bEnd = std::min(b1, b0 + 24);
        float mn = 1.f, mx = -1.f;
        for (int b = b0; b <= bEnd; b++) {
            mn = std::min(mn, clampf(waveMinMax[b * 2], -1.f, 1.f));
            mx = std::max(mx, clampf(waveMinMax[b * 2 + 1], -1.f, 1.f));
        }
        outMinMax2[px * 2] = mn;
        outMinMax2[px * 2 + 1] = mx;
    }
}

}  // namespace mdaw::uigeom
