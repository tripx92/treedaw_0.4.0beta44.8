#include <cassert>
#include "ParamFmt.h"
int main() {
    assert(mdaw::pfmt::fmtFx(0, 2, 0.6f) == "BP");
    assert(mdaw::pfmt::fmtFx(1, 1, 1.0f) == "20.0:1");
    assert(mdaw::pfmt::fmtSampler(2, 0.5f) == "+0.0 st");
    assert(mdaw::pfmt::fmtWt(3, 0.5f) == "50 ct");
    assert(mdaw::pfmt::compLabel(1, 1, "Ratio") == "Hold");
    assert(mdaw::pfmt::fmtComp(1, 0, 0.5f) == "25.00 ms");
    float m4[8] = {0.f, 0.5f, 60.f, 100.f, 0.25f, 0.5f, 64.f, 90.f}, ev[16]{};
    assert(mdaw::pfmt::buildMidiPreviewEvents(m4, 2, ev) == 4 && ev[0] == 0.f && ev[4] == 0.25f);
    int tids[1] = {0}; float pl5[5] = {0.f, 0.f, 0.f, 4.f, 0.f}; std::vector<float> out5;
    int cn = mdaw::pfmt::collectMidiNotes(tids, 1, true, false, 0.f, 4.f, pl5, 1, 8,
        [](int, int, float* b, int) { b[0]=0.f; b[1]=0.5f; b[2]=60.f; b[3]=100.f; return 1; },
        [](int, int) { return 2.f; }, [](int, int) { return 2; }, out5);
    assert(cn == 2 && out5[1] == 0.f && out5[6] == 2.f);
    uint8_t mb[] = {0x90, 60, 100, 64, 90, 0xB0, 1, 127}; int run = 0, msgs = 0;
    assert(mdaw::pfmt::parseMidiBytes(mb, 0, sizeof(mb), run, [&](int st, int, int){ msgs++; return st == 0xB0 ? 4 : 1; }) && msgs == 3);
    return 0;
}
