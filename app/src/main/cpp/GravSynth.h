// GravSynth.h - инструмент «Gravitational Wave Engine» (type = 13): слияние двойной чёрной дыры Inspiral -> Merger -> Ringdown.
// Оригинальная реализация по формулам общей теории относительности; без аллокаций в render().
//
// ЕДИНИЦЫ: G = c = 1, масса m = G M / c^3 в секундах (M_sun = 4.925491e-6 с).
// ФИЗИКА (каждый пункт реализован как формула, а не как подгонка формы):
//  1) Инспираль, ведущий порядок пост-ньютоновского разложения (квадрупольная формула Эйнштейна):
//        f_gw(tau) = (1/pi) * (5 / (256 tau))^(3/8) * m_c^(-5/8),   tau = время до коалесценции,  m_c = eta^(3/5) m_tot  (chirp mass)
//        df/dt = (96/5) pi^(8/3) m_c^(5/3) f^(11/3),   амплитуда деформации h ~ m_c^(5/3) f^(2/3) / d  (нормируется на пик)
//     Фаза - строго интеграл 2 pi f dt (аккумулятор), без скачков.
//  2) Переход к слиянию: на частоте последней устойчивой круговой орбиты f_ISCO = 1/(pi 6^(3/2) m_tot) PN-закон отдаёт управление фазе
//     plunge-merger длительностью ~12 m_tot; частота - эрмитов кубический шов f_ISCO -> f_ring (наклон на стыке = PN-наклон, в момент
//     слияния df/dt = 0): C1-непрерывно по частоте, фазе и амплитуде.
//  3) Энергия, унесённая волнами: масса остатка m_f = m_tot (1 - E_rad),  E_rad = 0.0483 (4 eta)^2  (0.0483 - равные массы, ~ eta^2 при малых eta).
//  4) Ringdown: квазинормальные моды Керра (фиты Berti-Cardoso-Will для (l,m,n) = 220, 221, 330, 210):
//        f_lmn = w_lmn(a*) / (2 pi m_f),   tau_lmn = Q_lmn / (pi f_lmn),   h = sum A_lmn exp(-(t - t_m)/tau) cos(2 pi f (t - t_m) + phi_m).
//     Нечётные по m моды (330, 210) пропорциональны delta = sqrt(1 - 4 eta) и обращаются в нуль для равных масс.
//  5) Масштабная инвариантность ОТО: всё определяется одной массой m_tot, f ~ 1/m, t ~ m. Музыкальная привязка - выбор массы:
//        Anchor = Ring  : f_220 = f_note (QNM основной тон строго на ноте);
//        Anchor = Start : f_gw в начале чирпа = f_note, длительность Inspiral Time задаёт массу (получаются нейтронно-звёздные, кГц-слияния).
// МУЗЫКАЛЬНЫЕ РАСШИРЕНИЯ (вне ОТО, включаются ручками): Ringdown (растяжение tau в K раз - чёрные дыры так не звенят), QNM Bell (FM),
//     QNM Filter (SVF), Merger Sub (низкочастотный импульс, по духу гравитационной памяти), Space/Drone, Horizon Drive.
#pragma once
#include <cstring>
#include <atomic>
#include "Instruments.h"

namespace mdaw {

// p[0..15]: 0 Chirp Mass (массовое отношение: 1 = равные массы eta = 1/4, 0 = q = 0.02), 1 Kerr Spin (спин остатка a* 0..0.998), 2 Ringdown (растяжение tau),
//           3 Space/Drone, 4 Merger Sub, 5 Horizon Drive, 6 QNM Filter, 7 QNM Bell, 8 Attack, 9 Decay, 10 Sustain, 11 Release, 12 Output Gain,
//           13 Bank, 14 Preset (хранятся; выбираются из UI), 15 Inspiral Time (0.15..8 с от f_low до ISCO)
// ext (OP_INST_SET b = 16 + id): 0 Anchor (0 Ring / 1 Start), 1 Vel Amt; телеметрия (только чтение): 8..14
enum GsExt { GSX_ANCHOR = 0, GSX_VELAMT, GSX_N, GSX_T_STAGE = 8, GSX_T_PROG, GSX_T_FREQ, GSX_T_HP, GSX_T_HX, GSX_T_SEP, GSX_T_AMP, GSX_T_END };
enum GsStage { GS_INSPIRAL = 0, GS_MERGER = 1, GS_RINGDOWN = 2 };

class GravSynth : public Instrument {
public:
    static constexpr double MSUN_S = 4.925491e-6;   // G M_sun / c^3, секунд
    static inline float smoothstep(float x) { x = clampf(x, 0.f, 1.f); return x * x * (3.f - 2.f * x); }

    /** Фиты Berti-Cardoso-Will: безразмерная частота w = 2 pi f m_f и добротность Q мод Керра. a - спин остатка 0..0.998. */
    struct Fit { float w, q; };
    static inline Fit fit220(float a) { const float o = 1.f - a; return {1.5251f - 1.1568f * std::pow(o, 0.1292f), 0.7000f + 1.4187f * std::pow(o, -0.4990f)}; }
    static inline Fit fit221(float a) { const float o = 1.f - a; return {1.3673f - 1.0260f * std::pow(o, 0.1628f), 0.1000f + 0.5436f * std::pow(o, -0.4731f)}; }
    static inline Fit fit330(float a) { const float o = 1.f - a; return {1.8956f - 1.3043f * std::pow(o, 0.1818f), 0.9000f + 2.3430f * std::pow(o, -0.4810f)}; }
    static inline Fit fit210(float a) { const float o = 1.f - a; return {0.6000f - 0.2339f * std::pow(o, 0.4175f), std::max(0.3f, -0.3000f + 2.3561f * std::pow(o, -0.2277f))}; }

    /** Всё, что определяет сигнал: одна масса + отношение масс + спин остатка. Времена в секундах, частоты в Гц. */
    struct Phys {
        float mTot = 0, mC = 0, mF = 0, eta = 0.25f, a = 0.7f;      // секунды (G M / c^3)
        float fLow = 0, fIsco = 0, fRing = 0;                        // Гц
        float T = 0, delta = 0, fdotIsco = 0;                        // T: от f_low до ISCO, delta: plunge-merger (с), df/dt на ISCO (Гц/с)
        float tauIsco = 0;                                           // PN-время от ISCO до коалесценции (с)
        float tMerge() const { return T + delta; }
    };
    static inline float eRad(float eta) { const float x = 4.f * eta; return 0.0483f * x * x; }
    static inline float etaFromQ(float q) { return q / ((1.f + q) * (1.f + q)); }
    static inline float pnTau(float f, float mC) { return (5.f / 256.f) * std::pow(3.14159265f * f, -8.f / 3.f) * std::pow(mC, -5.f / 3.f); }
    static inline float pnFreq(float tau, float mC) { return (1.f / 3.14159265f) * std::pow(5.f / (256.f * std::max(tau, 1e-9f)), 0.375f) * std::pow(mC, -0.625f); }
    static inline float pnFdot(float f, float mC) { return (96.f / 5.f) * std::pow(3.14159265f, 8.f / 3.f) * std::pow(mC, 5.f / 3.f) * std::pow(f, 11.f / 3.f); }
    /** Сборка по полной массе (секунды), отношению масс и спину остатка; T - длительность инспирала от f_low до ISCO. */
    static inline Phys fromMass(float mTot, float eta, float a, float T) {
        Phys s; s.mTot = mTot; s.eta = eta; s.a = a; s.mC = std::pow(eta, 0.6f) * mTot; s.mF = mTot * (1.f - eRad(eta));
        s.fIsco = 1.f / (3.14159265f * 14.6969385f * mTot); s.fRing = fit220(a).w / (6.2831853f * s.mF);
        s.tauIsco = pnTau(s.fIsco, s.mC); s.T = T; s.delta = 12.f * mTot; s.fdotIsco = pnFdot(s.fIsco, s.mC);
        s.fLow = std::min(pnFreq(T + s.tauIsco, s.mC), 0.8f * s.fIsco);
        return s;
    }
    /** Anchor = Ring: масса подбирается так, чтобы f_220 = f_note точно. */
    static inline Phys fromRing(float fNote, float eta, float a, float T) {
        const float mF = fit220(a).w / (6.2831853f * fNote);
        return fromMass(mF / (1.f - eRad(eta)), eta, a, T);
    }
    /** Anchor = Start: f_gw в начале чирпа = f_note, масса определяется длительностью T (решаем tau(f_low) = T + tau_isco итерациями). */
    static inline Phys fromStart(float fNote, float eta, float a, float T) {
        float mC = std::pow(pnTau(fNote, 1.f) / std::max(T, 1e-4f), 0.6f);
        for (int i = 0; i < 4; i++) { const float mT = mC / std::pow(eta, 0.6f), fi = 1.f / (3.14159265f * 14.6969385f * mT); mC = std::pow(pnTau(fNote, 1.f) / (T + pnTau(fi, mC)), 0.6f); }
        Phys s = fromMass(mC / std::pow(eta, 0.6f), eta, a, T);
        const float cap = SR * 0.4f; if (s.fRing > cap) { const float k = cap / s.fRing; s = fromMass(s.mTot / k, eta, a, T); }   // частота звона выше 19 кГц не синтезируем (алиасинг)
        return s;
    }
    /** Мгновенная частота f_gw(t) (Гц). PN-инспираль -> эрмитов кубический plunge-merger (C1) -> f_ring. */
    static inline float freq(const Phys& s, float t) {
        if (t <= 0.f) return s.fLow;
        if (t < s.T) return pnFreq(s.T + s.tauIsco - t, s.mC);
        if (t >= s.tMerge()) return s.fRing;
        const float u = (t - s.T) / s.delta, u2 = u * u, u3 = u2 * u;
        return (2.f * u3 - 3.f * u2 + 1.f) * s.fIsco + (u3 - 2.f * u2 + u) * s.delta * s.fdotIsco + (-2.f * u3 + 3.f * u2) * s.fRing;   // f'(1) = 0
    }
    /** Относительная амплитуда деформации h ~ f^(2/3), нормирована на 1 в момент слияния. */
    static inline float amp(const Phys& s, float f) { return std::cbrt(std::max(f / s.fRing, 1e-4f) * std::max(f / s.fRing, 1e-4f)); }

    /** Моды звона: 0 = 220, 1 = 221 (обертон), 2 = 330, 3 = 210. */
    struct Qnm { float f[4], tau[4], amp[4]; };
    static inline Qnm qnm(const Phys& s, float ringdown01, float space01) {
        const Fit m[4] = {fit220(s.a), fit221(s.a), fit330(s.a), fit210(s.a)};
        const float K = expMap(ringdown01, 1.f, 300.f) * (1.f + space01 * 30.f), del = std::sqrt(std::max(0.f, 1.f - 4.f * s.eta)), e4 = std::sqrt(4.f * s.eta);
        Qnm q{};
        for (int k = 0; k < 4; k++) { q.f[k] = clampf(m[k].w / (6.2831853f * s.mF), 8.f, SR * 0.45f); q.tau[k] = m[k].q / (3.14159265f * q.f[k]) * K; }
        q.amp[0] = 1.f; q.amp[1] = 0.9f * e4; q.amp[2] = 0.45f * del * (0.6f + 0.4f * s.a); q.amp[3] = 0.30f * del;   // нечётные по m: ~ delta (ноль при равных массах)
        return q;
    }

private:
    /** Мягкий потолок выхода: линейно до 0.9, выше - гладкое (C1) насыщение к 1.0, чтобы голоса + хвосты не давали > 0 dBFS. */
    static inline float softCeil(float x) { const float a = std::fabs(x); if (a <= 0.9f) return x; const float y = std::min(1.f, 0.9f + 0.1f * tanhf_((a - 0.9f) * 10.f)); return x < 0.f ? -y : y; }
    static inline float tanhf_(float x) { x = clampf(x, -4.f, 4.f); return x * (27.f + x * x) / (27.f + 9.f * x * x); }
    /** 4x-оверсэмплер для насыщения: Hermite-вверх, tanh, 32-точечный Hann-sinc вниз. */
    struct Os4 {
        float x[4] = {0, 0, 0, 0}, hist[32] = {}; int hp = 0;
        static const float* taps() {
            static float h[32]; static bool init = false;
            if (!init) {
                double s = 0; for (int i = 0; i < 32; i++) { const double n = i - 15.5, w = 0.5 - 0.5 * std::cos(2.0 * M_PI * (i + 0.5) / 32.0), c = 0.125;
                    h[i] = (float)((std::fabs(n) < 1e-9 ? 2.0 * c : std::sin(2.0 * M_PI * c * n) / (M_PI * n)) * w); s += h[i]; }
                for (int i = 0; i < 32; i++) h[i] = (float)(h[i] / s);
                init = true;
            }
            return h;
        }
        void reset() { for (auto& v : x) v = 0; for (auto& v : hist) v = 0; hp = 0; }
        inline float proc(float in, float drive, float norm) {
            x[0] = x[1]; x[1] = x[2]; x[2] = x[3]; x[3] = in;
            const float* h = taps();
            for (int k = 0; k < 4; k++) {
                const float y = hermite(x[0], x[1], x[2], x[3], (float)k * 0.25f);
                hist[hp] = tanhf_(y * drive) * norm; hp = (hp + 1) & 31;
            }
            float o = 0.f; for (int i = 0; i < 32; i++) o += h[i] * hist[(hp + i) & 31];
            return o;   // h нормирован на сумму 1: единичное усиление по постоянной составляющей
        }
    };
    struct Svf { float ic1 = 0, ic2 = 0, a1 = 0, a2 = 0, a3 = 0, k = 1; void reset() { ic1 = ic2 = 0; }
        void set(float fc, float q) { const float g = std::tan(3.14159265f * clampf(fc, 20.f, SR * 0.45f) / SR); k = 1.f / std::max(0.3f, q); a1 = 1.f / (1.f + g * (g + k)); a2 = g * a1; a3 = g * a2; }
        inline float bp(float x) { const float v3 = x - ic2, v1 = a1 * ic1 + a2 * v3, v2 = ic2 + a2 * ic1 + a3 * v3; ic1 = 2.f * v1 - ic1; ic2 = 2.f * v2 - ic2; return k * v1; } };
    struct V {
        bool on = false, gate = false, ring = false; int note = -1; float vel = 0.f; uint32_t age = 0;
        double t = 0.0, ph[2] = {0, 0}, phR[4][2] = {}, phS = 0.0, phB[2] = {0, 0}, phD[2][2] = {};
        Phys phy; float fn = 100.f; Adsr env; Os4 os[2]; Svf sv[2];
        float lastF = 0.f, lastW = 0.f, lastA = 0.f, lastHp = 0.f, lastHx = 0.f;
        void reset() { t = 0; ring = false; for (auto& a : ph) a = 0; for (auto& r : phR) for (auto& a : r) a = 0; phS = 0; for (auto& a : phB) a = 0; for (auto& r : phD) for (auto& a : r) a = 0;
                       os[0].reset(); os[1].reset(); sv[0].reset(); sv[1].reset(); }
    };
    static constexpr int NV = 6;
    V vs[NV]; uint32_t clock = 0; float ext[GSX_N]; float tele[GSX_T_END] = {};
    Reverb rev; float chL[4096] = {}, chR[4096] = {}; int chW = 0; double lfo = 0.0; long tailLeft = 0;


    void start(V& x, int note, float vel) {
        x.reset(); x.on = true; x.gate = true; x.note = note; x.vel = vel; x.age = ++clock;
        const float eta = etaFromQ(expMap(v(0), 0.02f, 1.f)), a = v(1) * 0.998f, T = expMap(v(15), 0.15f, 8.f);
        x.fn = midiToHz((float)note);
        x.phy = ext[GSX_ANCHOR] > 0.5f ? fromStart(x.fn, eta, a, T) : fromRing(x.fn, eta, a, T);
        x.env.kill(); x.env.on();
    }
public:
    struct ScopeFrame { float phase=0,stage=0,hPlus=0,hCross=0,radius=1,angle=0,flash=0,level=0; };
    ScopeFrame ring[64]; std::atomic<int> wp{0};
    ScopeFrame latestScope() const { return ring[(wp.load(std::memory_order_acquire) - 1) & 63]; }
    GravSynth() {
        type = 13;
        const float d[16] = {0.5f, 0.6f, 0.5f, 0.f, 0.4f, 0.25f, 0.f, 0.15f, 0.f, 0.6f, 1.f, 0.35f, 0.7f, 0.f, 0.f, 0.5f};
        for (int i = 0; i < 16; i++) p[i] = d[i];
        ext[GSX_ANCHOR] = 0.f; ext[GSX_VELAMT] = 0.6f;
        std::memset(chL, 0, sizeof(chL)); std::memset(chR, 0, sizeof(chR));
    }
    void loadPreset(int idx) { extern void gravFillSynthPresetBridge(int, float*); gravFillSynthPresetBridge(idx, p); ext[GSX_ANCHOR] = (idx >= 270 && idx < 370) ? 1.f : 0.f; }
    void setExt(int id, float val) override { if (id == 2) loadPreset((int)std::lround(val)); else if (id >= 0 && id < GSX_N) ext[id] = val; }
    float getExt(int id) const override { if (id >= 0 && id < GSX_N) return ext[id]; return (id >= GSX_T_STAGE && id < GSX_T_END) ? tele[id] : 0.f; }
    void noteOn(int note, float vel) override {
        int k = -1; for (int i = 0; i < NV; i++) if (!vs[i].on) { k = i; break; }
        if (k < 0) { uint32_t o = 0; for (int i = 0; i < NV; i++) { const uint32_t a = clock - vs[i].age; if (a >= o) { o = a; k = i; } } }
        start(vs[k], note, vel);
    }
    void noteOff(int note) override { for (auto& x : vs) if (x.on && x.gate && x.note == note) { x.gate = false; x.env.off(); } }
    void allOff() override { for (auto& x : vs) { x.on = false; x.gate = false; x.env.kill(); } }

    void render(float* l, float* r, int n, double bpm) override {
        (void)bpm;
        bool any = false; for (auto& x : vs) if (x.on) any = true;
        if (!any && tailLeft <= 0) return;
        const float ringV = v(2), space = v(3), msub = v(4), hd = v(5), filt = v(6), bell = v(7);
        const float aT = expMap(v(8), 0.0008f, 2.f), dT = expMap(v(9), 0.02f, 6.f), sus = v(10), rT = expMap(v(11), 0.02f, 8.f);
        const float vol = v(12) * v(12) * 2.f, velAmt = ext[GSX_VELAMT];
        const float det = space * 0.007f, dcs[2] = {1.f + det, 1.f - det};
        Qnm qv[NV]; for (int k = 0; k < NV; k++) if (vs[k].on) { vs[k].env.set(aT, dT, sus, rT); qv[k] = qnm(vs[k].phy, ringV, space); }
        Reverb& rv = rev; rv.room = 0.72f + 0.25f * space; rv.damp = 0.35f; rv.width = 1.f;
        const float wet = space * 0.5f, chMix = space * 0.45f;
        for (int i = 0; i < n; i++) {
            float mixL = 0.f, mixR = 0.f;
            for (int vi = 0; vi < NV; vi++) {
                V& x = vs[vi]; if (!x.on) continue;
                const float t = (float)x.t, tm = x.phy.tMerge();
                const Qnm& q = qv[vi];
                const float tw = std::max(0.6f * x.phy.delta, 0.0004f);
                const float w = smoothstep((t - (tm - tw)) / (2.f * tw));
                const float f = freq(x.phy, t);
                const float aI = amp(x.phy, f) * smoothstep(t / 0.012f);
                const float ts = t - tm, dts = std::max(0.f, ts);
                const float bump = std::exp(-(ts / (tw * 1.5f)) * (ts / (tw * 1.5f)));
                const float drive = 0.4f + hd * 3.6f + hd * 8.f * bump, dn = 1.f / tanhf_(drive * 0.8f + 0.05f);
                const float fcur = f + (q.f[0] - f) * w;
                if (!x.ring && t >= tm - tw) { x.ring = true; for (int m = 0; m < 4; m++) for (int c = 0; c < 2; c++) x.phR[m][c] = x.ph[c]; }
                const float envA = x.env.tick() * (1.f - velAmt + velAmt * x.vel);
                const float rise = ts > -0.003f ? 0.5f - 0.5f * std::cos(3.14159265f * clampf((ts + 0.003f) / 0.006f, 0.f, 1.f)) : 0.f;
                const float subA = msub * 1.2f * rise * std::exp(-dts / 0.14f), fsub = 0.5f * x.fn * (1.f + 0.6f * std::exp(-dts / 0.04f));
                const float padA = space * 0.55f * (1.f - std::exp(-dts / 0.6f)) * w;
                const float bellIdx = 3.f * bell;
                const float dm[4] = {std::exp(-dts / std::max(1e-4f, q.tau[0])), std::exp(-dts / std::max(1e-4f, q.tau[1])), std::exp(-dts / std::max(1e-4f, q.tau[2])), std::exp(-dts / std::max(1e-4f, q.tau[3]))};
                const float bellEnv = std::exp(-dts / std::max(0.02f, q.tau[0] * 0.6f)), bellA = bell * w * bellEnv;
                float out[2];
                for (int c = 0; c < 2; c++) {
                    const float dc = dcs[c];
                    x.ph[c] += (double)f * dc / SR; x.ph[c] -= std::floor(x.ph[c]);
                    const float s0 = std::sin(TWO_PI_F * (float)x.ph[c]);
                    float s = aI * (1.f - w) * s0;
                    if (x.ring) {
                        for (int m = 0; m < 4; m++) {
                            x.phR[m][c] += (double)q.f[m] * dc / SR; x.phR[m][c] -= std::floor(x.phR[m][c]);
                            s += 0.5f * q.amp[m] * w * dm[m] * std::sin(TWO_PI_F * (float)x.phR[m][c]) * (m == 0 ? 2.f : 1.f);
                        }
                        if (bellA > 1e-4f) {
                            x.phB[c] += (double)q.f[0] * 2.76 * dc / SR; x.phB[c] -= std::floor(x.phB[c]);
                            s += bellA * 0.5f * std::sin(TWO_PI_F * (float)x.phR[0][c] + bellIdx * bellEnv * std::sin(TWO_PI_F * (float)x.phB[c]));
                        }
                    }
                    if (subA > 1e-4f) { if (c == 0) x.phS += (double)fsub / SR; x.phS -= std::floor(x.phS); s += subA * std::sin(TWO_PI_F * (float)x.phS); }
                    if (padA > 1e-4f) {
                        const float fd = x.fn * (c ? 1.003f : 0.997f); const float wob = 0.6f * std::sin(TWO_PI_F * (0.17f + 0.04f * c) * t);
                        x.phD[0][c] += (double)fd / SR; x.phD[0][c] -= std::floor(x.phD[0][c]); x.phD[1][c] += (double)fd * 0.5 * (c ? 0.998 : 1.002) / SR; x.phD[1][c] -= std::floor(x.phD[1][c]);
                        s += padA * (0.55f * std::sin(TWO_PI_F * (float)x.phD[0][c] + wob) + 0.45f * std::sin(TWO_PI_F * (float)x.phD[1][c] - wob));
                    }
                    if (filt > 0.002f) {   // QNM Filter: резонансный полосовой SVF, центр следует за мгновенной частотой (x2.. по Spin)
                        if ((i & 7) == 0) x.sv[c].set(fcur * 2.f, 3.f + 14.f * filt);
                        s += filt * 2.4f * x.sv[c].bp(s);
                    }
                    out[c] = x.os[c].proc(s * 0.55f, drive, dn) * envA;
                }
                mixL += out[0]; mixR += out[1];
                x.lastF = f; x.lastW = w; x.lastA = aI * (1.f - w) + w * dm[0];
                x.lastHp = x.lastA * std::cos(TWO_PI_F * (float)x.ph[0]); x.lastHx = x.lastA * std::sin(TWO_PI_F * (float)x.ph[0]);
                x.t += 1.0 / SR;
                if (x.env.st == Adsr::IDLE || (!x.gate && x.env.v < 1e-4f)) x.on = false;
                else if (x.t > tm + 9.0 * std::max(q.tau[0], q.tau[1]) + 0.8 && space < 0.02f) x.on = false;   // QNM затухли, Sub-thump и дроун закончились - голос свободен
            }
            mixL *= vol; mixR *= vol;
            float oL = mixL, oR = mixR;
            if (space > 0.002f) {
                // стерео-хорус (модулированные линии задержки) + реверберация
                lfo += 1.0 / SR; const float d1 = (0.004f + 0.003f * space * (0.5f + 0.5f * std::sin(TWO_PI_F * 0.31f * (float)lfo))) * SR;
                const float d2 = (0.004f + 0.003f * space * (0.5f + 0.5f * std::sin(TWO_PI_F * 0.23f * (float)lfo + 1.7f))) * SR;
                chL[chW] = mixL; chR[chW] = mixR;
                auto tap = [&](const float* b, float dly) { float pos = (float)chW - dly; while (pos < 0.f) pos += 4096.f; const int i0 = (int)pos; const float fr = pos - i0;
                    return b[i0 & 4095] * (1.f - fr) + b[(i0 + 1) & 4095] * fr; };
                const float cl = tap(chL, d1), cr = tap(chR, d2);
                chW = (chW + 1) & 4095;
                oL = mixL * (1.f - 0.4f * chMix) + cr * chMix; oR = mixR * (1.f - 0.4f * chMix) + cl * chMix;
                float wl, wr; rv.proc(oL, oR, wl, wr); oL += wl * wet; oR += wr * wet;
            }
            l[i] += softCeil(oL); r[i] += softCeil(oR);
        }
        // телеметрия новейшего голоса (для UI): стадия, прогресс, частота, h+ / hx, разделение орбиты, амплитуда
        const V* nv = nullptr; for (auto& x : vs) if (x.on && (!nv || x.age > nv->age)) nv = &x;
        ScopeFrame sf{};
        if (nv) {
            const float t = (float)nv->t;
            float stg = t < nv->phy.T ? 1.f : (nv->lastW < 0.999f ? 2.f : 3.f);
            tele[GSX_T_STAGE] = t < nv->phy.T ? (float)GS_INSPIRAL : (nv->lastW < 0.999f ? (float)GS_MERGER : (float)GS_RINGDOWN);
            tele[GSX_T_PROG] = clampf(t / nv->phy.tMerge(), 0.f, 1.f); tele[GSX_T_FREQ] = nv->lastF / nv->phy.fRing; tele[GSX_T_HP] = nv->lastHp; tele[GSX_T_HX] = nv->lastHx;
            float sep = std::pow(std::max(3.14159265f * nv->lastF * nv->phy.mTot, 1e-4f), -2.f / 3.f);
            tele[GSX_T_SEP] = sep; tele[GSX_T_AMP] = nv->lastA;
            sf.phase = (float)nv->ph[0]; sf.stage = stg; sf.hPlus = clampf(nv->lastHp, -1.f, 1.f); sf.hCross = clampf(nv->lastHx, -1.f, 1.f);
            sf.radius = clampf((sep - 2.f) / 14.f, 0.04f, 1.f); sf.angle = TWO_PI_F * (float)nv->ph[0];
            sf.flash = (stg == 2.f) ? 1.f : clampf(1.f - (t - nv->phy.tMerge()) * 4.f, 0.f, 1.f) * (stg == 3.f ? 1.f : 0.f);
            sf.level = clampf(nv->lastA, 0.f, 1.f);
        }
        int wi = wp.load(std::memory_order_relaxed) & 63; ring[wi] = sf; wp.store(wi + 1, std::memory_order_release);
        if (any) tailLeft = (long)(space * 4.f * SR); else tailLeft -= n;
        if (!any && tailLeft <= 0) { rv.reset(); std::memset(chL, 0, sizeof(chL)); std::memset(chR, 0, sizeof(chR)); }
    }
};

}  // namespace mdaw
