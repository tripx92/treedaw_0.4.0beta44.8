#include <cassert>
#include <memory>
#include <vector>
#include "Engine.h"

int main() {
    auto ep = std::make_unique<mdaw::Engine>();
    auto& en = *ep;
    en.cmd(mdaw::OP_TRK_CREATE, 0, mdaw::TT_INST, -1, 0.f, 0.f);
    std::vector<float> out(512, 0.f);
    en.renderBlock(out.data(), 128);
    assert(en.setInstrument(0, 14));
    en.cmd(mdaw::OP_NOTE_ON, 0, 60, 100, 0.f, 0.f);
    float rms = 0.f;
    for (int b = 0; b < 40; b++) {
        std::fill(out.begin(), out.end(), 0.f);
        en.renderBlock(out.data(), 128);
        for (float s : out) rms += s * s;
    }
    assert(rms > 0.05f);
    float ext[64]{};
    assert(en.getInstExt(0, ext, 64));
    assert(ext[0] > 0.01f && ext[2] >= 1.f);
    en.cmd(mdaw::OP_NOTE_OFF, 0, 60, 0, 0.f, 0.f);
    return 0;
}
