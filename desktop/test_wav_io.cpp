#include <cassert>
#include <cmath>
#include <cstdio>
#include <vector>
#include "WavIo.h"

int main() {
    const char* p = "/tmp/test_treedaw_wavio.wav";
    FILE* f = std::fopen(p, "wb");
    assert(f);
    int rate = 24000, ch = 1, bits = 16, fr = 2400;
    uint32_t dataBytes = fr * ch * (bits / 8);
    uint32_t riffSz = 36 + dataBytes;
    std::fwrite("RIFF", 1, 4, f); std::fwrite(&riffSz, 4, 1, f); std::fwrite("WAVE", 1, 4, f);
    std::fwrite("fmt ", 1, 4, f); uint32_t fmtSz = 16; std::fwrite(&fmtSz, 4, 1, f);
    uint16_t pcmFmt = 1, nCh = 1, align = 2, bpsBits = 16; uint32_t sr = rate, byteRate = rate * 2;
    std::fwrite(&pcmFmt, 2, 1, f); std::fwrite(&nCh, 2, 1, f); std::fwrite(&sr, 4, 1, f);
    std::fwrite(&byteRate, 4, 1, f); std::fwrite(&align, 2, 1, f); std::fwrite(&bpsBits, 2, 1, f);
    std::fwrite("data", 1, 4, f); std::fwrite(&dataBytes, 4, 1, f);
    for (int i = 0; i < fr; i++) {
        int16_t s = (int16_t)(16000.f * std::sin(6.2831853f * 440.f * i / rate));
        std::fwrite(&s, 2, 1, f);
    }
    std::fclose(f);

    double sec = mdaw::wavio::probeSeconds(p);
    assert(std::fabs(sec - 0.1) < 1e-4);

    std::vector<float> pcm; int meta[3]{};
    assert(mdaw::wavio::decodeFile(p, 10, pcm, meta) && meta[0] == fr && meta[1] == 1 && meta[2] == rate);

    float peaks[2048]{}; int outFr = 0, outCh = 0;
    assert(mdaw::wavio::decodeToStream(p, "/tmp/test_treedaw_wavio.l.f32", "", peaks, outFr, outCh));
    assert(outFr >= 4795 && outFr <= 4805 && outCh == 1 && peaks[100] > 0.4f);
    std::remove(p); std::remove("/tmp/test_treedaw_wavio.l.f32");
    return 0;
}
