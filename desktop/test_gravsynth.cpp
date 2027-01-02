// GravSynth (type 13): физика чирпа (C1 на слиянии), частоты QNM, амплитуда ~ f^(2/3), Sub-thump, Space/Drone, границы уровня, интеграция в движок.
#include "Engine.h"
#include <cmath>
#include <cstdio>
#include <memory>
#include <vector>
using namespace mdaw;
static int fails = 0;
#define CK(c, m) do { if (!(c)) { printf("FAIL %s\n", m); fails++; } } while (0)

static void setP(GravSynth& g, float mc, float spin, float ring, float space, float sub, float drive, float filt, float bell) {
    g.p[0] = mc; g.p[1] = spin; g.p[2] = ring; g.p[3] = space; g.p[4] = sub; g.p[5] = drive; g.p[6] = filt; g.p[7] = bell;
}
static void render(GravSynth& g, std::vector<float>& L, std::vector<float>& R, int frames, int offAt = -1, int note = -1) {
    L.assign(frames, 0.f); R.assign(frames, 0.f);
    for (int pos = 0; pos < frames; pos += 256) {
        const int n = std::min(256, frames - pos);
        if (offAt >= pos && offAt < pos + n && note >= 0) g.noteOff(note);
        g.render(L.data() + pos, R.data() + pos, n, 120.0);
    }
}
static float zc(const std::vector<float>& s, int a, int b) { int c = 0; for (int i = a + 1; i < b; i++) if (s[i - 1] <= 0 && s[i] > 0) c++; return c * (float)SR / (float)(b - a); }
static float rms(const std::vector<float>& s, int a, int b) { double q = 0; for (int i = a; i < b; i++) q += (double)s[i] * s[i]; return (float)std::sqrt(q / std::max(1, b - a)); }
static float peak(const std::vector<float>& s) { float m = 0; for (float x : s) m = std::max(m, std::fabs(x)); return m; }
static bool finite(const std::vector<float>& s) { for (float x : s) if (!std::isfinite(x)) return false; return true; }
static float binMag(const std::vector<float>& s, int a, int n, float f) { double re = 0, im = 0; for (int i = 0; i < n; i++) { double w = 0.5 - 0.5 * std::cos(2 * M_PI * i / n), ph = 2 * M_PI * f * (a + i) / SR; re += w * s[a + i] * std::cos(ph); im += w * s[a + i] * std::sin(ph); } return (float)std::sqrt(re * re + im * im) / n; }

static GravSynth::Phys physOf(float mc01, float spin01, float T, float noteHz, int anchor = 0) {
    const float eta = GravSynth::etaFromQ(expMap(mc01, 0.02f, 1.f)), a = spin01 * 0.998f;
    return anchor ? GravSynth::fromStart(noteHz, eta, a, T) : GravSynth::fromRing(noteHz, eta, a, T);
}

int main() {
    using G = GravSynth;
    // 1) Проверка на реальном событии GW150914: m1 = 36, m2 = 29 M_sun, остаток a* = 0.67 (LIGO: f_ring ~ 250 Гц, f_ISCO ~ 68 Гц, 35 Гц -> слияние ~ 0.2 с, E_rad ~ 3 M_sun)
    { const float m1 = 36.f, m2 = 29.f, mt = (m1 + m2) * (float)G::MSUN_S, eta = m1 * m2 / ((m1 + m2) * (m1 + m2));
      G::Phys s = G::fromMass(mt, eta, 0.67f, 0.2f); const float tau35 = G::pnTau(35.f, s.mC);
      printf("GW150914: eta %.4f Mc %.1f Msun, f_isco %.1f Hz, f_ring %.1f Hz, tau(35 Hz) %.3f s, Erad %.2f Msun\n", eta, s.mC / (float)G::MSUN_S, s.fIsco, s.fRing, tau35, (s.mTot - s.mF) / (float)G::MSUN_S);
      CK(std::fabs(s.mC / (float)G::MSUN_S - 28.1f) < 1.0f, "chirp mass of GW150914 = eta^(3/5) M (~28 Msun)");
      CK(std::fabs(s.fIsco - 67.6f) < 1.5f, "f_ISCO = 1/(pi 6^1.5 m) ~ 68 Hz"); CK(s.fRing > 215.f && s.fRing < 290.f, "QNM f_220 ~ 250 Hz (Kerr fit, a* = 0.67)");
      CK(tau35 > 0.12f && tau35 < 0.30f, "35 Hz -> coalescence ~ 0.2 s (quadrupole formula)"); CK(std::fabs((s.mTot - s.mF) / (float)G::MSUN_S - 3.0f) < 0.5f, "radiated energy ~ 3 Msun"); }
    // 2) закон Эйнштейна на инспирале: f ~ tau^(-3/8), df/dt = (96/5) pi^(8/3) m_c^(5/3) f^(11/3), ISCO-тождество
    { G::Phys s = physOf(0.8f, 0.5f, 2.0f, 220.f); const float t1 = 0.2f * s.T, t2 = 0.6f * s.T, f1 = G::freq(s, t1), f2 = G::freq(s, t2);
      const float tau1 = s.T + s.tauIsco - t1, tau2 = s.T + s.tauIsco - t2, pr = std::pow(tau1 / tau2, -0.375f);
      printf("f(0.2T) %.2f, f(0.6T) %.2f Hz, ratio %.4f vs (tau1/tau2)^-3/8 %.4f\n", f1, f2, f2 / f1, 1.f / pr * 1.f);
      CK(std::fabs(f2 / f1 - 1.f / pr) < 2e-3f, "f ~ tau^(-3/8)");
      const float dt = 1e-3f, num = (G::freq(s, t2 + dt) - G::freq(s, t2 - dt)) / (2 * dt), th = G::pnFdot(f2, s.mC); printf("df/dt numeric %.3f theory %.3f Hz/s\n", num, th); CK(std::fabs(num / th - 1.f) < 0.01f, "df/dt = (96/5) pi^(8/3) mc^(5/3) f^(11/3)");
      CK(std::fabs(3.14159265f * 14.6969385f * s.mTot * s.fIsco - 1.f) < 1e-4f, "f_ISCO identity"); CK(std::fabs(s.mC - std::pow(s.eta, 0.6f) * s.mTot) < 1e-9f, "m_c = eta^(3/5) m_tot");
      CK(std::fabs(G::freq(s, 0.f) - s.fLow) < 1e-3f && s.fLow < s.fIsco, "chirp starts below ISCO");
      // стык: значение и наклон (PN -> plunge), монотонность, df/dt = 0 при слиянии
      const float e = 1e-5f, fa = G::freq(s, s.T - e), fb = G::freq(s, s.T + e); CK(std::fabs(fa - fb) < 0.05f, "f continuous at ISCO");
      const float s1 = (G::freq(s, s.T + 2e-5f) - G::freq(s, s.T)) / 2e-5f, s2 = (G::freq(s, s.T + 1e-5f) - G::freq(s, s.T)) / 1e-5f, sl = 2.f * s2 - s1;   // экстраполяция Ричардсона к нулевому шагу
      printf("slope at ISCO %.1f vs PN %.1f Hz/s\n", sl, s.fdotIsco); CK(std::fabs(sl / s.fdotIsco - 1.f) < 0.1f, "slope continuous at ISCO (C1)");
      bool mono = true; float pv = 0; for (int i = 0; i <= 4000; i++) { float f = G::freq(s, s.tMerge() * i / 4000.f); if (f < pv - 1e-3f) mono = false; pv = f; } CK(mono, "chirp monotonic through merger");
      const float sm = (G::freq(s, s.tMerge()) - G::freq(s, s.tMerge() - 1e-5f)) / 1e-5f, mid = (G::freq(s, s.T + 0.5f * s.delta + 1e-5f) - G::freq(s, s.T + 0.5f * s.delta)) / 1e-5f;
      CK(std::fabs(G::freq(s, s.tMerge()) - s.fRing) < 1e-2f && std::fabs(sm) < 0.15f * std::fabs(mid), "merger: f = f_ring, df/dt -> 0 (C1 into ringdown)"); }
    // 3) масштабная инвариантность ОТО: f ~ 1/m, t ~ m (удвоение ноты = половина времени)
    { G::Phys a = physOf(0.7f, 0.6f, 1.0f, 110.f), b = physOf(0.7f, 0.6f, 0.5f, 220.f); bool ok = std::fabs(b.mTot * 2.f / a.mTot - 1.f) < 1e-4f;
      for (int i = 0; i <= 10; i++) { const float t = a.tMerge() * i / 10.f; ok = ok && std::fabs(G::freq(b, t * 0.5f) / (2.f * G::freq(a, t)) - 1.f) < 2e-3f; }
      CK(ok, "scale covariance: (m, t, 1/f) scale together"); }
    // 4) QNM Керра: ноты, фиты против точных значений Шварцшильда, нечётные моды ~ delta
    { const G::Fit f0 = G::fit220(0.f), g0 = G::fit221(0.f); printf("a=0: w220 %.4f Q %.3f (exact 0.3737, 2.10); w221 %.4f Q %.3f (exact 0.3467, 0.633)\n", f0.w, f0.q, g0.w, g0.q);
      CK(std::fabs(f0.w / 0.37367f - 1.f) < 0.03f && std::fabs(f0.q / 2.10f - 1.f) < 0.03f, "Kerr fit l=2,m=2,n=0 vs Schwarzschild"); CK(std::fabs(g0.w / 0.34671f - 1.f) < 0.03f && std::fabs(g0.q / 0.633f - 1.f) < 0.04f, "Kerr fit l=2,m=2,n=1 vs Schwarzschild");
      CK(G::fit330(0.f).w > G::fit220(0.f).w && G::fit210(0.f).w < G::fit220(0.f).w * 1.05f, "mode hierarchy (3,3) above (2,2)");
      CK(G::fit220(0.99f).q > G::fit220(0.5f).q * 2.f && G::fit220(0.99f).w > G::fit220(0.f).w * 1.7f, "near-extremal Kerr rings higher and longer");
      G::Phys eq = physOf(1.f, 0.6f, 1.f, 220.f), un = physOf(0.4f, 0.6f, 1.f, 220.f); auto qe = G::qnm(eq, 0.f, 0.f), qu = G::qnm(un, 0.f, 0.f);
      printf("equal mass: f220 %.2f tau %.4f (Q/(pi f) = %.4f), odd-m amps %.3f %.3f; unequal %.3f %.3f\n", qe.f[0], qe.tau[0], G::fit220(eq.a).q / (3.14159265f * qe.f[0]), qe.amp[2], qe.amp[3], qu.amp[2], qu.amp[3]);
      CK(std::fabs(qe.f[0] / 220.f - 1.f) < 1e-3f, "Anchor=Ring: f_220 is exactly the note"); CK(std::fabs(qe.tau[0] * 3.14159265f * qe.f[0] / G::fit220(eq.a).q - 1.f) < 1e-3f, "tau = Q / (pi f)");
      CK(qe.amp[2] < 1e-6f && qe.amp[3] < 1e-6f && qu.amp[2] > 0.05f && qu.amp[3] > 0.03f, "odd-m modes vanish for equal masses, ~delta otherwise");
      auto sl = G::qnm(un, 1.f, 0.f), s1 = G::qnm(un, 0.f, 0.f), sp = G::qnm(un, 0.f, 1.f); CK(sl.tau[0] > s1.tau[0] * 200.f, "Ringdown stretch (musical extension)"); CK(sp.tau[0] > s1.tau[0] * 20.f, "Space stretches tails");
      G::Phys lo = physOf(1.f, 0.5f, 1.f, 220.f), hi = physOf(0.f, 0.5f, 1.f, 220.f); CK(lo.fLow < hi.fLow, "heavier chirp mass (equal masses) starts lower for the same duration"); }
    // 5) Anchor = Start: f_gw в начале чирпа равна ноте; масса следует из длительности (нейтронно-звёздный режим, кГц-слияние)
    { G::Phys s = physOf(1.f, 0.3f, 1.0f, 110.f, 1); printf("Anchor=Start: f_low %.1f Hz, m_tot %.2f Msun, f_isco %.0f Hz, f_ring %.0f Hz\n", s.fLow, s.mTot / (float)G::MSUN_S, s.fIsco, s.fRing);
      CK(std::fabs(s.fLow - 110.f) < 2.f, "Anchor=Start: chirp begins on the note"); CK(s.fRing > s.fIsco && s.fRing <= SR * 0.4f + 1.f, "ring above ISCO and below Nyquist guard"); }
    // 6) рендер: частота инспирала = физическая f(t), ringdown на ноте, рост амплитуды ~ f^(2/3), нет щелчка на слиянии
    { GravSynth g; setP(g, 0.5f, 0.5f, 1.f, 0.f, 0.f, 0.f, 0.f, 0.f); g.p[8] = 0.f; g.p[10] = 1.f; g.p[12] = 0.7f; g.p[15] = 0.5f;
      const G::Phys s = physOf(0.5f, 0.5f, expMap(0.5f, 0.15f, 8.f), midiToHz(57.f)); const int N = (int)((s.tMerge() + 0.8f) * SR);
      std::vector<float> L, R; g.noteOn(57, 1.f); render(g, L, R, N); CK(finite(L) && finite(R), "finite");
      const int a0 = (int)(0.5f * s.T * SR), a1 = a0 + (int)(0.15f * SR); const float fMeas = zc(L, a0, a1);
      double fm = 0; for (int i = a0; i < a1; i++) fm += G::freq(s, (float)i / SR); fm /= (a1 - a0);
      printf("inspiral window: measured %.1f Hz, physical mean %.1f Hz (f_low %.1f, ISCO %.1f, ring %.1f)\n", fMeas, fm, s.fLow, s.fIsco, s.fRing); CK(std::fabs(fMeas / (float)fm - 1.f) < 0.15f, "audio frequency follows f(tau)");
      const int im = (int)(s.tMerge() * SR); const float fRing = zc(L, im + (int)(0.003f * SR), im + (int)(0.1f * SR)); printf("ring %.1f Hz (note %.1f)\n", fRing, midiToHz(57.f));
      CK(std::fabs(fRing / midiToHz(57.f) - 1.f) < 0.12f, "Ringdown sounds at the note (Anchor=Ring)");
      const float w1 = 0.30f * s.T, w2 = 0.85f * s.T; const int b1 = (int)(w1 * SR), b2 = (int)(w2 * SR); const int win = (int)(0.05f * SR);
      const float r1 = rms(L, b1, b1 + win), r2 = rms(L, b2, b2 + win), fa = G::freq(s, w1 + 0.025f), fb = G::freq(s, w2 + 0.025f), th = std::pow(fb / fa, 2.f / 3.f);
      printf("rms ratio %.3f vs f^(2/3) ratio %.3f\n", r2 / r1, th); CK(std::fabs(r2 / r1 / th - 1.f) < 0.3f, "strain amplitude follows f^(2/3)");
      float d2max = 0; for (int i = im - (int)(0.003f * SR); i < im + (int)(0.003f * SR); i++) d2max = std::max(d2max, std::fabs(L[i + 1] - 2 * L[i] + L[i - 1]));
      printf("merger max |d2| %.5f\n", d2max); CK(d2max < 0.05f, "no click at merger (C1 join)"); }
    // 7) Chirp Mass/Kerr Spin меняют чирп и тон звона
    { G::Phys a = physOf(1.f, 0.f, 1.f, 220.f), b = physOf(1.f, 1.f, 1.f, 220.f); CK(b.mTot > a.mTot * 2.f, "higher spin raises w*m: the same ring pitch needs a larger mass"); }
    // 5) Merger Sub: энергия на f_p/2 после слияния
    { float m[2];
      for (int k = 0; k < 2; k++) { GravSynth g; setP(g, 0.7f, 0.2f, 0.f, 0.f, k ? 1.f : 0.f, 0.f, 0.f, 0.f); const float fp = midiToHz(45.f); const float tm = physOf(0.7f, 0.2f, expMap(0.5f, 0.15f, 8.f), fp).tMerge();
        std::vector<float> L, R; g.noteOn(45, 1.f); render(g, L, R, SR * 2); const int a = (int)((tm + 0.03f) * SR); m[k] = binMag(L, a, 8192, fp * 0.5f * 1.1f) + binMag(L, a, 8192, fp * 0.5f); }
      printf("sub energy %.5f -> %.5f\n", m[0], m[1]); CK(m[1] > m[0] * 3.f && m[1] > 0.002f, "Merger Sub adds a sub-harmonic thump"); }
    // 6) Space/Drone: стерео-декорреляция, дроун держится при Sustain, хвост; без Space - тишина после Release
    { float corr[2], tailRms[2], droneRms[2];
      for (int k = 0; k < 2; k++) { GravSynth g; setP(g, 0.7f, 0.5f, 0.4f, k ? 1.f : 0.f, 0.f, 0.1f, 0.f, 0.f); g.p[11] = 0.1f;
        std::vector<float> L, R; g.noteOn(48, 1.f); const int off = SR * 4; render(g, L, R, SR * 7, off, 48);
        double lr = 0, ll = 0, rr = 0; for (int i = (int)(SR * 0.7); i < (int)(SR * 1.4); i++) { lr += (double)L[i] * R[i]; ll += (double)L[i] * L[i]; rr += (double)R[i] * R[i]; }
        corr[k] = (float)(lr / std::sqrt(ll * rr + 1e-12)); droneRms[k] = rms(L, SR * 3, SR * 4); tailRms[k] = rms(L, off + SR / 2, off + SR); CK(finite(L) && finite(R), "space finite"); }
      printf("L/R corr %.3f -> %.3f, sustained rms %.4f -> %.4f, tail %.6f -> %.6f\n", corr[0], corr[1], droneRms[0], droneRms[1], tailRms[0], tailRms[1]);
      CK(corr[0] > 0.98f, "no Space: mono-compatible"); CK(corr[1] < 0.95f, "Space decorrelates L/R"); CK(droneRms[1] > 0.02f && droneRms[1] > droneRms[0] * 3.f, "Space/Drone sustains a pad after the merger");
      CK(tailRms[0] < 1e-4f && tailRms[1] > 1e-4f, "reverb tail only with Space"); }
    // 7) границы уровня и конечность на экстремальных параметрах (случайный перебор), полифония, allOff
    { uint32_t s = 12345; auto rnd = [&]() { s ^= s << 13; s ^= s >> 17; s ^= s << 5; return (float)(s >> 8) / 16777216.f; };
      float worst = 0; bool ok = true;
      for (int it = 0; it < 60; it++) { GravSynth g; for (int i = 0; i < 16; i++) g.p[i] = (it & 1) ? (rnd() > 0.5f ? 1.f : 0.f) : rnd(); g.p[12] = std::min(g.p[12], 0.75f);
        std::vector<float> L, R; const int note = 24 + (int)(rnd() * 80); g.noteOn(note, 0.3f + 0.7f * rnd()); g.noteOn(note + 7, 1.f); g.noteOn(note + 12, 1.f);
        render(g, L, R, SR * 2 + 777, SR, note); ok = ok && finite(L) && finite(R); worst = std::max({worst, peak(L), peak(R)}); }
      printf("random params: finite=%d worst peak %.3f\n", (int)ok, worst); CK(ok, "no NaN/Inf over random parameter sets"); CK(worst <= 1.0001f, "output never exceeds 0 dBFS over random parameter sets");
      GravSynth g; std::vector<float> L, R; for (int i = 0; i < 12; i++) g.noteOn(40 + i, 1.f); render(g, L, R, 4800); CK(finite(L) && rms(L, 2000, 4800) > 0.001f, "polyphony steals voices without glitches");
      g.allOff(); render(g, L, R, 9600); CK(rms(L, 4800, 9600) < 1e-4f, "allOff silences"); }
    // 8) детерминизм
    { std::vector<float> a, b, r; for (int k = 0; k < 2; k++) { GravSynth g; setP(g, 0.6f, 0.7f, 0.6f, 0.4f, 0.5f, 0.5f, 0.3f, 0.4f); g.noteOn(50, 0.9f); render(g, k ? b : a, r, SR); }
      bool same = true; for (size_t i = 0; i < a.size(); i++) if (a[i] != b[i]) same = false; CK(same, "deterministic render"); }
    // 9) интеграция: тип 13 в движке, параметры через OP_INST_SET, телеметрия
    { CK(INST_COUNT == 14, "INST_COUNT"); std::unique_ptr<Instrument> in(makeInstrument(13)); CK(in && in->type == 13, "makeInstrument(13)");
      auto ep = std::make_unique<Engine>(); Engine& e = *ep; std::vector<float> o(1024);
      e.cmd(OP_TRK_CREATE, 0, TT_INST, -1, 0, 0); e.process(o.data(), 512, nullptr, 0); e.setInstrument(0, 13); e.process(o.data(), 512, nullptr, 0);
      e.cmd(OP_INST_SET, 0, 0, 0, 0.9f, 0); e.cmd(OP_NOTE_ON, 0, 48, 110, 0, 0); float pk = 0; for (int i = 0; i < 40; i++) { e.process(o.data(), 512, nullptr, 0); for (float x : o) pk = std::max(pk, std::fabs(x)); }
      printf("engine peak %.3f\n", pk); CK(pk > 0.02f && pk <= 1.5f && std::isfinite(pk), "GravSynth audible through the engine"); }
    // 10) телеметрия: стадии INSPIRAL -> MERGER -> RINGDOWN
    { GravSynth g; setP(g, 0.5f, 0.5f, 0.5f, 0.f, 0.f, 0.f, 0.f, 0.f); std::vector<float> L, R; g.noteOn(57, 1.f); const float tm = physOf(0.5f, 0.5f, expMap(0.5f, 0.15f, 8.f), midiToHz(57.f)).tMerge();
      render(g, L, R, (int)(0.3f * tm * SR)); const float s1 = g.getExt(GSX_T_STAGE), f1 = g.getExt(GSX_T_FREQ);
      render(g, L, R, (int)(0.7f * tm * SR) + (int)(0.5f * SR)); const float s3 = g.getExt(GSX_T_STAGE);
      printf("stages %.0f -> %.0f, f/fp early %.2f\n", s1, s3, f1); CK(s1 == (float)GS_INSPIRAL && s3 == (float)GS_RINGDOWN && f1 < 0.7f && g.getExt(GSX_T_SEP) > 1.f, "telemetry reports stage and frequency"); }
    printf(fails ? "FAILED %d\n" : "ALL OK\n", fails); return fails ? 1 : 0;
}
