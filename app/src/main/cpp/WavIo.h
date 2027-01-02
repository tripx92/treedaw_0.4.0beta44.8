#pragma once
// WavIo.h — быстрый C++20 парсер RIFF/WAVE, декодер (8/16/24/32-bit PCM & IEEE float32),
// кубический Эрмитов ресемплер в 48 кГц, потоковая запись .l.f32/.r.f32 и построение карты пиков 2048 бинов.
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <string>
#include <vector>

namespace mdaw::wavio {

struct Header {
    int ch = 0, rate = 0, bits = 0, fmt = 0;
    uint64_t dataOff = 0, dataLen = 0;
};

inline uint16_t rd16(const uint8_t* p) { return (uint16_t)p[0] | ((uint16_t)p[1] << 8); }
inline uint32_t rd32(const uint8_t* p) { return (uint32_t)p[0] | ((uint32_t)p[1] << 8) | ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24); }

inline bool parseHeader(FILE* f, Header& h) {
    if (!f) return false;
    std::fseek(f, 0, SEEK_END);
    uint64_t fsz = (uint64_t)std::ftell(f);
    std::fseek(f, 0, SEEK_SET);
    uint8_t riff[12];
    if (std::fread(riff, 1, 12, f) < 12) return false;
    if (std::memcmp(riff, "RIFF", 4) != 0 || std::memcmp(riff + 8, "WAVE", 4) != 0) return false;
    while ((uint64_t)std::ftell(f) + 8 <= fsz) {
        uint8_t ck[8];
        if (std::fread(ck, 1, 8, f) < 8) break;
        uint32_t sz = rd32(ck + 4);
        if (std::memcmp(ck, "fmt ", 4) == 0) {
            uint32_t toRead = std::min<uint32_t>(sz, 40u);
            uint8_t b[40]{};
            if (std::fread(b, 1, toRead, f) < toRead) return false;
            h.fmt = rd16(b);
            h.ch = rd16(b + 2);
            h.rate = (int)rd32(b + 4);
            h.bits = rd16(b + 14);
            if (h.fmt == 0xFFFE && toRead >= 26) h.fmt = rd16(b + 24);
            long skip = (long)(sz - toRead) + (long)(sz & 1u);
            if (skip > 0) std::fseek(f, skip, SEEK_CUR);
        } else if (std::memcmp(ck, "data", 4) == 0) {
            uint64_t pos = (uint64_t)std::ftell(f);
            h.dataOff = pos;
            h.dataLen = (sz == 0 || pos + sz > fsz) ? (fsz - pos) : sz;
            return h.ch > 0 && h.rate > 0 && h.bits >= 8;
        } else {
            std::fseek(f, (long)sz + (long)(sz & 1u), SEEK_CUR);
        }
    }
    return false;
}

inline double probeSeconds(const char* path) {
    FILE* f = path ? std::fopen(path, "rb") : nullptr;
    if (!f) return -1.0;
    Header h{};
    bool ok = parseHeader(f, h);
    std::fclose(f);
    if (!ok) return -1.0;
    int bps = (h.bits / 8) * h.ch;
    return (bps > 0 && h.rate > 0) ? (double)h.dataLen / (double)bps / (double)h.rate : -1.0;
}

inline float decodeSample(const uint8_t* p, int fmt, int bits) {
    if (fmt == 3 && bits == 32) {
        float v = 0.f;
        std::memcpy(&v, p, 4);
        return v;
    }
    if (bits == 8) return ((int)p[0] - 128) / 128.f;
    if (bits == 16) {
        int16_t v = (int16_t)rd16(p);
        return (float)v / 32768.f;
    }
    if (bits == 24) {
        int32_t v = ((int32_t)(int8_t)p[2] << 16) | ((int32_t)p[1] << 8) | (int32_t)p[0];
        return (float)v / 8388608.f;
    }
    int32_t v = (int32_t)rd32(p);
    return (float)v / 2147483648.f;
}

// Возвращает декодированный interleaved stereo/mono float32 (metaOut: [frames, outCh, rate])
inline bool decodeFile(const char* path, int maxSeconds, std::vector<float>& outPcm, int metaOut[3]) {
    FILE* f = path ? std::fopen(path, "rb") : nullptr;
    if (!f) return false;
    Header h{};
    if (!parseHeader(f, h) || (h.fmt != 1 && h.fmt != 3) || (h.bits != 8 && h.bits != 16 && h.bits != 24 && h.bits != 32) || h.ch < 1 || h.ch > 8) {
        std::fclose(f);
        return false;
    }
    int outCh = std::min(2, h.ch);
    int bytesPer = h.bits / 8;
    int frameBytes = bytesPer * h.ch;
    uint64_t totalFrames = h.dataLen / (uint64_t)frameBytes;
    if (maxSeconds > 0) totalFrames = std::min<uint64_t>(totalFrames, (uint64_t)maxSeconds * (uint64_t)h.rate);
    if (totalFrames < 16) { std::fclose(f); return false; }

    std::fseek(f, (long)h.dataOff, SEEK_SET);
    outPcm.resize((size_t)totalFrames * (size_t)outCh);
    constexpr size_t CHUNK = 8192;
    std::vector<uint8_t> raw(CHUNK * (size_t)frameBytes);
    uint64_t done = 0;
    while (done < totalFrames) {
        size_t n = (size_t)std::min<uint64_t>(CHUNK, totalFrames - done);
        size_t got = std::fread(raw.data(), (size_t)frameBytes, n, f);
        if (got == 0) break;
        for (size_t i = 0; i < got; i++) {
            for (int c = 0; c < outCh; c++) {
                const uint8_t* sp = raw.data() + (i * (size_t)h.ch + (size_t)c) * (size_t)bytesPer;
                outPcm[(done + i) * (size_t)outCh + (size_t)c] = decodeSample(sp, h.fmt, h.bits);
            }
        }
        done += got;
    }
    std::fclose(f);
    outPcm.resize((size_t)done * (size_t)outCh);
    metaOut[0] = (int)done; metaOut[1] = outCh; metaOut[2] = h.rate;
    return done >= 16;
}

inline float hermite(float a, float b, float c, float d, float t) {
    float c1 = 0.5f * (c - a);
    float c2 = a - 2.5f * b + 2.f * c - 0.5f * d;
    float c3 = 0.5f * (d - a) + 1.5f * (b - c);
    return ((c3 * t + c2) * t + c1) * t + b;
}

// Потоковое декодирование WAV -> планарные float32 файлы 48 кГц (pathL, pathR) + 2048 пиков.
inline bool decodeToStream(const char* wavPath, const char* pathL, const char* pathR, float peaks2048[2048], int& outFrames, int& outCh) {
    std::vector<float> pcm;
    int meta[3]{};
    if (!decodeFile(wavPath, 0, pcm, meta)) return false;
    int inFr = meta[0], ch = meta[1], rate = meta[2];
    outCh = ch;
    std::vector<float> l(inFr), r(inFr);
    for (int i = 0; i < inFr; i++) {
        l[i] = pcm[i * ch];
        r[i] = (ch >= 2) ? pcm[i * ch + 1] : l[i];
    }
    std::vector<float> oL, oR;
    if (rate == 48000) {
        oL = std::move(l); oR = std::move(r);
    } else {
        double step = (double)rate / 48000.0;
        int est = (int)((double)inFr / step) + 4;
        oL.reserve(est); oR.reserve(est);
        double pos = 0.0;
        while (pos < (double)(inFr - 1)) {
            int i0 = (int)pos;
            float t = (float)(pos - i0);
            int im1 = std::max(0, i0 - 1), ip1 = std::min(inFr - 1, i0 + 1), ip2 = std::min(inFr - 1, i0 + 2);
            oL.push_back(hermite(l[im1], l[i0], l[ip1], l[ip2], t));
            oR.push_back(hermite(r[im1], r[i0], r[ip1], r[ip2], t));
            pos += step;
        }
    }
    outFrames = (int)oL.size();
    if (outFrames <= 0) return false;
    FILE* fl = std::fopen(pathL, "wb");
    if (!fl) return false;
    std::fwrite(oL.data(), sizeof(float), oL.size(), fl);
    std::fclose(fl);
    if (outCh >= 2 && pathR && *pathR) {
        FILE* fr = std::fopen(pathR, "wb");
        if (fr) { std::fwrite(oR.data(), sizeof(float), oR.size(), fr); std::fclose(fr); }
    }
    std::memset(peaks2048, 0, 2048 * sizeof(float));
    for (int b = 0; b < 2048; b++) {
        int a = (int)((int64_t)b * outFrames / 2048);
        int e = std::max(a + 1, (int)((int64_t)(b + 1) * outFrames / 2048));
        float mx = 0.f;
        for (int i = a; i < std::min(e, outFrames); i++) mx = std::max(mx, std::max(std::fabs(oL[i]), std::fabs(oR[i])));
        peaks2048[b] = mx;
    }
    return true;
}

}  // namespace mdaw::wavio
