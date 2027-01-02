#pragma once
#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include "Engine.h"

namespace mdaw::sjson {

inline void appendNum(std::string& out, double v) {
    char buf[32];
    std::snprintf(buf, sizeof(buf), "%.7g", v);
    out += buf;
}

inline std::string masterJson(Engine& eng) {
    float p[64]{}, mfx[48]{};
    eng.getProjectCfg(p);
    eng.getMasterFx(mfx);
    std::string j = "{\"vol\":"; appendNum(j, p[10]);
    j += std::string(",\"lim\":") + (p[14] > 0.5f ? "true" : "false");
    j += ",\"ceil\":"; appendNum(j, p[13]);
    j += std::string(",\"clip\":") + (p[19] > 0.5f ? "true" : "false");
    j += ",\"drive\":"; appendNum(j, p[52]);
    j += ",\"swing\":"; appendNum(j, p[53]);
    j += ",\"groove\":" + std::to_string((int)p[54]);
    j += ",\"gamt\":"; appendNum(j, p[55]);
    j += ",\"gbase\":" + std::to_string((int)p[57]);
    j += ",\"gquant\":"; appendNum(j, p[58]);
    j += ",\"grand\":"; appendNum(j, p[59]);
    j += ",\"gvel\":"; appendNum(j, p[60]);
    j += ",\"xfc\":" + std::to_string((int)p[56]);
    j += ",\"mfx\":[";
    for (int i = 0; i < 48; i++) {
        if (i) j.push_back(',');
        appendNum(j, mfx[i]);
    }
    j += "]}";
    return j;
}

inline std::string trackCoreJson(Engine& eng, int trk) {
    float c[820]{};
    if (!eng.getTrackCfg(trk, c)) return "{}";
    std::string j = "{\"gain\":"; appendNum(j, c[3]);
    j += ",\"pan\":"; appendNum(j, c[4]);
    j += std::string(",\"mute\":") + (c[7] < 0.5f ? "true" : "false");
    j += std::string(",\"solo\":") + (c[8] > 0.5f ? "true" : "false");
    j += ",\"send\":"; appendNum(j, c[5]);
    j += ",\"sendB\":"; appendNum(j, c[6]);
    j += ",\"xf\":" + std::to_string((int)c[9]);
    if (c[173] != 0.f) { j += ",\"delayMs\":"; appendNum(j, c[173]); }
    if (c[174] > 0.5f || c[175] > 0.5f) {
        j += std::string(",\"sendPre\":[") + (c[174] > 0.5f ? "true," : "false,") + (c[175] > 0.5f ? "true]" : "false]");
    }
    const int inSrc = (int)c[817];
    const int outDst = (c[819] > 0.5f) ? -2 : (int)c[818];
    if (inSrc != -1) j += ",\"inSrc\":" + std::to_string(inSrc);
    if (outDst != -1) j += ",\"outDst\":" + std::to_string(outDst);

    j += ",\"strip\":[";
    for (int q = 12; q <= 15; q++) { if (q > 12) j.push_back(','); appendNum(j, c[q]); }
    j += "],\"macros\":[";
    for (int m = 0; m < 8; m++) { if (m) j.push_back(','); appendNum(j, c[720 + m]); }
    j += "],\"routes\":[";
    for (int r = 0; r < 24; r++) {
        if (r) j.push_back(',');
        const int rb = 408 + r * 5;
        j.push_back('[');
        for (int q = 0; q < 5; q++) { if (q) j.push_back(','); appendNum(j, c[rb + q]); }
        j.push_back(']');
    }
    j += "],\"mods\":[";
    for (int s = 0; s < 4; s++) {
        if (s) j.push_back(',');
        float sb[20]{};
        eng.modStepGet(trk, s, sb);
        j += "{\"base\":[";
        for (int q = 0; q < 5; q++) { if (q) j.push_back(','); appendNum(j, c[80 + s * 13 + q]); }
        j += "],\"steps\":[";
        for (int q = 0; q < 16; q++) { if (q) j.push_back(','); appendNum(j, sb[q]); }
        int sc = (int)sb[16]; if (sc < 1 || sc > 16) sc = 16;
        int sm = std::clamp((int)sb[17], 0, 3);
        j += "],\"stepCount\":" + std::to_string(sc) + ",\"stepSmooth\":" + std::to_string(sm) + "}";
    }
    j += "],\"fx\":[";
    float extBuf[3400]{};
    for (int s = 0; s < 32; s++) {
        if (s) j.push_back(',');
        const int base = 42 + s * 10;
        const int ty = (int)c[base];
        if (ty < 0) { j += "null"; continue; }
        j += "{\"t\":" + std::to_string(ty) + ",\"on\":" + (c[base + 1] > 0.5f ? "true" : "false") + ",\"p\":[";
        for (int q = 0; q < 8; q++) { if (q) j.push_back(','); appendNum(j, c[base + 2 + q]); }
        j += "],\"x\":[";
        const int xbase = 528 + s * 8;
        for (int q = 0; q < 8; q++) { if (q) j.push_back(','); appendNum(j, c[xbase + q]); }
        j.push_back(']');
        if (ty >= 18) {
            const bool pq = (ty == 27);
            const int lim = pq ? 248 : 126;
            if (eng.getFxExt(trk, s, extBuf, lim)) {
                if (pq) extBuf[2] = 0.f;
                j += ",\"xm\":[";
                for (int q = 0; q < lim; q++) { if (q) j.push_back(','); appendNum(j, extBuf[q]); }
                j.push_back(']');
            }
        }
        j.push_back('}');
    }
    j += "]}";
    return j;
}

inline std::string clipNotesJson(Engine& eng, int trk, int scene) {
    float buf[512 * 9]{};
    const int n = eng.getNotes(trk, scene, buf, 512, 9);
    std::string j = "[";
    for (int i = 0; i < n; i++) {
        if (i) j.push_back(',');
        j.push_back('[');
        appendNum(j, buf[i * 9]); j.push_back(',');
        appendNum(j, buf[i * 9 + 1]); j.push_back(',');
        j += std::to_string((int)buf[i * 9 + 2]) + "," + std::to_string((int)buf[i * 9 + 3]);
        const int pr = (int)buf[i * 9 + 4], vr = (int)buf[i * 9 + 5];
        const int bd = (int)buf[i * 9 + 6], sl = (int)buf[i * 9 + 7], ps = (int)buf[i * 9 + 8];
        if (bd != 0 || sl != 64 || ps != 64) {
            j += "," + std::to_string(pr) + "," + std::to_string(vr) + "," + std::to_string(bd) + "," + std::to_string(sl) + "," + std::to_string(ps);
        } else if (pr != 100 || vr != 0) {
            j += "," + std::to_string(pr) + "," + std::to_string(vr);
        }
        j.push_back(']');
    }
    j.push_back(']');
    return j;
}

inline float jNum(const std::string& j, const char* k, float d) {
    size_t p = j.find(std::string("\"") + k + "\":");
    if (p == std::string::npos) return d;
    const char* c = j.c_str() + p + std::strlen(k) + 3;
    while (*c == ' ' || *c == '\t') ++c;
    if (!std::strncmp(c, "true", 4)) return 1.f;
    if (!std::strncmp(c, "false", 5)) return 0.f;
    char* e = nullptr; float v = std::strtof(c, &e);
    return e != c ? v : d;
}
inline int jArr(const std::string& j, const char* k, float* o, int cap) {
    size_t p = j.find(std::string("\"") + k + "\":[");
    if (p == std::string::npos) return 0;
    const char* c = j.c_str() + p + std::strlen(k) + 4; int n = 0;
    while (*c && *c != ']' && n < cap) {
        while (*c == ' ' || *c == ',' || *c == '\t' || *c == '\n') ++c;
        if (*c == ']' || !*c) break;
        if (!std::strncmp(c, "true", 4)) { o[n++] = 1.f; c += 4; continue; }
        if (!std::strncmp(c, "false", 5)) { o[n++] = 0.f; c += 5; continue; }
        char* e = nullptr; float v = std::strtof(c, &e);
        if (e == c) { ++c; continue; } o[n++] = v; c = e;
    }
    return n;
}
inline void applyMasterJson(Engine& eng, const std::string& m) {
    if (m.size() < 4) return;
    const struct { const char* k; int idx; float def; } mp[] = {
        {"vol",0,0.85f},{"ceil",2,-0.2f},{"drive",8,0.f},{"swing",9,50.f},{"groove",10,0.f},
        {"gamt",11,0.f},{"xfc",12,0.f},{"gbase",13,1.f},{"gquant",14,0.f},{"grand",15,0.f},{"gvel",16,1.f}
    };
    for (auto& x : mp) eng.cmd(OP_MASTER_SET, 0, x.idx, 0, jNum(m, x.k, x.def), 0.f);
    eng.cmd(OP_MASTER_SET, 0, 3, 0, jNum(m, "lim", 1.f) > 0.5f ? 1.f : 0.f, 0.f);
    eng.cmd(OP_MASTER_SET, 0, 7, 0, jNum(m, "clip", 0.f) > 0.5f ? 1.f : 0.f, 0.f);
    float mfx[48]{}; int n = jArr(m, "mfx", mfx, 48);
    for (int i = 0; i < n; i++) {
        if (i <= 7) eng.cmd(OP_MASTER_FX, 0, i, 0, mfx[i], 0.f);
        else if (i >= 16 && i <= 26) eng.cmd(OP_MASTER_FX, 1, i - 16, 0, mfx[i], 0.f);
    }
}
inline int applyClipNotesJson(Engine& eng, int trk, int sc, const std::string& nj, float len) {
    float d[512 * 9]{}; const char* p = nj.c_str(); int cnt = 0;
    while (*p && *p != '[') ++p; if (*p == '[') ++p;
    while (*p && *p != ']' && cnt < 512) {
        while (*p && *p != '[' && *p != ']') ++p; if (*p != '[') break; ++p;
        float r[9] = {0.f, 0.25f, 60.f, 100.f, 100.f, 0.f, 0.f, 64.f, 64.f}; int col = 0;
        while (*p && *p != ']' && col < 9) {
            while (*p == ' ' || *p == ',' || *p == '\t') ++p;
            if (*p == ']' || !*p) break;
            char* e = nullptr; float v = std::strtof(p, &e);
            if (e == p) { ++p; continue; } r[col++] = v; p = e;
        }
        while (*p && *p != ']') ++p; if (*p == ']') ++p;
        if (col >= 4) { for (int k = 0; k < 9; k++) d[cnt * 9 + k] = r[k]; cnt++; }
    }
    eng.setClipNotes(trk, sc, d, cnt, len); return cnt;
}
inline std::string clipEnvToJson(const float* packed, int len) {
    if (!packed || len < 1) return "[]";
    int nLanes = std::min(8, (int)packed[0]);
    int pos = 1;
    std::string out = "[";
    for (int i = 0; i < nLanes && pos + 6 <= len; i++) {
        int tg = (int)packed[pos], sl = (int)packed[pos + 1], pm = (int)packed[pos + 2];
        bool lk = packed[pos + 3] > 0.5f;
        float ll = packed[pos + 4];
        int np = std::min(64, (int)packed[pos + 5]);
        pos += 6;
        if (i) out += ',';
        char h[160];
        std::snprintf(h, sizeof(h), "{\"target\":%d,\"slot\":%d,\"param\":%d,\"linked\":%s,\"loopLen\":%.6g,\"pts\":[",
                      tg, sl, pm, lk ? "true" : "false", (double)ll);
        out += h;
        for (int j = 0; j < np && pos + 3 <= len; j++, pos += 3) {
            if (j) out += ',';
            char pb[96];
            std::snprintf(pb, sizeof(pb), "[%.6g,%.6g,%.6g]", (double)packed[pos], (double)packed[pos + 1], (double)packed[pos + 2]);
            out += pb;
        }
        out += "]}";
    }
    return out + "]";
}

inline bool jBool(const std::string& h, const char* key, bool def) {
    size_t k = h.find(key); if (k == std::string::npos) return def;
    size_t c = h.find(':', k); if (c == std::string::npos) return def;
    c++; while (c < h.size() && h[c] == ' ') c++;
    if (h.compare(c, 4, "true") == 0) return true;
    if (h.compare(c, 5, "false") == 0) return false;
    return def;
}
inline int clipEnvFromJson(const std::string& js, std::vector<float>& out) {
    out.clear();
    out.push_back(0.f);
    size_t pos = 0;
    int lanes = 0;
    while (lanes < 8) {
        size_t obj = js.find('{', pos);
        if (obj == std::string::npos) break;
        size_t ptsKey = js.find("\"pts\"", obj);
        if (ptsKey == std::string::npos) break;
        size_t arrStart = js.find('[', ptsKey);
        if (arrStart == std::string::npos) break;
        size_t objEnd = js.find('}', arrStart);
        if (objEnd == std::string::npos) break;
        std::string hdr = js.substr(obj, arrStart - obj);
        int tg = std::clamp((int)jNum(hdr, "\"target\"", 1.f), 1, 8);
        int sl = std::clamp((int)jNum(hdr, "\"slot\"", 0.f), 0, 31);
        int pm = std::clamp((int)jNum(hdr, "\"param\"", 0.f), 0, 15);
        bool lk = jBool(hdr, "\"linked\"", true);
        float ll = jNum(hdr, "\"loopLen\"", 4.f);
        size_t hdrIdx = out.size();
        out.push_back((float)tg); out.push_back((float)sl); out.push_back((float)pm);
        out.push_back(lk ? 1.f : 0.f); out.push_back(ll); out.push_back(0.f);
        int np = 0;
        size_t p = arrStart + 1;
        while (np < 64 && p < objEnd) {
            size_t b0 = js.find('[', p);
            if (b0 == std::string::npos || b0 >= objEnd) break;
            size_t b1 = js.find(']', b0);
            if (b1 == std::string::npos || b1 > objEnd) break;
            float vals[3]{}; int k = 0;
            size_t q = b0 + 1;
            while (k < 3 && q < b1) {
                while (q < b1 && (js[q] == ' ' || js[q] == ',')) q++;
                if (q >= b1) break;
                char* ep = nullptr;
                vals[k++] = std::strtof(js.c_str() + q, &ep);
                q = ep ? (size_t)(ep - js.c_str()) : b1;
            }
            if (k >= 2) { out.push_back(vals[0]); out.push_back(vals[1]); out.push_back(k >= 3 ? vals[2] : 0.f); np++; }
            p = b1 + 1;
        }
        out[hdrIdx + 5] = (float)np;
        lanes++;
        pos = objEnd + 1;
    }
    out[0] = (float)lanes;
    return (int)out.size();
}


inline std::string seqToJson(const float* d, int len) {
    constexpr int MAX_LANES = 16, MAX_STEPS = 128, HDR = 8, CELL = 6;
    if (!d || len < 1) return "{\"lanes\":[]}";
    int n = std::clamp((int)d[0], 0, MAX_LANES);
    std::string out = "{\"lanes\":[";
    for (int li = 0; li < n; li++) {
        int b = 1 + li * (HDR + MAX_STEPS * CELL);
        if (b + HDR + MAX_STEPS * CELL > len) break;
        if (li) out += ",";
        char hb[160];
        std::snprintf(hb, sizeof(hb), "{\"p\":%d,\"n\":%d,\"d\":%d,\"r\":%d,\"sw\":%d,\"m\":%d,\"c\":[",
                      (int)d[b], (int)d[b + 1], (int)d[b + 2], (int)d[b + 3], (int)d[b + 4], (int)d[b + 5]);
        out += hb;
        int steps = std::clamp((int)d[b + 1], 1, MAX_STEPS);
        bool firstC = true;
        for (int s = 0; s < MAX_STEPS; s++) {
            int c = b + HDR + s * CELL;
            bool dflt = (d[c] == 0.f && d[c + 1] == 100.f && d[c + 2] == 0.f && d[c + 3] == 100.f && d[c + 4] == 1.f && d[c + 5] == 100.f);
            if (!dflt && (d[c] > 0.5f || s < steps)) {
                if (!firstC) out += ",";
                firstC = false;
                char cb[96];
                std::snprintf(cb, sizeof(cb), "[%d,%d,%d,%d,%d,%d,%d]",
                              s, (int)d[c], (int)d[c + 1], (int)d[c + 2], (int)d[c + 3], (int)d[c + 4], (int)d[c + 5]);
                out += cb;
            }
        }
        out += "]}";
    }
    out += "]}";
    return out;
}

inline void seqFromJson(const std::string& js, float* d) {
    constexpr int MAX_LANES = 16, MAX_STEPS = 128, HDR = 8, CELL = 6, PACK = 1 + MAX_LANES * (HDR + MAX_STEPS * CELL);
    if (!d) return;
    std::fill(d, d + PACK, 0.f);
    for (int li = 0; li < MAX_LANES; li++) {
        int b = 1 + li * (HDR + MAX_STEPS * CELL);
        d[b] = 60.f; d[b + 1] = 16.f; d[b + 3] = 3.f;
        for (int s = 0; s < MAX_STEPS; s++) {
            int c = b + HDR + s * CELL;
            d[c] = 0.f; d[c + 1] = 100.f; d[c + 2] = 0.f; d[c + 3] = 100.f; d[c + 4] = 1.f; d[c + 5] = 100.f;
        }
    }
    size_t lk = js.find("\"lanes\"");
    if (lk == std::string::npos) return;
    size_t la = js.find("[", lk);
    if (la == std::string::npos) return;
    size_t pos = la + 1;
    int li = 0;
    while (li < MAX_LANES && pos < js.size()) {
        while (pos < js.size() && (js[pos] == ' ' || js[pos] == ',' || js[pos] == '\n' || js[pos] == '\r' || js[pos] == '\t')) pos++;
        if (pos >= js.size() || js[pos] == ']') break;
        if (js[pos] != '{') { pos++; continue; }
        size_t ck = js.find("\"c\"", pos);
        if (ck == std::string::npos) break;
        size_t ca = js.find("[", ck);
        if (ca == std::string::npos) break;
        int depth = 1; size_t ce = ca + 1;
        while (ce < js.size() && depth > 0) {
            if (js[ce] == '[') depth++;
            else if (js[ce] == ']') depth--;
            ce++;
        }
        size_t objEnd = js.find("}", ce);
        if (objEnd == std::string::npos) objEnd = ce;
        std::string hdr = js.substr(pos, ca - pos);
        int b = 1 + li * (HDR + MAX_STEPS * CELL);
        d[b] = jNum(hdr, "\"p\"", 60.f);
        d[b + 1] = jNum(hdr, "\"n\"", 16.f);
        d[b + 2] = jNum(hdr, "\"d\"", 0.f);
        d[b + 3] = jNum(hdr, "\"r\"", 3.f);
        d[b + 4] = jNum(hdr, "\"sw\"", 0.f);
        d[b + 5] = jNum(hdr, "\"m\"", 0.f);
        size_t p = ca + 1;
        while (p < ce - 1) {
            size_t b0 = js.find("[", p);
            if (b0 == std::string::npos || b0 >= ce - 1) break;
            size_t b1 = js.find("]", b0);
            if (b1 == std::string::npos || b1 >= ce) break;
            int vals[7]{}; int k = 0; size_t q = b0 + 1;
            while (k < 7 && q < b1) {
                while (q < b1 && (js[q] == ' ' || js[q] == ',')) q++;
                if (q >= b1) break;
                char* ep = nullptr;
                vals[k++] = (int)std::strtol(js.c_str() + q, &ep, 10);
                q = ep ? (size_t)(ep - js.c_str()) : b1;
            }
            if (k >= 7 && vals[0] >= 0 && vals[0] < MAX_STEPS) {
                int c = b + HDR + vals[0] * CELL;
                for (int f = 0; f < CELL; f++) d[c + f] = (float)vals[1 + f];
            }
            p = b1 + 1;
        }
        li++;
        pos = objEnd + 1;
    }
    d[0] = (float)li;
}

inline std::string midiMapToJson(const int* bindings, int count) {
    if (!bindings || count < 3) return "[]";
    std::string out = "[";
    bool first = true;
    for (int i = 0; i + 2 < count; i += 3) {
        if (!first) out += ",";
        first = false;
        uint32_t id = (uint32_t)bindings[i + 2];
        char buf[96];
        std::snprintf(buf, sizeof(buf), "[%d,%d,%u,%u,%u]",
                      bindings[i], bindings[i + 1], (id >> 28), ((id >> 12) & 0xffffu), (id & 0xfffu));
        out += buf;
    }
    out += "]";
    return out;
}

inline int midiMapFromJson(const std::string& js, std::vector<int>& outRows5) {
    outRows5.clear();
    size_t a0 = js.find("[");
    if (a0 == std::string::npos) return 0;
    size_t p = a0 + 1;
    while (p < js.size()) {
        size_t b0 = js.find("[", p);
        if (b0 == std::string::npos) break;
        size_t b1 = js.find("]", b0);
        if (b1 == std::string::npos) break;
        int vals[5]{}; int k = 0; size_t q = b0 + 1;
        while (k < 5 && q < b1) {
            while (q < b1 && (js[q] == ' ' || js[q] == ',')) q++;
            if (q >= b1) break;
            char* ep = nullptr;
            vals[k++] = (int)std::strtol(js.c_str() + q, &ep, 10);
            q = ep ? (size_t)(ep - js.c_str()) : b1;
        }
        if (k >= 5) {
            for (int f = 0; f < 5; f++) outRows5.push_back(vals[f]);
        }
        p = b1 + 1;
    }
    return (int)outRows5.size() / 5;
}

}  // namespace mdaw::sjson
