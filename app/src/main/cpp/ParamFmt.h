#pragma once
// ParamFmt.h — C++20 форматирование значений и подписей параметров FX, Compressor/Compactor/Duck, Sampler и Wavetable.
#include <algorithm>
#include <cmath>
#include <cstdio>
#include <string>
#include <vector>
#include <cstdint>
#include <cstring>

namespace mdaw::pfmt {

inline std::string fmtHz(float x) {
    char b[32];
    if (x >= 1000.f) std::snprintf(b, sizeof(b), "%.2fk", x / 1000.f);
    else std::snprintf(b, sizeof(b), "%.0f", x);
    return b;
}

inline std::string fmtMs(float ms) {
    char b[32];
    if (ms >= 1000.f) std::snprintf(b, sizeof(b), "%.2f s", ms / 1000.f);
    else std::snprintf(b, sizeof(b), "%.0f ms", ms);
    return b;
}

inline std::string fmtFx(int type, int i, float v) {
    v = std::clamp(v, 0.f, 1.f);
    char b[48];
    if (type == 0 && i == 2) {
        static const char* m[4] = {"LP", "HP", "BP", "Notch"};
        return m[std::min(3, (int)(v * 4.f))];
    }
    if (type == 1 && i == 1) { std::snprintf(b, sizeof(b), "%.1f:1", 1.f + v * v * 19.f); return b; }
    if (type == 27 && i == 0) { std::snprintf(b, sizeof(b), "%+.1f dB", (v - 0.5f) * 48.f); return b; }
    if (type == 8 && i == 0) {
        static const char* d[7] = {"1/16", "1/8", "1/8.", "1/4", "1/4.", "1/2", "1 bar"};
        return d[std::min(6, (int)(v * 7.f))];
    }
    struct Spec { float lo, hi; const char* u; int dec; bool exp; };
    Spec sp{0.f, 100.f, "%", 0, false};
    bool has = true;
    if (type == 0 && i == 0) sp = {25.f, 18000.f, "Hz", 0, true};
    else if (type == 1 && i == 0) sp = {-60.f, 0.f, "dB", 1, false};
    else if (type == 1 && i == 2) sp = {0.1f, 100.f, "ms", 1, true};
    else if (type == 1 && i == 3) sp = {10.f, 1000.f, "ms", 0, true};
    else if (type == 1 && i == 4) sp = {0.f, 24.f, "dB", 1, false};
    else if (type == 2 && (i == 0 || i == 1 || i == 4)) sp = {-15.f, 15.f, "dB", 1, false};
    else if (type == 2 && i == 2) sp = {200.f, 8000.f, "Hz", 0, true};
    else if (type == 2 && i == 5) sp = {20.f, 500.f, "Hz", 0, true};
    else if (type == 17 && (i == 2 || i == 3 || i == 6 || i == 7)) sp = {-12.f, 12.f, "dB", 1, false};
    else if (type == 19 && i == 1) sp = {20.f, 20000.f, "Hz", 0, true};
    else if (type == 19 && i == 2) sp = {0.1f, 10.f, "", 2, true};
    else if (type == 19 && i == 3) sp = {-100.f, 100.f, "%", 0, false};
    else if (type == 20 && i == 2) sp = {0.f, 200.f, "%", 0, false};
    else if (type == 22 && i == 0) sp = {-12.f, 12.f, "dB", 1, false};
    else if (type == 21 && i == 6) sp = {0.f, 24.f, "st", 0, false};
    else has = false;

    if (!has) { std::snprintf(b, sizeof(b), "%.0f %%", v * 100.f); return b; }
    float x = sp.exp ? sp.lo * std::pow(sp.hi / sp.lo, v) : sp.lo + (sp.hi - sp.lo) * v;
    if (std::string(sp.u) == "Hz") return fmtHz(x);
    char fmt[16];
    std::snprintf(fmt, sizeof(fmt), "%%.%df %%s", sp.dec);
    std::snprintf(b, sizeof(b), fmt, x, sp.u);
    return b;
}

inline std::string fmtFaderDb(float v) {
    v = std::clamp(v, 0.f, 1.f);
    if (v <= 0.0001f) return "-inf dB";
    float db = (v <= 0.85f) ? (-60.f + (v / 0.85f) * 60.f) : (((v - 0.85f) / 0.15f) * 6.f);
    char b[24];
    std::snprintf(b, sizeof(b), "%+.1f dB", db);
    return b;
}

inline std::string fmtSampler(int i, float v) {
    v = std::clamp(v, 0.f, 1.f);
    char b[48];
    switch (i) {
        case 2: std::snprintf(b, sizeof(b), "%+.1f st", (v - 0.5f) * 48.f); return b;
        case 3: { float hz = 25.f * std::pow(720.f, v); if (hz >= 1000.f) std::snprintf(b, sizeof(b), "%.2fk", hz / 1000.f); else std::snprintf(b, sizeof(b), "%.0f Hz", hz); return b; }
        case 6: case 7: case 9: return fmtMs(std::pow(4000.f, v));
        case 10: return fmtFaderDb(v);
        default: std::snprintf(b, sizeof(b), "%.0f %%", v * 100.f); return b;
    }
}

inline std::string fmtWt(int i, float v) {
    v = std::clamp(v, 0.f, 1.f);
    char b[48];
    switch (i) {
        case 3: case 6: std::snprintf(b, sizeof(b), "%.0f ct", v * 100.f); return b;
        case 7: { float hz = 25.f * std::pow(720.f, v); if (hz >= 1000.f) std::snprintf(b, sizeof(b), "%.2fk", hz / 1000.f); else std::snprintf(b, sizeof(b), "%.0f Hz", hz); return b; }
        case 10: case 11: case 13: return fmtMs(std::pow(4000.f, v));
        case 15: return fmtFaderDb(v);
        default: std::snprintf(b, sizeof(b), "%.0f %%", v * 100.f); return b;
    }
}

inline std::string compLabel(int cMode, int i, const char* fallback) {
    if (cMode == 1) {
        static const char* l[6] = {"Attack", "Hold", "Release", "Range", "Stereo", "Mix"};
        return (i >= 0 && i < 6) ? l[i] : (fallback ? fallback : "");
    }
    if (cMode == 2) {
        static const char* l[6] = {"AMOUNT", "LOW-CUT", "HIGH-CUT", "Attack", "Release", "M/S"};
        return (i >= 0 && i < 6) ? l[i] : (fallback ? fallback : "");
    }
    return fallback ? fallback : "";
}

inline std::string fmtComp(int cMode, int i, float v) {
    v = std::clamp(v, 0.f, 1.f);
    char b[48];
    if (cMode == 1) {
        if (i == 0 || i == 1) { std::snprintf(b, sizeof(b), "%.2f ms", v * 50.f); return b; }
        if (i == 2) { std::snprintf(b, sizeof(b), "%.1f ms", v * 200.f); return b; }
        if (i >= 3 && i <= 5) { std::snprintf(b, sizeof(b), "%.0f %%", v * 100.f); return b; }
    } else if (cMode == 2) {
        if (i == 0 || i == 5) { std::snprintf(b, sizeof(b), "%.0f %%", v * 100.f); return b; }
        if (i == 1 || i == 2) {
            float f = 20.f * std::pow(1000.f, v);
            if (f >= 1000.f) std::snprintf(b, sizeof(b), "%.2fk", f / 1000.f);
            else std::snprintf(b, sizeof(b), "%.0f Hz", f);
            return b;
        }
    }
    return fmtFx(1, i, v);
}

inline std::string fxEditSpec(int type, int i, float v, float* o) {
    v = std::clamp(v, 0.f, 1.f);
    if (type == 1 && i == 1) { o[0]=1.f+v*v*19.f; o[1]=1.f; o[2]=20.f; o[3]=1.f; o[4]=1.f; o[5]=0.1f; return ":1"; }
    if (type == 19 && i == 0) { o[0]=(float)(1+(int)(v*31.f+0.5f)); o[1]=1.f; o[2]=32.f; o[3]=0.f; o[4]=1.f; o[5]=1.f; return ""; }
    if (type == 27 && i == 0) { o[0]=(v-0.5f)*48.f; o[1]=-24.f; o[2]=24.f; o[3]=1.f; o[4]=1.f; o[5]=0.1f; return "dB"; }
    o[0]=v*100.f; o[1]=0.f; o[2]=100.f; o[3]=0.f; o[4]=5.f; o[5]=1.f;
    struct S { int t, i; float lo, hi; int dec; bool exp; const char* u; };
    static const S tbl[] = {
        {0,0,25.f,18000.f,0,true,"Hz"},{1,0,-60.f,0.f,1,false,"dB"},{1,2,0.1f,100.f,1,true,"ms"},
        {1,3,10.f,1000.f,0,true,"ms"},{1,4,0.f,24.f,1,false,"dB"},{2,0,-15.f,15.f,1,false,"dB"},
        {2,1,-15.f,15.f,1,false,"dB"},{2,4,-15.f,15.f,1,false,"dB"},{2,2,200.f,8000.f,0,true,"Hz"},
        {2,5,20.f,500.f,0,true,"Hz"},{17,2,-12.f,12.f,1,false,"dB"},{17,3,-12.f,12.f,1,false,"dB"},
        {17,6,-12.f,12.f,1,false,"dB"},{17,7,-12.f,12.f,1,false,"dB"},{19,1,20.f,20000.f,0,true,"Hz"},
        {19,2,0.1f,10.f,2,true,""},{19,3,-100.f,100.f,0,false,"%"},{20,2,0.f,200.f,0,false,"%"},
        {22,0,-12.f,12.f,1,false,"dB"},{21,6,0.f,24.f,0,false,"st"}
    };
    for (const auto& m : tbl) if (m.t == type && m.i == i) {
        o[0] = m.exp ? m.lo * std::pow(m.hi / m.lo, v) : m.lo + (m.hi - m.lo) * v;
        o[1] = m.lo; o[2] = m.hi; o[3] = (float)m.dec; o[4] = (m.hi - m.lo) / 20.f; o[5] = (m.hi - m.lo) / 200.f;
        return m.u;
    }
    return "%";
}
inline float fxInvVal(int type, int i, float x) {
    if (type == 1 && i == 1) return std::sqrt(std::clamp((x - 1.f) / 19.f, 0.f, 1.f));
    if (type == 19 && i == 0) return std::clamp((x - 1.f) / 31.f, 0.f, 1.f);
    if (type == 27 && i == 0) return std::clamp(x / 48.f + 0.5f, 0.f, 1.f);
    float o[6]{}; fxEditSpec(type, i, 0.5f, o);
    bool exp = (type==0&&i==0)||(type==1&&(i==2||i==3))||(type==2&&(i==2||i==5))||(type==19&&(i==1||i==2));
    float cx = std::clamp(x, o[1], o[2]);
    return std::clamp(exp ? std::log(cx / o[1]) / std::log(o[2] / o[1]) : (cx - o[1]) / (o[2] - o[1]), 0.f, 1.f);
}
inline std::string notesToStrudelSeq(const float* n9, int cnt, float len) {
    static const char* nm[12] = {"c","cs","d","ds","e","f","fs","g","gs","a","as","b"};
    int steps = std::clamp((int)std::lround(len * 4.f), 1, 64); std::string sl[64]; int sc[64]{};
    for (int i = 0; i < cnt; i++) {
        int p = std::clamp((int)std::lround(n9[i*9+2]), 0, 127);
        int st = std::clamp((int)std::lround((n9[i*9] / std::max(0.25f, len)) * steps), 0, steps - 1);
        char b[12]; std::snprintf(b, sizeof(b), "%s%d", nm[p % 12], p / 12 - 1);
        if (sc[st]++ > 0) sl[st].push_back(','); sl[st] += b;
    }
    std::string out = "note(\"";
    for (int s = 0; s < steps; s++) {
        if (s) out.push_back(' ');
        if (!sc[s]) out.push_back('~'); else if (sc[s]==1) out += sl[s]; else { out += "[" + sl[s] + "]"; }
    }
    return out + "\")";
}
struct MidiEv { float beat; int on, pitch, vel; };
inline int buildMidiPreviewEvents(const float* notes4, int nNotes, float* out4) {
    if (!notes4 || !out4 || nNotes <= 0) return 0;
    int cap = std::min(nNotes, 512);
    std::vector<MidiEv> ev;
    ev.reserve(cap * 2);
    for (int i = 0; i < cap; i++) {
        float st = notes4[i * 4];
        float du = std::max(0.05f, notes4[i * 4 + 1]);
        int pt = std::clamp((int)notes4[i * 4 + 2], 0, 127);
        int vl = std::clamp((int)notes4[i * 4 + 3], 1, 127);
        ev.push_back({st, 1, pt, vl});
        ev.push_back({st + du, 0, pt, 0});
    }
    std::sort(ev.begin(), ev.end(), [](const MidiEv& a, const MidiEv& b) {
        if (std::fabs(a.beat - b.beat) > 1e-5f) return a.beat < b.beat;
        return a.on < b.on;
    });
    for (size_t i = 0; i < ev.size(); i++) {
        out4[i * 4] = ev[i].beat;
        out4[i * 4 + 1] = (float)ev[i].on;
        out4[i * 4 + 2] = (float)ev[i].pitch;
        out4[i * 4 + 3] = (float)ev[i].vel;
    }
    return (int)ev.size();
}

template <typename GetNotesFn, typename ClipLenFn, typename ClipTypeFn>
inline int collectMidiNotes(
    const int* trkIds, int nTrk, bool useArr, bool rangeOnly, float selStart, float selEnd,
    const float* places5, int nPlaces, int maxScenes,
    GetNotesFn&& getNotes, ClipLenFn&& clipLen, ClipTypeFn&& clipType,
    std::vector<float>& out5) {
    out5.clear();
    float buf[512 * 4]{};
    auto appendLooped = [&](int ti, const float* n4, int n, float loopLen, float at, float span, bool clipRange, float lo, float hi) {
        if (loopLen <= 0.f || span <= 0.f) return;
        for (int k = 0; k * loopLen < span; k++) {
            for (int i = 0; i < n; i++) {
                float st = n4[i * 4];
                if (st >= loopLen) continue;
                float s = k * loopLen + st;
                if (s >= span) continue;
                float l = std::min(n4[i * 4 + 1], span - s);
                if (l <= 0.f) continue;
                float absS = at + s;
                if (clipRange && (absS < lo || absS >= hi)) continue;
                float finS = clipRange ? (absS - lo) : absS;
                float finL = clipRange ? std::min(l, hi - absS) : l;
                if (finL <= 0.f) continue;
                out5.push_back((float)ti);
                out5.push_back(finS);
                out5.push_back(finL);
                out5.push_back(n4[i * 4 + 2]);
                out5.push_back(n4[i * 4 + 3]);
            }
        }
    };
    if (useArr) {
        float lo = rangeOnly ? selStart : 0.f;
        float hi = rangeOnly ? selEnd : 1e30f;
        for (int ti = 0; ti < nTrk; ti++) {
            int tid = trkIds[ti];
            for (int pi = 0; pi < nPlaces; pi++) {
                int pt = (int)places5[pi * 5];
                int ps = (int)places5[pi * 5 + 1];
                if (pt != tid || places5[pi * 5 + 4] > 0.5f || clipType(tid, ps) != 2) continue;
                int n = getNotes(tid, ps, buf, 512 * 4);
                appendLooped(ti, buf, n, clipLen(tid, ps), places5[pi * 5 + 2], places5[pi * 5 + 3], rangeOnly, lo, hi);
            }
        }
    } else {
        float at = 0.f;
        for (int sc = 0; sc < maxScenes; sc++) {
            float maxLen = 0.f;
            for (int ti = 0; ti < nTrk; ti++) {
                int tid = trkIds[ti];
                if (clipType(tid, sc) == 2) maxLen = std::max(maxLen, clipLen(tid, sc));
            }
            if (maxLen <= 0.f) continue;
            for (int ti = 0; ti < nTrk; ti++) {
                int tid = trkIds[ti];
                if (clipType(tid, sc) == 2) {
                    int n = getNotes(tid, sc, buf, 512 * 4);
                    appendLooped(ti, buf, n, clipLen(tid, sc), at, maxLen, false, 0.f, 0.f);
                }
            }
            at += maxLen;
        }
    }
    return (int)(out5.size() / 5);
}

inline int slicerBuildNotes(const float* ext, int len, float* out64) {
    if (!ext || !out64 || len < 144) return 0;
    int w = 0;
    for (int st = 0; st < 16; st++) {
        int b = 16 + st * 8, sl = (int)std::lround(ext[b]), slc = (int)std::lround(ext[b + 1]);
        if (sl >= 0) { out64[w*4]=st*0.25f; out64[w*4+1]=0.22f; out64[w*4+2]=(float)(36+std::clamp(slc,0,48)); out64[w*4+3]=0.92f; w++; }
    }
    return w;
}
inline int slicerGenRhythm(float* ext, int len, int mode, int presetIdx, uint32_t seed) {
    if (!ext || len < 160) return -1;
    int ls[4]{}, lc[4]{}, nl = 0;
    for (int sl = 0; sl < 4; sl++) if ((int)ext[152 + sl] > 64) { ls[nl] = sl; lc[nl] = std::max(1, (int)ext[156 + sl]); nl++; }
    if (!nl) return -1;
    static const int kF[6][16] = {
        {0,0,1,2,2,1,3,4,0,0,1,2,5,5,6,7},{0,1,2,3,4,5,6,7,8,9,10,11,12,13,14,15},
        {0,-1,1,2,-1,3,1,4,0,-1,2,3,5,6,-1,7},{0,1,0,2,3,4,3,5,0,1,0,2,6,6,7,7},
        {0,0,0,1,2,2,3,4,0,0,1,2,3,4,5,6},{0,2,1,3,0,2,4,5,0,2,1,3,6,4,7,5}
    };
    auto rnd = [&]() { seed = seed * 1664525u + 1013904223u; return (float)((seed >> 8) & 0xFFFFFFu) / 16777216.f; };
    auto rInt = [&](int b) { return b > 1 ? (int)(rnd() * (float)b) % b : 0; };
    int pIdx = presetIdx >= 0 ? (presetIdx % 6) : rInt(6); ext[149] = (float)pIdx;
    int ms[16]{}, mc[16]{};
    for (int k = 0; k < 16; k++) { int p = rInt(nl); ms[k] = ls[p]; mc[k] = rInt(lc[p]); }
    for (int st = 0; st < 16; st++) {
        int b = 16 + st * 8; if (((int)std::lround(ext[b + 7]) & 2) != 0) continue;
        int fv = kF[pIdx][st];
        if (mode == 0 || mode == 2) {
            if (fv < 0) ext[b] = -1.f;
            else { int mk = std::clamp(fv, 0, 15); ext[b] = (float)ms[mk]; if (mode == 0) ext[b + 1] = (float)mc[mk]; }
        }
        if (mode == 1 && ext[b] >= 0.f) { int p = rInt(nl); ext[b] = (float)ls[p]; ext[b + 1] = (float)rInt(lc[p]); }
        if (mode == 0) {
            ext[b + 2] = (rnd() < 0.35f) ? (0.25f + rnd() * 0.55f) : 1.f;
            ext[b + 3] = (rnd() < 0.25f) ? ((rnd() - 0.5f) * 1.4f) : 0.f;
            ext[b + 4] = (rnd() < 0.22f) ? (float)(2 + rInt(3)) : 1.f;
            ext[b + 7] = (float)(((int)std::lround(ext[b + 7]) & 14) | (rnd() < 0.14f ? 1 : 0));
        }
    }
    return pIdx;
}
inline int appendChordNotes(const float* cur4, int nCur, const int* p, int np, float curLen, float vel, float* out4, float* outLen) {
    if (!p || np <= 0 || !out4 || !outLen || nCur + np > 512) return -1;
    float endB = 0.f;
    for (int i = 0; i < nCur; i++) { std::memcpy(out4 + i * 4, cur4 + i * 4, 16); endB = std::max(endB, cur4[i * 4] + cur4[i * 4 + 1]); }
    float stB = nCur ? std::ceil(endB / 4.f) * 4.f : 0.f;
    *outLen = std::max(curLen, std::ceil((stB + 4.f) / 4.f) * 4.f);
    for (int i = 0; i < np; i++) { int o = (nCur + i) * 4; out4[o]=stB; out4[o+1]=4.f; out4[o+2]=(float)p[i]; out4[o+3]=vel; }
    return nCur + np;
}
template <typename DispatchFn>
inline bool parseMidiBytes(const uint8_t* data, int offset, int count, int& run, DispatchFn&& onMsg) {
    if (!data || offset < 0 || count <= 0) return false;
    int i = offset, end = offset + count;
    bool learned = false;
    while (i < end) {
        uint8_t b = data[i];
        if (b >= 0xF8) { i++; continue; }
        if (b == 0xF0) { while (i < end && data[i] != 0xF7) i++; i++; run = 0; continue; }
        if (b >= 0xF0) { run = 0; i++; continue; }
        if (b >= 0x80) { run = (int)b; i++; }
        if (run == 0) { i++; continue; }
        int n = ((run & 0xF0) == 0xC0 || (run & 0xF0) == 0xD0) ? 1 : 2;
        if (i + n > end) break;
        int d1 = data[i] & 0x7F;
        int d2 = (n == 2) ? (data[i + 1] & 0x7F) : 0;
        i += n;
        if (onMsg(run, d1, d2) == 4) learned = true;
    }
    return learned;
}

}  // namespace mdaw::pfmt
