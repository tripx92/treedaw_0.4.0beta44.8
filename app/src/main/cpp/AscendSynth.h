#pragma once
// AscendSynth.h — инструмент #14 «Harmonic Ascend» (непрерывный логарифмический питч-глайд / Shepard-Risset Ladder + живая телеметрия).
#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstdint>
#include <cstring>

namespace mdaw {

class AscendSynth : public Instrument {
public:
    static constexpr int NV = 6;
    static constexpr int NLAYERS = 10;
    static constexpr float TWO_PI = 6.28318530718f;

    struct Voice {
        bool on = false, gate = false;
        int note = 60;
        float vel = 0.8f, env = 0.f, f0 = 261.63f;
        uint32_t age = 0;
        double phase = 0.0;
        double oscPh[NLAYERS][2]{};
        float lpL = 0.f, lpR = 0.f;
    };

    Voice vs[NV];
    Reverb rev;
    uint32_t clock = 0;
    int tailLeft = 0;
    float tele[64]{};

    AscendSynth() {
        type = 14;
        // 0: Rate (0.68 = плавный подъём), 1: Profile (0.2 = Fifths), 2: Span (0.5 = 3 октавы),
        // 3: Layers (0.6 = 7 слоёв), 4: Timbre (0.35), 5: Cutoff (0.72), 6: Space (0.45), 7: Env (0.35)
        const float defP[16] = {0.68f, 0.2f, 0.5f, 0.6f, 0.35f, 0.72f, 0.45f, 0.35f, 0.5f, 0.5f, 0.5f, 0.5f, 0.5f, 0.5f, 0.5f, 0.5f};
        for (int i = 0; i < 16; i++) p[i] = defP[i];
    }

    float getExt(int id) const override {
        return (id >= 0 && id < 64) ? tele[id] : 0.f;
    }

    void noteOn(int note, float vel) override {
        int k = -1;
        for (int i = 0; i < NV; i++) if (!vs[i].on) { k = i; break; }
        if (k < 0) {
            uint32_t oldest = 0;
            for (int i = 0; i < NV; i++) {
                const uint32_t a = clock - vs[i].age;
                if (a >= oldest) { oldest = a; k = i; }
            }
        }
        Voice& x = vs[k];
        x = Voice{};
        x.on = true; x.gate = true; x.note = note; x.vel = vel;
        x.f0 = 440.f * std::pow(2.f, ((float)note - 69.f) / 12.f);
        x.age = ++clock;
    }

    void noteOff(int note) override {
        for (auto& x : vs) if (x.on && x.gate && x.note == note) x.gate = false;
    }

    void allOff() override {
        for (auto& x : vs) { x.on = false; x.gate = false; x.env = 0.f; }
        tailLeft = 0;
        std::memset(tele, 0, sizeof(tele));
    }

    static inline float profileRatio(int prof, int k) {
        static const float rOct[10] = {1.f, 1.f, 1.f, 1.f, 1.f, 1.f, 1.f, 1.f, 1.f, 1.f};
        static const float rFifth[10] = {1.f, 1.498307f, 1.f, 1.498307f, 1.f, 1.498307f, 1.f, 1.498307f, 1.f, 1.498307f};
        static const float rTriad[10] = {1.f, 1.259921f, 1.498307f, 1.f, 1.259921f, 1.498307f, 1.122462f, 1.f, 1.259921f, 1.498307f};
        static const float rOver[10] = {1.f, 1.5f, 1.25f, 1.75f, 1.125f, 1.375f, 1.625f, 1.875f, 1.f, 1.5f};
        static const float rQuart[10] = {1.f, 1.33484f, 1.781797f, 1.f, 1.33484f, 1.781797f, 1.189207f, 1.587401f, 1.f, 1.33484f};
        const int idx = k % 10;
        switch (prof) {
            case 1: return rFifth[idx];
            case 2: return rTriad[idx];
            case 3: return rOver[idx];
            case 4: return rQuart[idx];
            default: return rOct[idx];
        }
    }

    void render(float* l, float* r, int n, double bpm) override {
        (void)bpm;
        bool any = false;
        for (auto& x : vs) if (x.on) any = true;
        if (!any && tailLeft <= 0) return;
        if (any) tailLeft = (int)(SR * (0.4f + p[6] * 1.6f));
        else tailLeft = std::max(0, tailLeft - n);

        const float rateSigned = (p[0] - 0.5f) * 2.f;   // -1..+1
        const float glideHz = rateSigned * std::fabs(rateSigned) * 0.85f;   // циклов/сек
        const int prof = std::clamp((int)(p[1] * 5.99f), 0, 5);
        const float spanOct = 1.f + std::round(p[2] * 4.f);   // 1..5 октав
        const int layers = std::clamp(2 + (int)std::round(p[3] * 8.f), 2, NLAYERS);
        const float timbre = clampf(p[4], 0.f, 1.f);
        const float cutHz = 140.f * std::pow(110.f, clampf(p[5], 0.f, 1.f));
        const float lpAlpha = clampf(1.f - std::exp(-TWO_PI * cutHz / SR), 0.002f, 0.98f);
        const float space = clampf(p[6], 0.f, 1.f);
        const float atkStep = 1.f / std::max(16.f, SR * (0.005f + p[7] * 0.65f));
        const float relStep = 1.f / std::max(32.f, SR * (0.06f + p[7] * 1.8f));

        rev.room = 0.68f + 0.28f * space;
        rev.damp = 0.32f;
        rev.width = 1.f;
        const float wet = space * 0.48f;
        const float spread = (prof == 5) ? 0.34f : 0.26f;

        float peakOut = 0.f;
        int activeCount = 0;

        for (int i = 0; i < n; i++) {
            float dryL = 0.f, dryR = 0.f;
            for (int vi = 0; vi < NV; vi++) {
                Voice& x = vs[vi];
                if (!x.on) continue;
                if (x.gate) x.env = std::min(1.f, x.env + atkStep);
                else {
                    x.env = std::max(0.f, x.env - relStep);
                    if (x.env <= 1e-5f) { x.on = false; continue; }
                }
                x.phase += (double)glideHz / SR;
                x.phase -= std::floor(x.phase);
                if (x.phase < 0.0) x.phase += 1.0;

                float vL = 0.f, vR = 0.f;
                const float invLayers = 1.f / (float)layers;
                for (int k = 0; k < layers; k++) {
                    float u = (float)x.phase + (float)k * invLayers;
                    u -= std::floor(u);
                    // Гауссово спектральное окно + мягкое затухание на границах 0 и 1 (0 щелчков!)
                    const float d = (u - 0.5f) / spread;
                    const float edge = std::sin(3.14159265f * u);
                    const float bell = std::exp(-0.5f * d * d) * edge * edge;

                    const float octOff = (u - 0.5f) * spanOct;
                    const float ratio = profileRatio(prof, k);
                    const float f = std::clamp(x.f0 * ratio * std::pow(2.f, octOff) * (prof == 5 ? 0.5f : 1.f), 24.f, 15500.f);
                    const float pan = ((k & 1) ? 1.f : -1.f) * (0.18f + 0.52f * space) * (0.3f + 0.7f * u);

                    for (int ch = 0; ch < 2; ch++) {
                        const float det = (ch == 0) ? (1.f - timbre * 0.0045f) : (1.f + timbre * 0.0045f);
                        x.oscPh[k][ch] += (double)(f * det) / SR;
                        x.oscPh[k][ch] -= std::floor(x.oscPh[k][ch]);
                        const float ph = (float)x.oscPh[k][ch];
                        const float sSin = std::sin(TWO_PI * ph);
                        const float sSaw = 2.f * ph - 1.f;
                        const float osc = sSin * (1.f - timbre * 0.65f) + sSaw * (timbre * 0.45f);
                        const float gCh = bell * ((ch == 0) ? (1.f - std::max(0.f, pan)) : (1.f + std::min(0.f, pan)));
                        if (ch == 0) vL += osc * gCh; else vR += osc * gCh;
                    }

                    if (i == n - 1 && vi == 0) {
                        tele[4 + k * 4 + 0] = u;
                        tele[4 + k * 4 + 1] = clampf(bell * x.env, 0.f, 1.f);
                        tele[4 + k * 4 + 2] = pan;
                        tele[4 + k * 4 + 3] = f;
                    }
                }
                const float norm = x.env * x.vel * (0.55f / std::sqrt((float)layers));
                x.lpL += lpAlpha * (vL * norm - x.lpL);
                x.lpR += lpAlpha * (vR * norm - x.lpR);
                dryL += std::tanh(x.lpL * 1.25f);
                dryR += std::tanh(x.lpR * 1.25f);
            }
            float wL = dryL, wR = dryR;
            if (wet > 0.001f) rev.proc(dryL, dryR, wL, wR);
            const float outL = dryL + wL * wet;
            const float outR = dryR + wR * wet;
            l[i] += outL;
            r[i] += outR;
            peakOut = std::max(peakOut, std::max(std::fabs(outL), std::fabs(outR)));
        }

        for (int vi = 0; vi < NV; vi++) {
            if (vs[vi].on) {
                activeCount++;
                if (activeCount == 1) tele[1] = (float)vs[vi].phase;
            }
        }
        tele[0] = clampf(peakOut, 0.f, 1.f);
        tele[2] = (float)activeCount;
        tele[3] = (float)layers;
    }
};

}  // namespace mdaw
