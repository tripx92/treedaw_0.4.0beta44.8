// Arrangement.cpp - линейный таймлайн: воспроизведение размещённых клипов, автоматизация, приём данных от UI.
#include "Engine.h"
#include "Stems.h"
#include "Slicer.h"

namespace mdaw {

bool Engine::consolidateMidi(int t, int dstSlot, float s0, float s1) {
    if (t < 0 || t >= MAX_TRACKS || dstSlot < 0 || dstSlot >= MAX_SCENES || !arr || s1 - s0 <= 0.05f) return false;
    std::vector<float> out;
    for (int i = 0; i < arr->nPlace; i++) {
        const ArrPlace& P = arr->pl[i];
        if (P.track != t || P.start >= s1 - 1e-3f || P.start + P.len <= s0 + 1e-3f) continue;
        if (P.scene < 0 || P.scene >= MAX_SCENES || clips[t][P.scene].type != 2 || !clips[t][P.scene].notes) continue;
        const NoteList* nl = clips[t][P.scene].notes;
        const int cnt = std::min((int)MAX_NOTES, nl->count.load(std::memory_order_acquire));
        for (int k = 0; k < cnt && (int)out.size() < MAX_NOTES * 9; k++) {
            const NoteEv& e = nl->n[k];
            const float ns = P.start + e.start - P.off;
            const float ne = ns + e.len;
            if (ne <= s0 + 1e-3f || ns >= s1 - 1e-3f) continue;
            const float cs = std::max(s0, ns) - s0;
            const float ce = std::min(s1, ne) - s0;
            if (ce - cs <= 0.01f) continue;
            out.push_back(cs); out.push_back(ce - cs); out.push_back((float)e.pitch); out.push_back((float)e.vel);
            out.push_back((float)e.prob); out.push_back((float)e.velRange); out.push_back((float)e.bend);
            out.push_back((float)e.slide); out.push_back((float)e.press);
        }
    }
    return setClipNotes(t, dstSlot, out.data(), (int)out.size() / 9, s1 - s0, 9);
}

bool Engine::splitStems(int t, int s, const int* dst) {
    if (t < 0 || t >= MAX_TRACKS || s < 0 || s >= MAX_SCENES || clips[t][s].type != 1 || !clips[t][s].sample) return false;
    SampleData* sd = clips[t][s].sample;
    sd->refs.fetch_add(1);
    int n = std::min(sd->frames, SR * 120); float bars = clips[t][s].lenBeats / 4.f;
    std::vector<float> l(sd->l, sd->l + n), r(sd->r, sd->r + n);
    sampleRelease(sd);
    std::array<std::vector<float>, 8> o;
    if (!stems::split(l, r, o, (float)SR)) return false;
    for (int k = 0; k < 4; k++) {
        if (dst[k] < 0 || dst[k] >= MAX_TRACKS || !trk[dst[k]].exists) return false;
        std::vector<float> inter((size_t)n * 2); for (int i = 0; i < n; i++) { inter[(size_t)i * 2] = o[k * 2][i]; inter[(size_t)i * 2 + 1] = o[k * 2 + 1][i]; }
        if (!setClipAudio(dst[k], s, inter.data(), n, 2, SR, bars)) return false;
    }
    return true;
}

int Engine::sliceClip(int t, int s, int mode, int param, float sens, int* out) {
    if (t < 0 || t >= MAX_TRACKS || s < 0 || s >= MAX_SCENES || clips[t][s].type != 1 || !clips[t][s].sample) return 0;
    SampleData* sd = clips[t][s].sample; sd->refs.fetch_add(1);
    float fpb = clips[t][s].lenBeats > 0.f ? (float)sd->frames / clips[t][s].lenBeats : (float)SR * 0.5f;
    std::vector<int> p = slicer::slice(sd->l, sd->r, std::min(sd->frames, SR * 600), SR, mode, param, fpb, sens);
    sampleRelease(sd);
    int n = std::min((int)p.size(), slicer::MAX_SLICES); for (int i = 0; i < n; i++) out[i] = p[i];
    return n;
}

int Engine::copyClipAudio(int t, int s, float* out, int capFrames) {
    if (t < 0 || t >= MAX_TRACKS || s < 0 || s >= MAX_SCENES || clips[t][s].type != 1 || !clips[t][s].sample) return 0;
    SampleData* sd = clips[t][s].sample; sd->refs.fetch_add(1);
    int n = std::min(sd->frames, capFrames); for (int i = 0; i < n; i++) { out[2 * i] = sd->l[i]; out[2 * i + 1] = sd->r[i]; }
    sampleRelease(sd); return n;
}

bool Engine::clipToSampler(int t, int s, int dt, int rootNote, int playMode, int sliceMode, int param, float sens) {
    if (dt < 0 || dt >= MAX_TRACKS || !trk[dt].exists || trk[dt].type != TT_INST) return false;
    int pos[slicer::MAX_SLICES]; int n = sliceClip(t, s, sliceMode, param, sens, pos); if (n <= 0) return false;
    SampleData* sd = clips[t][s].sample; if (!sd) return false;
    sd->refs.fetch_add(1);                                              // сэмплер получает собственную ссылку, копирования нет
    cmd(OP_INST_SAMPLE, dt, std::max(0, std::min(127, rootNote)), 0, 0, 0, sd);
    SliceSet* ss = new SliceSet(); ss->n = n; for (int i = 0; i < n; i++) ss->pos[i] = pos[i];
    cmd(OP_INST_SLICES, dt, n, 0, 0, 0, ss);
    float mv = playMode <= 0 ? 0.f : playMode == 1 ? 0.5f : 1.f;
    cmd(OP_INST_SET, dt, 11, 0, mv, 0); cmd(OP_INST_SET, dt, 12, 0, 1.f, 0); cmd(OP_INST_SET, dt, 13, 0, 0.f, 0); cmd(OP_INST_SET, dt, 0, 0, 0.f, 0);
    return true;
}

int Engine::waveform(int t, int s, int bins, float* out) { return waveformRange(t, s, 0, 0x7fffffff, bins, out); }

/** (min,max) по бинам для диапазона кадров [from, to) исходника - детализация волны при сильном увеличении. Возвращает число кадров клипа. */
int Engine::waveformRange(int t, int s, int from, int to, int bins, float* out) {
    if (t < 0 || t >= MAX_TRACKS || s < 0 || s >= MAX_SCENES || clips[t][s].type != 1 || !clips[t][s].sample || bins < 1) return 0;
    const SampleData* sd = clips[t][s].sample; const long long n = sd->frames;
    long long a0 = std::max<long long>(0, from), b0 = std::min<long long>(n, to);
    if (b0 <= a0) { for (int b = 0; b < bins; b++) out[b * 2] = out[b * 2 + 1] = 0.f; return (int)n; }
    const long long span = b0 - a0;
    for (int b = 0; b < bins; b++) {
        long long a = a0 + span * b / bins, e = std::max(a + 1, a0 + span * (b + 1) / bins); float mn = 1e9f, mx = -1e9f;
        long long step = std::max<long long>(1, (e - a) / 64);
        if (sd->mapped && e - a > 96000) step = std::max<long long>(step, (e - a) / 8);   // потоковый файл: не перечитываем гигабайты ради волны
        for (long long i = a; i < e && i < n; i += step) { float v = 0.5f * (sd->l[i] + sd->r[i]); mn = std::min(mn, v); mx = std::max(mx, v); }
        out[b * 2] = mn > 1e8f ? 0.f : mn; out[b * 2 + 1] = mx < -1e8f ? 0.f : mx;
    }
    return (int)n;
}

bool Engine::setArrangement(const float* pl, int nP, const float* ln, int lf) {
    Arr* a = new Arr();
    nP = std::min(nP, ARR_MAX_PLACE);
    for (int i = 0; i < nP; i++) {
        ArrPlace p{(int)pl[i * 8], (int)pl[i * 8 + 1], pl[i * 8 + 2], pl[i * 8 + 3], std::max(0.f, pl[i * 8 + 4]), pl[i * 8 + 5] > 0.5f ? 1 : 0, std::max(0.f, pl[i * 8 + 6]), std::max(0.f, pl[i * 8 + 7])};
        if (p.track < 0 || p.track >= MAX_TRACKS || p.scene < 0 || p.scene >= MAX_SCENES || p.len <= 0.f || p.start < 0.f) continue;
        a->pl[a->nPlace++] = p;
    }
    std::sort(a->pl, a->pl + a->nPlace, [](const ArrPlace& x, const ArrPlace& y) { return x.start < y.start; });
    int i = 0;
    while (i + 3 <= lf && a->nLane < ARR_MAX_LANES) {
        ArrLane& L = a->lane[a->nLane]; L.track = (int)ln[i]; L.param = (int)ln[i + 1]; int n = (int)ln[i + 2]; i += 3;
        if (n < 0 || i + n * 4 > lf) break;
        L.n = std::min(n, ARR_MAX_PTS);
        for (int k = 0; k < L.n; k++) L.pts[k] = ArrPt{ln[i + k * 4], ln[i + k * 4 + 1], (uint8_t)(ln[i + k * 4 + 2] > 0.5f ? 1 : 0), ln[i + k * 4 + 3]};
        i += n * 4;
        std::sort(L.pts, L.pts + L.n, [](const ArrPt& x, const ArrPt& y) { return x.beat < y.beat; });
        if (L.track >= 0 && L.track < MAX_TRACKS && L.n > 0) a->nLane++;
    }
    cmd(OP_ARR_PUT, 0, 0, 0, 0, 0, a);
    return true;
}

// Punch: при пересечении Punch In открываем блоки для играющих клипов, при пересечении Punch Out закрываем (b0 - начало чанка, b1 - конец)
void Engine::punchStep(double b0, double b1) {
    if (b0 < punchIn && b1 >= punchIn) for (int t = 0; t < MAX_TRACKS; t++) if (trk[t].exists && rt[t].playing >= 0) { ArrEv e{t, rt[t].playing, punchIn}; arrEv.push(e); }
    if (b0 <= punchOut && b1 > punchOut) for (int t = 0; t < MAX_TRACKS; t++) if (trk[t].exists && rt[t].playing >= 0) { ArrEv e{t, -1, punchOut}; arrEv.push(e); }
}

void Engine::analyzerStats(float* o) { o[0] = an.momentary.load(); o[1] = an.shortTerm.load(); o[2] = an.integrated(); o[3] = an.truePeakDb.load(); }

int Engine::pollArrEvents(float* out, int maxEv) {
    int n = 0; ArrEv e;
    while (n < maxEv && arrEv.pop(e)) { out[n * 3] = (float)e.track; out[n * 3 + 1] = (float)e.slot; out[n * 3 + 2] = e.beat; n++; }
    return n;
}

// вызывается в аудио-потоке в начале чанка [b0, b1); поддерживает перекрытие клипов разной длины на одной дорожке (приоритет у более позднего start)
void Engine::arrangementStep(double b0, double b1) {
    const Arr& A = *arr;
    bool jumped = arrPrev < 0.0 || std::fabs(b0 - arrPrev) > 1e-6;
    for (int t = 0; t < MAX_TRACKS; t++) {
        if (!trk[t].exists || trk[t].type == TT_GROUP || arrTaken[t]) continue;
        int top = -1;
        bool boundary = jumped;
        for (int i = 0; i < A.nPlace; i++) {
            const ArrPlace& p = A.pl[i];
            if (p.track != t || clips[t][p.scene].type == 0) continue;
            double end = (double)p.start + p.len;
            if (!jumped && ((p.start >= b0 - 1e-9 && p.start < b1 - 1e-9) || (end > arrPrev - 1e-9 && end <= b0 + 1e-9))) boundary = true;
            if (b0 >= p.start - 1e-9 && b0 < end - 1e-9) top = i;
        }
        if (top >= 0) {
            const ArrPlace& p = A.pl[top];
            if (boundary || rt[t].playing != p.scene) {
                startClip(t, p.scene, LG_OFF);
                double cl = std::max(0.25f, clips[t][p.scene].lenBeats);
                double rel = std::max(0.0, b0 - (double)p.start);
                rt[t].clipBeat = std::fmod(rel + (double)p.off, cl);
                rt[t].rdPos = -1.0;
                rt[t].fadeIn = (rel > 1e-5 || !p.fade) ? 1.f : 0.f;
            }
        } else if (rt[t].playing >= 0) {
            stopNow(t);
        }
    }
    arrPrev = b1;
}

void Engine::applyAutomation(double b) {
    const Arr& A = *arr;
    for (int i = 0; i < A.nLane; i++) {
        const ArrLane& L = A.lane[i]; int t = L.track; if (L.n == 0 || L.overridden) continue;
        if (L.param != 5 && L.param != 6 && (t < 0 || t >= MAX_TRACKS || !trk[t].exists)) continue;
        float v;
        if (b <= L.pts[0].beat) v = L.pts[0].value;
        else if (b >= L.pts[L.n - 1].beat) v = L.pts[L.n - 1].value;
        else {
            int k = 0; while (k + 1 < L.n && L.pts[k + 1].beat <= b) k++;
            double span = L.pts[k + 1].beat - L.pts[k].beat; float f = span > 1e-9 ? (float)((b - L.pts[k].beat) / span) : 0.f;
            float cv = clampf(L.pts[k].curve, -1.f, 1.f); float fc = std::fabs(cv) < 1e-4f ? f : (cv > 0.f ? 1.f - std::pow(1.f - f, 1.f + cv * 3.f) : std::pow(f, 1.f - cv * 3.f)); v = L.pts[k].hold ? L.pts[k].value : L.pts[k].value + (L.pts[k + 1].value - L.pts[k].value) * fc;
        }
        if (L.param == 5) { masterVol = clampf(v, 0.f, 1.f); continue; }
        if (L.param == 6) { bpm = clampf(60.f + clampf(v, 0.f, 1.f) * 140.f, 20.f, 300.f); continue; }
        Track& T = trk[t];
        switch (L.param) {
            case 0: T.vol = clampf(v, 0.f, 1.f); break;
            case 1: T.pan = clampf(v, -1.f, 1.f); break;
            case 2: T.sendA = clampf(v, 0.f, 1.f); break;
            case 3: T.sendB = clampf(v, 0.f, 1.f); break;
            case 4: T.stripCut = clampf(v, 0.f, 1.f); break;
            case 7: T.delayMs = clampf(clampf(v, 0.f, 1.f) * 200.f - 100.f, -100.f, 100.f); break;
            case 8: T.sendPre[0] = v >= 0.5f; break;
            case 9: T.sendPre[1] = v >= 0.5f; break;
            default: {
                float u = clampf(v, 0.f, 1.f);
                if (L.param >= 100 && L.param < 116) { if (T.inst) T.inst->p[L.param - 100] = u; }
                else if (L.param >= 1000 && L.param < 1512) { int sl = (L.param - 1000) >> 4, ix = (L.param - 1000) & 7; if (sl < FX_SLOTS && T.fx[sl]) T.fx[sl]->p[ix] = u; }
                else if (L.param >= 2000 && L.param < 2512) { int sl = (L.param - 2000) >> 4, ix = (L.param - 2000) & 7; if (sl < FX_SLOTS && T.fx[sl]) T.fx[sl]->setExt(ix, u); }
                break;
            }
        }
    }
}

}  // namespace mdaw
