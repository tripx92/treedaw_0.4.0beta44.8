#pragma once
#include "Instruments.h"
#include "Slicer.h"
#include <atomic>

namespace mdaw {

class SuperSlicerInst : public Instrument {
public:
    static constexpr int MAX_SLOTS = 4;
    static constexpr int MAX_STEPS = 16;
    static constexpr int MAX_VOICES = 8;

    struct Voice {
        bool on = false;
        int slot = 0, slice = 0, bus = 0;
        double pos = 0.0, startPos = 0.0, endPos = 0.0, rate = 1.0;
        bool rev = false;
        float gain = 1.f, fadeIn = 0.f, fadeOut = 0.f;
        int age = 0, totalSamples = 0, playedSamples = 0;
    };

private:
    SampleData* smp[MAX_SLOTS] = {};
    SliceSet* slc[MAX_SLOTS] = {};
    float ext[640] = {};
    Voice vs[MAX_VOICES];
    int voiceClock = 0, lastStep = -1, lastSub = -1;
    std::atomic<int> curStep{-1}, activeSlot{0};
    Rng rng;
    float fLp[3] = {}, fBp[3] = {}, envFol = 0.f, pumpPh = 0.f, stutPh = 0.f;
    float dlyL[16384] = {}, dlyR[16384] = {}, rvbL[8192] = {}, rvbR[8192] = {}, stutBuf[4096] = {};
    int dlyIdx = 0, rvbIdx = 0, stutIdx = 0;

    void resliceSlot(int sl) {
        if (sl < 0 || sl >= MAX_SLOTS || !smp[sl]) return;
        SampleData* s = smp[sl];
        int mode = (int)std::lround(ext[5 + sl]);
        float sens = clampf(ext[9 + sl], 0.05f, 1.f);
        double bpmNow = std::max(40.0, (double)ext[148]);
        float fpb = (float)(SR * 60.0 / bpmNow);
        int sMode = slicer::TRANSIENT, param = 16;
        if (mode == 2) sMode = slicer::BEAT_1_8;
        else if (mode == 3) sMode = slicer::BEAT_1_16;
        else if (mode == 4) { sMode = slicer::REGIONS; param = std::max(4, std::min(32, (int)std::lround(4 + sens * 28))); }
        std::vector<int> pts = slicer::slice(s->l, s->r, s->frames, SR, sMode, param, fpb, mode == 1 ? sens * 0.7f : sens);
        if ((int)pts.size() < 2) pts = slicer::slice(s->l, s->r, s->frames, SR, slicer::REGIONS, 8, fpb, sens);
        SliceSet* ns = new SliceSet();
        ns->n = std::min((int)pts.size(), slicer::MAX_SLICES);
        for (int i = 0; i < ns->n; i++) ns->pos[i] = pts[i];
        delete slc[sl]; slc[sl] = ns;
    }

    void triggerSlice(int slot, int sliceIdx, float vel, float pitchSt, bool rev, float gateFrac, float fadeSigned, int bus, double stepSamples, double bpm) {
        if (slot < 0 || slot >= MAX_SLOTS) return;
        SampleData* s = smp[slot];
        if (!s || s->frames < 16) return;
        SliceSet* ss = slc[slot];
        int nSl = (ss && ss->n > 0) ? ss->n : 1;
        int idx = ((sliceIdx % nSl) + nSl) % nSl;
        int st = (ss && ss->n > 0) ? clampf((float)ss->pos[idx], 0.f, (float)(s->frames - 16)) : 0;
        int en = (ss && ss->n > 0 && idx + 1 < ss->n) ? clampf((float)ss->pos[idx + 1], (float)(st + 16), (float)s->frames) : s->frames;
        int vi = 0, bestAge = 1e9;
        for (int i = 0; i < MAX_VOICES; i++) {
            if (!vs[i].on) { vi = i; break; }
            if (vs[i].age < bestAge) { bestAge = vs[i].age; vi = i; }
        }
        Voice& vc = vs[vi];
        vc.on = true; vc.slot = slot; vc.slice = idx; vc.bus = bus; vc.age = ++voiceClock; vc.rev = rev;
        vc.startPos = (double)st; vc.endPos = (double)en;
        vc.pos = rev ? (double)(en - 1) : (double)st;
        double slotSt = (double)ext[160 + slot] + (double)pitchSt;
        double stretchRatio = 1.0;
        if (ext[164 + slot] > 0.5f && s->frames > SR / 4) {
            double sec = (double)s->frames / SR;
            double estBars = std::max(1.0, std::round(sec * (bpm / 60.0) / 4.0));
            double targetSec = estBars * 4.0 * (60.0 / std::max(40.0, bpm));
            stretchRatio = clampf((float)(sec / std::max(0.1, targetSec)), 0.5f, 2.0f);
        }
        double basePitch = (v(4) - 0.5f) * 24.0 + slotSt;
        vc.rate = std::pow(2.0, basePitch / 12.0) * stretchRatio;
        vc.gain = vel * v(7) * 1.15f;
        int maxWin = std::max(64, (int)(stepSamples * clampf(gateFrac, 0.08f, 1.0f)));
        int sliceLen = std::max(64, (int)((en - st) / std::max(0.1, vc.rate)));
        vc.totalSamples = std::min(maxWin, sliceLen);
        vc.playedSamples = 0;
        float fAbs = std::fabs(clampf(fadeSigned, -1.f, 1.f));
        vc.fadeIn = (fadeSigned < -0.02f) ? std::max(64.f, vc.totalSamples * (0.05f + 0.65f * fAbs)) : std::max(32.f, vc.totalSamples * 0.01f);
        vc.fadeOut = (fadeSigned > 0.02f) ? std::max(64.f, vc.totalSamples * (0.05f + 0.70f * fAbs)) : std::max(48.f, vc.totalSamples * 0.025f);
        envFol = 1.0f;
    }

    int quantizePitchToMask(int rawSt, int mask, bool upOnly) {
        if (mask <= 0) return rawSt;
        int best = rawSt, bestDist = 999, lo = upOnly ? 0 : -12;
        for (int d = lo; d <= 12; d++) {
            int pc = ((d % 12) + 12) % 12;
            if ((mask & (1 << pc)) != 0) {
                int dist = std::abs(d - rawSt);
                if (dist < bestDist) { bestDist = dist; best = d; }
            }
        }
        return best;
    }
public:
    SuperSlicerInst() {
        type = 12; rng.seed(90210);
        p[0] = 1.0f; p[1] = 0.0f; p[2] = 0.0f; p[3] = 0.0f;
        p[4] = 0.5f; p[5] = 1.0f; p[6] = 1.0f; p[7] = 0.85f;
        ext[0] = 0.f; ext[1] = 1.f; ext[4] = 0.f; ext[148] = 140.f;
        for (int i = 0; i < MAX_SLOTS; i++) { ext[9 + i] = 0.55f; ext[164 + i] = 1.f; }
        for (int s = 0; s < MAX_STEPS; s++) {
            int b = 16 + s * 8;
            ext[b + 0] = 0.f; ext[b + 1] = (float)s; ext[b + 2] = 1.0f; ext[b + 3] = 0.0f;
            ext[b + 4] = 1.0f; ext[b + 5] = 0.0f; ext[b + 6] = 1.0f; ext[b + 7] = 0.0f;
            ext[170 + s] = 1.0f;
        }
        ext[190] = 0.35f; ext[191] = 0.25f; ext[192] = 0.35f; ext[193] = 0.30f;
        ext[194] = 0.0f;  ext[195] = 0.25f; ext[196] = 0.0f;  ext[197] = 0.25f;
    }
    ~SuperSlicerInst() override {
        for (int i = 0; i < MAX_SLOTS; i++) { sampleRelease(smp[i]); delete slc[i]; }
    }
    SampleData* swapSample(SampleData* s, int slotHint) override {
        int sl = (slotHint >= 0 && slotHint < MAX_SLOTS) ? slotHint : clampf(ext[0], 0.f, (float)(MAX_SLOTS - 1));
        for (auto& vc : vs) if (vc.slot == sl) vc.on = false;
        SampleData* old = smp[sl]; smp[sl] = s;
        if (s) resliceSlot(sl);
        return old;
    }
    SliceSet* swapSlices(SliceSet* s) override {
        int sl = clampf(ext[0], 0.f, (float)(MAX_SLOTS - 1));
        SliceSet* old = slc[sl]; slc[sl] = s; return old;
    }
    void setExt(int id, float val) override {
        int sl = activeSlot.load();
        if (id == 144 && smp[sl] && smp[sl]->frames > 64 && slc[sl] && slc[sl]->n < slicer::MAX_SLICES) {
            int pos = (int)clampf(val * smp[sl]->frames, 32.f, (float)(smp[sl]->frames - 32));
            std::vector<int> pts(slc[sl]->pos, slc[sl]->pos + slc[sl]->n);
            pts.push_back(pos);
            pts = slicer::finalize(pts, smp[sl]->frames, 32);
            SliceSet* ns = new SliceSet(); ns->n = std::min((int)pts.size(), slicer::MAX_SLICES);
            for (int i = 0; i < ns->n; i++) ns->pos[i] = pts[i];
            delete slc[sl]; slc[sl] = ns; return;
        }
        if (id == 145 && slc[sl] && slc[sl]->n > 1) {
            int idx = (int)std::lround(val);
            if (idx > 0 && idx < slc[sl]->n) {
                for (int i = idx; i < slc[sl]->n - 1; i++) slc[sl]->pos[i] = slc[sl]->pos[i + 1];
                slc[sl]->n--;
            }
            return;
        }
        if (id == 146 && smp[sl] && slc[sl]) {
            int idx = (int)std::floor(val); float frac = val - idx;
            if (idx > 0 && idx < slc[sl]->n) {
                int lo = slc[sl]->pos[idx - 1] + 32;
                int hi = (idx + 1 < slc[sl]->n ? slc[sl]->pos[idx + 1] : smp[sl]->frames) - 32;
                if (hi > lo) slc[sl]->pos[idx] = (int)clampf(frac * smp[sl]->frames, (float)lo, (float)hi);
            }
            return;
        }
        if (id == 147) { resliceSlot((int)clampf(val, 0.f, (float)(MAX_SLOTS - 1))); return; }
        if (id >= 0 && id < 640) {
            ext[id] = val;
            if (id == 0) activeSlot.store((int)clampf(val, 0.f, (float)(MAX_SLOTS - 1)));
            if (id >= 5 && id <= 12) resliceSlot((id - 5) % MAX_SLOTS);
        }
    }
    float getExt(int id) const override {
        if (id == 150) return (float)curStep.load();
        if (id >= 152 && id < 156) { int k = id - 152; return smp[k] ? (float)smp[k]->frames : 0.f; }
        if (id >= 156 && id < 160) { int k = id - 156; return slc[k] ? (float)slc[k]->n : 0.f; }
        if (id >= 200 && id < 328) {
            int sl = activeSlot.load(); SampleData* s = smp[sl]; if (!s || s->frames < 128) return 0.f;
            int bin = id - 200, a = (int)((long long)bin * s->frames / 128), b = std::min(s->frames, std::max(a + 1, (int)((long long)(bin + 1) * s->frames / 128)));
            int step = std::max(1, (b - a) / 16); float pk = 0.f;
            for (int i = a; i < b; i += step) { float v = std::fabs(s->l[i]); if (s->r) v = std::max(v, std::fabs(s->r[i])); if (v > pk) pk = v; }
            return pk;
        }
        if (id >= 328 && id < 392) {
            int sl = activeSlot.load(); SampleData* s = smp[sl]; SliceSet* ss = slc[sl]; int idx = id - 328;
            if (!s || s->frames < 16 || !ss || idx >= ss->n) return -1.f;
            return (float)ss->pos[idx] / (float)s->frames;
        }
        if (id >= 392 && id < 584) {
            int k = id - 392, sl = k / 48, bin = k % 48; SampleData* s = smp[sl]; if (!s || s->frames < 48) return 0.f;
            int a = (int)((long long)bin * s->frames / 48), b = std::min(s->frames, std::max(a + 1, (int)((long long)(bin + 1) * s->frames / 48)));
            int step = std::max(1, (b - a) / 8); float pk = 0.f;
            for (int i = a; i < b; i += step) { float v = std::fabs(s->l[i]); if (s->r) v = std::max(v, std::fabs(s->r[i])); if (v > pk) pk = v; }
            return pk;
        }
        if (id == 584 || id == 585) {
            for (int i = MAX_VOICES - 1; i >= 0; i--) if (vs[i].on && vs[i].totalSamples > 0)
                return (id == 584) ? (float)(vs[i].slot * 100 + vs[i].slice) : clampf((float)vs[i].playedSamples / (float)vs[i].totalSamples, 0.f, 1.f);
            return -1.f;
        }
        return (id >= 0 && id < 640) ? ext[id] : 0.f;
    }
    void noteOn(int note, float vel) override {
        if (note < 36) return;
        int sl = activeSlot.load(); if (!smp[sl]) for (int k = 0; k < MAX_SLOTS; k++) if (smp[k]) { sl = k; break; }
        triggerSlice(sl, note - 36, vel, 0.f, false, v(0), 0.f, 0, SR * 0.5, std::max(40.0, (double)ext[148]));
    }
    void noteOff(int) override {}
    void allOff() override { for (auto& vc : vs) vc.on = false; lastStep = -1; lastSub = -1; curStep.store(-1); }
    void render(float* l, float* r, int n, double bpm) override {
        ext[148] = (float)bpm;
        const bool seqOn = ext[1] > 0.5f;
        const int numSteps = std::max(4, std::min(MAX_STEPS, (int)std::lround(4.0 + v(6) * 12.0)));
        const double stepBeats = (v(5) >= 0.5f) ? 0.25 : 0.5;
        const double stepSamples = (60.0 / std::max(20.0, bpm)) * stepBeats * SR;
        if (!seqOn || beat < 0.0) {
            if (lastStep >= 0) allOff();
            lastStep = -1; lastSub = -1; curStep.store(-1);
        } else {
            double totalSteps = beat / stepBeats;
            int stepIdx = ((int)std::floor(totalSteps)) % numSteps;
            if (stepIdx < 0) stepIdx += numSteps;
            int b = 16 + stepIdx * 8, rep = std::max(1, std::min(4, (int)std::lround(ext[b + 4])));
            int subIdx = (int)std::floor((totalSteps - std::floor(totalSteps)) * rep);
            if (stepIdx != lastStep || subIdx != lastSub) {
                lastStep = stepIdx; lastSub = subIdx; curStep.store(stepIdx);
                int smpSlot = (int)std::lround(ext[b + 0]), slcIdx = (int)std::lround(ext[b + 1]);
                float stGate = ext[b + 2], stFade = ext[b + 3], stPitch = ext[b + 5], stChance = ext[b + 6];
                int flags = (int)std::lround(ext[b + 7]); bool rev = (flags & 1) != 0; int bus = (flags >> 2) & 3;
                if (smpSlot >= 0 && smpSlot < MAX_SLOTS && (rng.next() * 0.5f + 0.5f) <= clampf(stChance * (1.0f - v(3) * 0.45f), 0.f, 1.f)) {
                    if (ext[4] > 0.02f && (rng.next() * 0.5f + 0.5f) < ext[4] && slc[smpSlot] && slc[smpSlot]->n > 1)
                        slcIdx = (slcIdx + 1 + (int)((rng.next() * 0.5f + 0.5f) * 3.f)) % slc[smpSlot]->n;
                    if (v(2) > 0.02f && (rng.next() * 0.5f + 0.5f) < v(2)) {
                        bool upOnly = ext[3] > 0.5f;
                        int raw = upOnly ? (int)std::lround((rng.next() * 0.5f + 0.5f) * 12.f) : (int)std::lround(((rng.next() * 0.5f + 0.5f) - 0.5f) * 24.f);
                        stPitch += (float)quantizePitchToMask(raw, (int)std::lround(ext[2]), upOnly);
                    }
                    if (v(3) > 0.35f && (rng.next() * 0.5f + 0.5f) < (v(3) - 0.35f) * 0.5f) rev = !rev;
                    triggerSlice(smpSlot, slcIdx, 0.92f * clampf(ext[170 + stepIdx], 0.f, 1.5f), stPitch, rev, clampf(stGate * v(0), 0.08f, 1.0f) / rep, std::fabs(stFade) > 0.02f ? stFade : v(1), bus, stepSamples, bpm);
                }
            }
        }
        float b1L[512] = {}, b1R[512] = {}, b2L[512] = {}, b2R[512] = {}, mL[512] = {}, mR[512] = {};
        int blk = std::min(n, 512);
        for (auto& vc : vs) {
            if (!vc.on || !smp[vc.slot] || smp[vc.slot]->frames < 4) { vc.on = false; continue; }
            SampleData* s = smp[vc.slot];
            float* dL = (vc.bus == 1) ? b1L : (vc.bus == 2 ? b2L : mL);
            float* dR = (vc.bus == 1) ? b1R : (vc.bus == 2 ? b2R : mR);
            for (int i = 0; i < blk; i++) {
                int idx0 = (int)vc.pos;
                if (vc.playedSamples >= vc.totalSamples || idx0 < 0 || idx0 >= s->frames - 1) { vc.on = false; break; }
                float fr = (float)(vc.pos - idx0);
                float oL = s->l[idx0] + (s->l[idx0 + 1] - s->l[idx0]) * fr;
                float oR = s->r ? (s->r[idx0] + (s->r[idx0 + 1] - s->r[idx0]) * fr) : oL;
                float env = (vc.playedSamples < vc.fadeIn ? (float)vc.playedSamples / vc.fadeIn : 1.f) * ((vc.totalSamples - vc.playedSamples) < vc.fadeOut ? (float)(vc.totalSamples - vc.playedSamples) / vc.fadeOut : 1.f);
                dL[i] += oL * vc.gain * env; dR[i] += oR * vc.gain * env;
                vc.pos += vc.rev ? -vc.rate : vc.rate; vc.playedSamples++;
            }
        }
        const int dlyLen = std::max(64, std::min(16383, (int)(SR * (60.0 / std::max(40.0, bpm)) * 0.75)));
        const int stutLen = std::max(64, std::min(4095, (int)(SR * (60.0 / std::max(40.0, bpm)) * 0.125)));
        for (int i = 0; i < blk; i++) {
            envFol *= 0.9992f;
            if (ext[190] > 0.02f) { float cut = clampf(0.06f + (1.f - ext[190]) * 0.65f + envFol * ext[190] * 0.35f, 0.04f, 0.85f); fLp[0] += cut * (b1L[i] - fLp[0]); fLp[1] += cut * (b1R[i] - fLp[1]); b1L[i] = fLp[0]; b1R[i] = fLp[1]; }
            if (ext[191] > 0.02f) { int rd = (dlyIdx - dlyLen + 16384) & 16383; float dl = dlyL[rd], dr = dlyR[rd]; dlyL[dlyIdx] = b1L[i] + dr * 0.42f; dlyR[dlyIdx] = b1R[i] + dl * 0.42f; dlyIdx = (dlyIdx + 1) & 16383; b1L[i] += dl * ext[191]; b1R[i] += dr * ext[191]; }
            if (ext[192] > 0.02f) { int r1 = (rvbIdx - 3491 + 8192) & 8191, r2 = (rvbIdx - 5237 + 8192) & 8191; float rv = 0.5f * (rvbL[r1] + rvbR[r2]); rvbL[rvbIdx] = b1L[i] + rv * 0.58f; rvbR[rvbIdx] = b1R[i] - rv * 0.58f; rvbIdx = (rvbIdx + 1) & 8191; b1L[i] += rv * ext[192]; b1R[i] += rv * ext[192]; }
            stutBuf[stutIdx] = 0.5f * (b2L[i] + b2R[i]);
            if (ext[193] > 0.05f) { int srd = (stutIdx - (stutIdx % stutLen) + 4096) & 4095; b2L[i] = b2L[i] * (1.f - ext[193] * 0.7f) + stutBuf[srd] * ext[193]; b2R[i] = b2R[i] * (1.f - ext[193] * 0.7f) + stutBuf[srd] * ext[193]; }
            stutIdx = (stutIdx + 1) & 4095;
            if (ext[194] > 0.02f) { b2L[i] = b2L[i] * (1.f - ext[194]) + std::tanh(b2L[i] * 2.8f) * 0.8f * ext[194]; b2R[i] = b2R[i] * (1.f - ext[194]) + std::tanh(b2R[i] * 2.8f) * 0.8f * ext[194]; }
            float sL = mL[i] + b1L[i] + b2L[i], sR = mR[i] + b1R[i] + b2R[i];
            if (ext[196] > 0.02f) { float drv = 1.f + ext[196] * 5.f; sL = std::tanh(sL * drv); sR = std::tanh(sR * drv); }
            if (ext[197] > 0.02f) { sL = sL * (1.f - ext[197]) + std::tanh(sL * 2.4f) * 0.85f * ext[197]; sR = sR * (1.f - ext[197]) + std::tanh(sR * 2.4f) * 0.85f * ext[197]; }
            if (ext[195] > 0.02f) { pumpPh += (float)(std::max(40.0, bpm) / 60.0) / SR; if (pumpPh >= 1.f) pumpPh -= 1.f; float dk = 1.f - ext[195] * (1.f - pumpPh * pumpPh); sL *= dk; sR *= dk; }
            l[i] += clampf(sL, -1.2f, 1.2f); r[i] += clampf(sR, -1.2f, 1.2f);
        }
    }
};

}
