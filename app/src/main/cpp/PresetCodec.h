#pragma once
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <vector>
#include "Engine.h"

namespace mdaw::preset {

inline std::string jsonEscape(const char* s) {
    std::string out;
    if (!s) return out;
    for (const char* p = s; *p; ++p) {
        if (*p == '"' || *p == '\\') { out.push_back('\\'); out.push_back(*p); }
        else if (*p == '\n') out += "\\n";
        else if ((unsigned char)*p >= 0x20) out.push_back(*p);
    }
    return out;
}

inline void appendFloatArray(std::string& out, const char* key, const float* arr, int n) {
    out += ",\""; out += key; out += "\":[";
    char buf[32];
    for (int i = 0; i < n; i++) {
        if (i) out.push_back(',');
        std::snprintf(buf, sizeof(buf), "%.6g", (double)arr[i]);
        out += buf;
    }
    out.push_back(']');
}

inline bool extractArray(const std::string& json, const char* key, std::vector<float>& out) {
    out.clear();
    std::string pat = std::string("\"") + key + "\":[";
    size_t pos = json.find(pat);
    if (pos == std::string::npos) return false;
    pos += pat.size();
    const char* p = json.c_str() + pos;
    while (*p && *p != ']') {
        while (*p == ' ' || *p == ',' || *p == '\t' || *p == '\n' || *p == '\r') ++p;
        if (*p == ']' || !*p) break;
        char* end = nullptr;
        float v = std::strtof(p, &end);
        if (end == p) { ++p; continue; }
        out.push_back(v);
        p = end;
    }
    return !out.empty();
}

inline float extractNumber(const std::string& json, const char* key, float defVal) {
    std::string pat = std::string("\"") + key + "\":";
    size_t pos = json.find(pat);
    if (pos == std::string::npos) return defVal;
    const char* p = json.c_str() + pos + pat.size();
    while (*p == ' ' || *p == '\t') ++p;
    if (std::strncmp(p, "true", 4) == 0) return 1.f;
    if (std::strncmp(p, "false", 5) == 0) return 0.f;
    char* end = nullptr;
    float v = std::strtof(p, &end);
    return (end != p) ? v : defVal;
}

// kind: 0 = rack, 1 = slicer, 2 = grav_synth, 3 = grav_fx, 4 = genome
inline std::string encode(Engine& eng, int trk, int slot, int kind, const char* name) {
    float cfg[820]{};
    if (!eng.getTrackCfg(trk, cfg)) return "{}";
    std::string j = "{\"kind\":" + std::to_string(kind) + ",\"name\":\"" + jsonEscape(name) + "\"";
    if (kind == 0) {
        j += std::string(",\"chainsOn\":") + (cfg[808] > 0.5f ? "true" : "false");
        j += ",\"sel\":" + std::to_string(cfg[809]) + ",\"idx\":" + std::to_string((int)cfg[810]);
        appendFloatArray(j, "macros", cfg + 720, 8);
        float cflags[4]{}, cvol[4]{}, cpan[4]{}, clo[4]{}, chi[4]{};
        int pk = (int)cfg[811];
        for (int q = 0; q < 4; q++) {
            cflags[q] = (float)((pk >> (q * 3)) & 7);
            cvol[q] = cfg[812 + q]; cpan[q] = cfg[816 + q];
            clo[q] = cfg[712 + q]; chi[q] = cfg[716 + q];
        }
        appendFloatArray(j, "cflags", cflags, 4);
        appendFloatArray(j, "cvol", cvol, 4);
        appendFloatArray(j, "cpan", cpan, 4);
        appendFloatArray(j, "clo", clo, 4);
        appendFloatArray(j, "chi", chi, 4);
        j += ",\"fx\":[";
        for (int s = 0; s < 32; s++) {
            if (s) j.push_back(',');
            const int base = 42 + s * 10;
            const int ty = (int)cfg[base];
            if (ty < 0) { j += "null"; continue; }
            j += "{\"t\":" + std::to_string(ty) + ",\"on\":" + (cfg[base + 1] > 0.5f ? "true" : "false");
            appendFloatArray(j, "p", cfg + base + 2, 8);
            j.push_back('}');
        }
        j.push_back(']');
    } else if (kind == 1) {
        float ext[256]{};
        eng.getInstExt(trk, ext);
        appendFloatArray(j, "ext", ext, 200);
        appendFloatArray(j, "p", cfg + 25, 8);
    } else if (kind == 2) {
        float ext[32]{};
        eng.getInstExt(trk, ext);
        j += std::string(",\"anchor\":") + (ext[0] > 0.5f ? "true" : "false");
        appendFloatArray(j, "p", cfg + 25, 16);
    } else if (kind == 3) {
        const int base = 42 + std::clamp(slot, 0, 31) * 10;
        appendFloatArray(j, "p", cfg + base + 2, 8);
    } else if (kind == 4) {
        float ext[64]{};
        eng.getInstExt(trk, ext);
        j += ",\"seed\":" + std::to_string(ext[48]);
        appendFloatArray(j, "genes", ext, 48);
        appendFloatArray(j, "p", cfg + 25, 8);
    }
    j.push_back('}');
    return j;
}

inline bool decode(Engine& eng, int trk, int slot, int kind, const std::string& j) {
    if (j.size() < 4) return false;
    std::vector<float> arr;
    if (kind == 0) {
        eng.cmd(OP_TRK_SET, trk, 20, 0, extractNumber(j, "chainsOn", 0.f) > 0.5f ? 1.f : 0.f, 0.f);
        eng.cmd(OP_TRK_SET, trk, 21, 0, extractNumber(j, "sel", 0.f), 0.f);
        eng.cmd(OP_TRK_SET, trk, 22, 0, extractNumber(j, "idx", 0.f), 0.f);
        if (extractArray(j, "macros", arr))
            for (int q = 0; q < std::min(8, (int)arr.size()); q++)
                eng.cmd(OP_MOD_SET, trk, q, 0, arr[q], 0.f);
        if (extractArray(j, "cflags", arr))
            for (int q = 0; q < std::min(4, (int)arr.size()); q++) eng.cmd(OP_TRK_SET, trk, 32 + q, 0, arr[q], 0.f);
        if (extractArray(j, "cvol", arr))
            for (int q = 0; q < std::min(4, (int)arr.size()); q++) eng.cmd(OP_TRK_SET, trk, 24 + q, 0, arr[q], 0.f);
        if (extractArray(j, "cpan", arr))
            for (int q = 0; q < std::min(4, (int)arr.size()); q++) eng.cmd(OP_TRK_SET, trk, 28 + q, 0, arr[q], 0.f);
        if (extractArray(j, "clo", arr))
            for (int q = 0; q < std::min(4, (int)arr.size()); q++) eng.cmd(OP_TRK_SET, trk, 36 + q, 0, arr[q], 0.f);
        if (extractArray(j, "chi", arr))
            for (int q = 0; q < std::min(4, (int)arr.size()); q++) eng.cmd(OP_TRK_SET, trk, 40 + q, 0, arr[q], 0.f);
        size_t pos = j.find("\"fx\":[");
        if (pos != std::string::npos) {
            pos += 6;
            for (int s = 0; s < 32 && pos < j.size(); s++) {
                while (pos < j.size() && (j[pos] == ' ' || j[pos] == ',')) ++pos;
                if (pos >= j.size() || j[pos] == ']') break;
                if (j.compare(pos, 4, "null") == 0) {
                    eng.cmd(OP_FX_PUT, trk, s, -1, 0.f, 0.f);
                    pos += 4; continue;
                }
                if (j[pos] == '{') {
                    size_t endObj = j.find('}', pos);
                    if (endObj == std::string::npos) break;
                    std::string sub = j.substr(pos, endObj - pos + 1);
                    int ty = (int)extractNumber(sub, "t", -1.f);
                    eng.cmd(OP_FX_PUT, trk, s, ty, 0.f, 0.f);
                    if (ty >= 0) {
                        bool on = extractNumber(sub, "on", 1.f) > 0.5f;
                        eng.cmd(OP_FX_BYPASS, trk, s, on ? 0 : 1, 0.f, 0.f);
                        if (extractArray(sub, "p", arr))
                            for (int q = 0; q < std::min(8, (int)arr.size()); q++)
                                eng.cmd(OP_FX_SET, trk, s, q, arr[q], 0.f);
                    }
                    pos = endObj + 1;
                } else break;
            }
        }
        return true;
    } else if (kind == 1) {
        if (extractArray(j, "p", arr))
            for (int q = 0; q < std::min(8, (int)arr.size()); q++) eng.cmd(OP_INST_SET, trk, q, 0, arr[q], 0.f);
        if (extractArray(j, "ext", arr))
            for (int q = 0; q < std::min(200, (int)arr.size()); q++) eng.cmd(OP_INST_SET, trk, 16 + q, 0, arr[q], 0.f);
        return true;
    } else if (kind == 2) {
        float anc = extractNumber(j, "anchor", 0.f) > 0.5f ? 1.f : 0.f;
        eng.cmd(OP_INST_SET, trk, 16, 0, anc, 0.f);
        if (extractArray(j, "p", arr))
            for (int q = 0; q < std::min(16, (int)arr.size()); q++) eng.cmd(OP_INST_SET, trk, q, 0, arr[q], 0.f);
        return true;
    } else if (kind == 3) {
        if (extractArray(j, "p", arr))
            for (int q = 0; q < std::min(8, (int)arr.size()); q++) eng.cmd(OP_FX_SET, trk, slot, q, arr[q], 0.f);
        return true;
    } else if (kind == 4) {
        eng.cmd(OP_INST_SET, trk, 16 + 48, 0, extractNumber(j, "seed", 1.f), 0.f);
        if (extractArray(j, "genes", arr))
            for (int q = 0; q < std::min(48, (int)arr.size()); q++) eng.cmd(OP_INST_SET, trk, 16 + q, 0, arr[q], 0.f);
        if (extractArray(j, "p", arr))
            for (int q = 0; q < std::min(8, (int)arr.size()); q++) eng.cmd(OP_INST_SET, trk, q, 0, arr[q], 0.f);
        return true;
    }
    return false;
}

}  // namespace mdaw::preset
