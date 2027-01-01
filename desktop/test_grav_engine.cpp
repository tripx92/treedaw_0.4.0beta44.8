#include <cassert>
#include <cmath>
#include <cstdio>
#include "Engine.h"

int main() {
    using namespace mdaw;
    assert(GRAV_PRESET_TOTAL == 420);
    GravSynth syn;
    float l[512], r[512];
    for (int idx = 0; idx < GRAV_SYNTH_PRESETS; idx++) {
        syn.allOff();
        syn.loadPreset(idx);
        syn.noteOn(48, 0.9f);
        float pk = 0.f;
        for (int blk = 0; blk < 16; blk++) {
            std::memset(l, 0, sizeof(l)); std::memset(r, 0, sizeof(r));
            syn.render(l, r, 512, 120.0);
            for (int i = 0; i < 512; i++) {
                assert(std::isfinite(l[i]) && std::isfinite(r[i]));
                pk = std::max(pk, std::max(std::fabs(l[i]), std::fabs(r[i])));
            }
        }
        assert(pk > 1e-4f && pk <= 1.0f);
    }
    GravFX fx;
    FxCtx ctx{120.0, 0.0, nullptr, nullptr};
    for (int idx = 0; idx < GRAV_FX_PRESETS; idx++) {
        fx.reset();
        fx.loadPreset(idx);
        float pk = 0.f;
        for (int blk = 0; blk < 12; blk++) {
            for (int i = 0; i < 512; i++) { float s = 0.4f * std::sin(TWO_PI_F * 220.f * (blk * 512 + i) / SR); l[i] = s; r[i] = s; }
            fx.process(l, r, 512, ctx);
            for (int i = 0; i < 512; i++) {
                assert(std::isfinite(l[i]) && std::isfinite(r[i]));
                pk = std::max(pk, std::max(std::fabs(l[i]), std::fabs(r[i])));
            }
        }
        assert(pk > 1e-4f && pk <= 1.0f);
    }
    std::printf("OK: All 420 Gravitational Wave Engine presets verified!\n");
    return 0;
}
