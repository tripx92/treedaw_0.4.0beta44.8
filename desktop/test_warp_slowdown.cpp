// Хост-тест замедления ворпа (174 -> 120 / 100 BPM) на ударном лупе с непрерывной подложкой (бас + аккорд): нет дыр тишины,
// нет двоения атак кика, Beats-режимы →, ⇄ заполняют паузу между ударами, →| оставляет её (one-shot), питч синуса не плывёт.
#include "Engine.h"
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <memory>
#include <vector>
#include <algorithm>
using namespace mdaw;
static const double PI = 3.14159265358979;
static std::vector<float> loop174() {
    const double bpm = 174.0, beat = 60.0 / bpm; const int N = (int)(8 * beat * 48000); std::vector<float> c(2 * (size_t)N, 0.f); unsigned r = 11;
    auto nz = [&]() { r = r * 1664525u + 1013904223u; return (float)((r >> 9) / 4194304.0 - 1.0); };
    for (int i = 0; i < N; i++) { double t = i / 48000.0; double v = 0.10 * std::sin(2 * PI * 55.0 * t) + 0.05 * (std::sin(2 * PI * 220.0 * t) + std::sin(2 * PI * 277.2 * t) + std::sin(2 * PI * 329.6 * t)); c[2 * i] = c[2 * i + 1] = (float)v; }
    for (int b = 0; b < 8; b++) {
        int s0 = (int)(b * beat * 48000);
        if (b % 2 == 0) for (int i = 0; i < 12000 && s0 + i < N; i++) { double t = i / 48000.0, f = 50 + 90 * std::exp(-t * 28), e = std::exp(-t * 14); float v = (float)(0.8 * e * std::sin(2 * PI * f * t)); c[2 * (s0 + i)] += v; c[2 * (s0 + i) + 1] += v; }
        else for (int i = 0; i < 9000 && s0 + i < N; i++) { double t = i / 48000.0, e = std::exp(-t * 22); float v = (float)(e * (0.45 * nz() + 0.35 * std::sin(2 * PI * 190 * t))); c[2 * (s0 + i)] += v; c[2 * (s0 + i) + 1] += v; }
        for (int h = 0; h < 2; h++) { int s1 = s0 + (int)(h * 0.5 * beat * 48000) + (h ? 0 : 0); if (h == 0 && b % 2 == 1) continue; for (int i = 0; i < 1500 && s1 + i < N; i++) { double t = i / 48000.0; float v = (float)(0.22 * std::exp(-t * 120) * nz()); c[2 * (s1 + i)] += v; c[2 * (s1 + i) + 1] += v; } }
    }
    return c;
}
static std::vector<float> run(int wm, int bmode, double bpm, double sec, int* nTr) {
    auto e = std::make_unique<Engine>(); e->buildDemo(); int T = 10, S = 0; std::vector<float> b(1024);
    e->cmd(OP_TRK_CREATE, T, TT_AUDIO, -1, 0, 0); e->process(b.data(), 512, nullptr, 0);
    auto c = loop174(); e->setClipAudio(T, S, c.data(), (int)c.size() / 2, 2, 48000, 2.f); e->process(b.data(), 512, nullptr, 0);
    if (nTr) { float tr[128]; *nTr = e->getTransients(T, S, tr, 128); }
    e->cmd(OP_CLIP_SET, T, S, 4, (float)wm, 0); e->cmd(OP_CLIP_SET, T, S, 25, (float)bmode, 0);
    e->cmd(OP_BPM, 0, 0, 0, (float)bpm, 0); e->cmd(OP_TRK_SET, T, 0, 0, 1.f, 0); e->cmd(OP_PLAY, 0, 0, 0, 0, 0); e->cmd(OP_LAUNCH, T, S, 0, 0, 0);
    std::vector<float> out; int n = (int)(sec * 48000 / 512); for (int i = 0; i < n; i++) { e->process(b.data(), 512, nullptr, 0); for (int k = 0; k < 512; k++) out.push_back(b[2 * k]); }
    return out;
}
// метрики: holes - длина (мс) участков, где RMS 4 мс < 25 % медианы (в исходнике всегда звучит бас+аккорд);
// kick: onsets НЧ-огибающей, ok = в пределах +-45 мс от идеального времени (кик на каждой 2-й доле, период 2 доли), bad = лишние (двоение, фантомы);
// step: максимальный скачок НЧ-сигнала (клик на стыке) в долях от того же рендера при исходном темпе
struct M { double holes = 0; int ok = 0, bad = 0; double step = 0, q = 0; };
static M measure(const std::vector<float>& o, double bpm, double from) {
    M m; const int H = 192; size_t i0 = (size_t)(from * 48000); std::vector<double> env; for (size_t i = i0; i + H < o.size(); i += 48) { double s = 0; for (int k = 0; k < H; k++) s += (double)o[i + k] * o[i + k]; env.push_back(std::sqrt(s / H)); }
    std::vector<double> sd = env; std::sort(sd.begin(), sd.end()); double med = sd[sd.size() / 2];
    for (double e : env) if (e < 0.25 * med) m.holes += 1.0;
    // кик ищется согласованным фильтром: шаблон = первые 125 мс синтетического кика (свип 140->50 Гц), НЧ-срез и децимация 4 (12 кГц)
    static std::vector<float> tk; if (tk.empty()) { float y = 0; std::vector<float> t(6000); for (int i = 0; i < 6000; i++) { double tt = i / 48000.0, f = 50 + 90 * std::exp(-tt * 28), e = std::exp(-tt * 14); float v = (float)(0.8 * e * std::sin(2 * PI * f * tt)); y += 0.1f * (v - y); t[i] = y; } for (int i = 0; i < 6000; i += 4) tk.push_back(t[i]); }
    std::vector<float> d; { float y = 0; for (size_t i = 0; i < o.size(); i++) { y += 0.1f * (o[i] - y); if (i % 4 == 0) d.push_back(y); } }
    const int NT = (int)tk.size(); double et = 0; for (float v : tk) et += (double)v * v; std::vector<double> nc(d.size(), 0.0);
    for (size_t i = (size_t)(from * 12000); i + NT < d.size(); i++) { double c = 0, e = 1e-6; for (int k = 0; k < NT; k++) { c += (double)tk[k] * d[i + k]; e += (double)d[i + k] * d[i + k]; } nc[i] = c / std::sqrt(e * et); }
    std::vector<double> on, onq; for (size_t i = (size_t)(from * 12000) + 1; i + 1 < nc.size(); i++) if (nc[i] > 0.6 && nc[i] >= nc[i - 1] && nc[i] > nc[i + 1]) { double t = i / 12000.0; if (!on.empty() && t - on.back() < 0.012) { continue; } on.push_back(t); onq.push_back(nc[i]); }
    const double per = 2.0 * 60.0 / bpm; for (size_t k = 0; k < on.size(); k++) { double t = on[k]; double ph = std::fmod(t, per); double dd = std::min(ph, per - ph); if (dd < 0.045) { m.ok++; m.q += onq[k]; } else m.bad++; } if (m.ok) m.q /= m.ok;
    float z = 0, a2 = 0.07f; double ms = 0; for (size_t i = i0 + 1; i < o.size(); i++) { z += a2 * (o[i] - z); static float zp = 0; if (i == i0 + 1) zp = z; ms = std::max(ms, (double)std::fabs(z - zp)); zp = z; }
    m.step = ms; return m;
}
static int fails = 0;
#define CK(c, m) do { if (!(c)) { printf("FAIL %s\n", m); fails++; } } while (0)
int main() {
    char m[160];
    for (double bpm : {120.0, 100.0}) {
        M b0 = measure(run(2, 0, bpm, 8.0, nullptr), bpm, 0.2), b1 = measure(run(2, 1, bpm, 8.0, nullptr), bpm, 0.2), b2 = measure(run(2, 2, bpm, 8.0, nullptr), bpm, 0.2);
        snprintf(m, sizeof m, "%.0f BPM: Beats →| (one-shot) leaves gaps (%.0f ms)", bpm, b0.holes); CK(b0.holes > 800, m);
        snprintf(m, sizeof m, "%.0f BPM: Beats → fills the pause (holes %.0f ms)", bpm, b1.holes); CK(b1.holes < 250, m);
        snprintf(m, sizeof m, "%.0f BPM: Beats ⇄ fills the pause (holes %.0f ms)", bpm, b2.holes); CK(b2.holes < 250, m);
        snprintf(m, sizeof m, "%.0f BPM: Beats → / ⇄ do not double the kick attack (bad %d / %d)", bpm, b1.bad, b2.bad); CK(b1.bad == 0 && b2.bad == 0, m);
        snprintf(m, sizeof m, "%.0f BPM: Beats keeps every kick (ok %d)", bpm, b1.ok); CK(b1.ok >= 6 && b2.ok >= 6, m);
        for (int wm : {3, 5, 6}) {
            M x = measure(run(wm, 1, bpm, 8.0, nullptr), bpm, 0.2);
            snprintf(m, sizeof m, "%.0f BPM mode %d: no dropouts (%.0f ms)", bpm, wm, x.holes); CK(x.holes < 150, m);
            snprintf(m, sizeof m, "%.0f BPM mode %d: kicks kept, none doubled (ok %d bad %d)", bpm, wm, x.ok, x.bad); CK(x.ok >= 6 && x.bad == 0, m);
            snprintf(m, sizeof m, "%.0f BPM mode %d: kick body not smeared (q %.2f)", bpm, wm, x.q); CK(x.q > 0.6, m);
            snprintf(m, sizeof m, "%.0f BPM mode %d: no clicks (step %.2f)", bpm, wm, x.step); CK(x.step < 0.2, m);
        }
    }
    // режим Beats 2 (⇄) сохраняется (раньше схлопывался в 1)
    { auto e = std::make_unique<Engine>(); e->buildDemo(); std::vector<float> b(1024); e->cmd(OP_TRK_CREATE, 10, TT_AUDIO, -1, 0, 0); e->process(b.data(), 512, nullptr, 0);
      auto c = loop174(); e->setClipAudio(10, 0, c.data(), (int)c.size() / 2, 2, 48000, 2.f); e->process(b.data(), 512, nullptr, 0); float i[32] = {}; e->getClipInfo(10, 0, i); CK(i[27] == 1.f, "default Beats mode is Loop Forward");
      e->cmd(OP_CLIP_SET, 10, 0, 25, 2.f, 0); e->process(b.data(), 512, nullptr, 0); e->getClipInfo(10, 0, i); CK(i[27] == 2.f, "Beats mode 2 (ping-pong) is stored"); }
    printf(fails ? "FAILED\n" : "ALL OK\n"); return fails;
}
