// Engine.cpp - команды, транспорт, запуск клипов (квантование, legato, ALT, gate, toggle, repeat, Next/Follow Actions).
#include "Engine.h"
#include "ClipBounds.h"
#include "MidiTools.h"
#include "Slicer.h"
#include <chrono>
#include <thread>

namespace mdaw {

static const int Q_UNITS[9] = {0, 1, 2, 4, 8, 16, 32, 64, 128};  // в 1/16 долях (4 = 1 доля)

Engine::Engine() {
    for (int i = 0; i < MAX_SCENES; i++) { sceneBpm[i] = 0.f; sceneFollowChance[i] = 100; sceneFollowBars[i] = 4; retEnv[0][i] = retEnv[1][i] = 0; }
    for (int t = 0; t < MAX_TRACKS; t++) { mtr[t][0] = 0.f; mtr[t][1] = 0.f; resetTrackRT(t); }
    mtrM[0] = mtrM[1] = 0.f; for (int i = 0; i < 4; i++) mtrR[i] = 0.f;
    dlyBuf.assign((size_t)MAX_TRACKS * 2 * DLY_N, 0.f); std::memset(scopeRing, 0, sizeof(scopeRing));
    rng.seed(2024); warp::initTables(); fmt::initTables(); for (int i = 0; i < FMT_POOL; i++) { fmtPool[i] = std::make_unique<fmt::Proc>(); fmtOwner[i] = -1; }
    mclp.p.ceilDb = -0.3f; mlm.p.ceilDb = -0.3f; mclp.reset(); mlm.reset();
}

Engine::~Engine() {
    for (int t = 0; t < MAX_TRACKS; t++) for (int s = 0; s < WT_SLOTS; s++) { wtRelease(uiTab[t][s]); uiTab[t][s] = nullptr; }
    for (int t = 0; t < MAX_TRACKS; t++) {
        for (int s = 0; s < MAX_SCENES; s++) { sampleRelease(clips[t][s].sample); delete clips[t][s].notes; delete clips[t][s].seq; }
        delete trk[t].inst; for (auto* f : trk[t].fx) delete f; sampleRelease(trk[t].recBuf);
    }
    delete arr; delete sec;
    drainRetired();
}

void Engine::recalcPdc() {
    float mn = 0.f;
    for (int t = 0; t < MAX_TRACKS; t++) if (trk[t].exists && trk[t].type != TT_GROUP) mn = std::min(mn, trk[t].delayMs);
    pdcM = -mn * (float)(SR / 1000.0);
}

void Engine::resetTrackRT(int t) {
    TrackRT& R = rt[t]; R = TrackRT();
    for (int i = 0; i < 128; i++) { R.noteHeld[i] = false; R.noteOff[i] = 0.f; R.recIdx[i] = -1; }
}

void Engine::retire(int kind, void* p) { if (p) { Retired r{kind, p}; retired.push(r); } }

void Engine::drainRetired() {
    Retired r;
    while (retired.pop(r)) {
        switch (r.kind) {
            case 1: sampleRelease((SampleData*)r.p); break;
            case 2: delete (NoteList*)r.p; break;
            case 21: delete (stq::Seq*)r.p; break;
            case 3: delete (Instrument*)r.p; break;
            case 4: delete (Effect*)r.p; break;
            case 5: delete (ClipCfg*)r.p; break;
            case 6: delete (Arr*)r.p; break;
            case 7: delete (SliceSet*)r.p; break;
            case 8: delete (SecTree*)r.p; break;
            case 9: delete (TrSet*)r.p; break;
            case 10: wtRelease((WTable*)r.p); break;
            case 20: delete (cenv::Set*)r.p; break;
        }
    }
}

void Engine::cmd(int op, int a, int b, int c, float f1, float f2, void* ptr) {
    std::lock_guard<std::mutex> g(pushMx);
    Cmd cm{op, a, b, c, f1, f2, ptr};
    for (int i = 0; i < 2000 && !cmds.push(cm); i++) std::this_thread::sleep_for(std::chrono::milliseconds(1));
}

// ------------------------------------------------------------------ команды
void Engine::applyCmd(const Cmd& c) {
    auto okT = [&](int t) { return t >= 0 && t < MAX_TRACKS && trk[t].exists; };
    switch (c.op) {
        case OP_PLAY: playing = true; lastQ = -1; lastBi = -1; break;
        case OP_STOP:
            playing = false; activeScene = -1; secPrev = -1.0; secOv = secOvQueued = secPend = -1; secPendKind = 0;
            for (int t = 0; t < MAX_TRACKS; t++) if (trk[t].exists) { stopNow(t); rt[t].recState = 0; rt[t].midiRec = false; }
            if (c.a == 1) { beat = 0; lastQ = -1; lastBi = -1; }
            break;
        case OP_BPM: bpm = clampf(c.f1, 20.f, 300.f); overrideAuto(-1, 6); if (secOn) { float sc = (secCur >= 0 && sec) ? sec->node[secCur].tempoScale : 1.f; secBaseBpm = bpm / std::max(0.1f, sc); } break;
        case OP_GLOBALQ: globalQ = std::max(0, std::min(8, c.a)); break;
        case OP_METRO: metroOn = c.a != 0; if (c.b == 1) metroVol = c.f1; break;
        case OP_LAUNCH: markTaken(c.a); doLaunch(c.a, c.b, (c.c & 1) != 0, (c.c & 2) != 0); break;
        case OP_RELEASE: doRelease(c.a, c.b); break;
        case OP_STOP_TRACK: if (okT(c.a)) { markTaken(c.a); queueStop(c.a); } break;
        case OP_STOP_ALL: activeScene = -1; for (int t = 0; t < MAX_TRACKS; t++) if (trk[t].exists) { markTaken(t); queueStop(t); } break;
        case OP_LAUNCH_SCENE: for (int t = 0; t < MAX_TRACKS; t++) if (trk[t].exists) markTaken(t); if (!playing) { playing = true; lastQ = -1; lastBi = -1; } if (c.a >= 0 && c.a < MAX_SCENES) { activeScene = c.a; sceneStartBeat = beat; } launchScene(c.a, c.b != 0, nullptr); break;
        case OP_SCENE_FOLLOW:
            if (c.a >= 0 && c.a < MAX_SCENES) {
                sceneFollowAct[c.a] = (uint8_t)std::max(0, std::min(8, c.b & 0xFF));
                sceneFollowActB[c.a] = (uint8_t)std::max(0, std::min(8, (c.b >> 8) & 0xFF));
                sceneFollowChance[c.a] = (uint8_t)std::max(0, std::min(100, c.c & 0xFF));
                sceneFollowBars[c.a] = (uint8_t)std::max(1, std::min(64, (c.c >> 8) & 0xFF));
            }
            break;
        case OP_RET_ENV:
            if (c.b >= 0 && c.b < MAX_SCENES) retEnv[c.a & 1][c.b] = (uint8_t)std::max(0, std::min(5, c.c));
            break;
        case OP_TRK_CREATE: case OP_TRK_DELETE: {
            int t = c.a; if (t < 0 || t >= MAX_TRACKS) break;
            for (int s = 0; s < MAX_SCENES; s++) { retire(1, clips[t][s].sample); retire(2, clips[t][s].notes); retire(21, clips[t][s].seq); retire(20, clips[t][s].env); clips[t][s] = ClipCfg(); }
            retire(3, trk[t].inst); for (auto* f : trk[t].fx) retire(4, f); retire(1, trk[t].recBuf);
            trk[t] = Track(); resetTrackRT(t);
            if (c.op == OP_TRK_CREATE) { trk[t].exists = true; trk[t].type = (uint8_t)c.b; trk[t].parent = c.c; }
            orderDirty = true; clipRev++;
            break;
        }
        case OP_TRK_SET: {
            if (!okT(c.a)) break;
            Track& T = trk[c.a]; float f = c.f1;
            switch (c.b) {
                case 0: T.vol = clampf(f, 0.f, 1.f); overrideAuto(c.a, 0); break;
                case 1: T.pan = clampf(f, -1.f, 1.f); overrideAuto(c.a, 1); break;
                case 2: T.sendA = clampf(f, 0.f, 1.f); overrideAuto(c.a, 2); break;
                case 3: T.sendB = clampf(f, 0.f, 1.f); overrideAuto(c.a, 3); break;
                case 4: T.active = f > 0.5f; break;
                case 5: T.solo = f > 0.5f; break;
                case 6: T.xf = (uint8_t)clampf(f, 0.f, 2.f); break;
                case 7: T.arm = f > 0.5f; if (!T.arm && rt[c.a].recState) { rt[c.a].recState = 0; rt[c.a].queued = -1; } break;
                case 8: T.monitor = (uint8_t)clampf(f, 0.f, 2.f); break;
                case 9: T.stripType = (uint8_t)clampf(f, 0.f, 2.f); break;
                case 10: T.stripCut = clampf(f, 0.f, 1.f); break;
                case 11: T.stripRes = clampf(f, 0.f, 1.f); break;
                case 12: T.stripDrive = clampf(f, 0.f, 1.f); break;
                case 13: T.parent = (int)f; orderDirty = true; break;
                case 14: T.type = (uint8_t)f; orderDirty = true; break;
                case 16: T.delayMs = clampf(f, -100.f, 100.f); break;
                case 17: T.sendPre[0] = f >= 0.5f; break;
                case 18: T.sendPre[1] = f >= 0.5f; break;
                case 19: T.sendsOnly = f > 0.5f; T.outDst = T.sendsOnly ? -2 : (T.outDst == -2 ? -1 : T.outDst); break;
                case 44: T.inSrc = (int)f; if (T.inSrc == c.a || T.inSrc < -1 || T.inSrc >= MAX_TRACKS) T.inSrc = -1; orderDirty = true; break;
                case 45: T.outDst = (int)f; if (T.outDst == c.a || T.outDst < -2 || T.outDst >= MAX_TRACKS) T.outDst = -1; T.sendsOnly = (T.outDst == -2); orderDirty = true; break;
                case 20: T.rackChains = f > 0.5f; break; case 21: T.chainSel = clampf(f, 0.f, 127.f); break; case 22: T.chSelIdx = (uint8_t)clampf(f, 0.f, 3.f); break;
                case 24: case 25: case 26: case 27: T.chVol[c.b - 24] = clampf(f, 0.f, 1.f); break;
                case 28: case 29: case 30: case 31: T.chPan[c.b - 28] = clampf(f, -1.f, 1.f); break;
                case 32: case 33: case 34: case 35: T.chFlags[c.b - 32] = (uint8_t)clampf(f, 0.f, 7.f); break;
                case 36: case 37: case 38: case 39: T.chLo[c.b - 36] = (uint8_t)clampf(f, 0.f, 127.f); break;
                case 40: case 41: case 42: case 43: T.chHi[c.b - 40] = (uint8_t)clampf(f, 0.f, 127.f); break;
                case 15: T.frozen = f > 0.5f; if (T.frozen) { if (T.inst) T.inst->allOff(); rt[c.a].gPrev = 0.f; for (int p = 0; p < 128; p++) rt[c.a].noteHeld[p] = false; } break;
            }
            break;
        }
        case OP_TRK_ARM_EXCL: {
            if (!okT(c.a)) break;
            const bool next = !trk[c.a].arm;
            if (next && c.b == 0) {
                for (int i = 0; i < MAX_TRACKS; i++) if (i != c.a && trk[i].arm) {
                    trk[i].arm = false;
                    if (rt[i].recState) { rt[i].recState = 0; rt[i].queued = -1; }
                }
            }
            trk[c.a].arm = next;
            if (!next && rt[c.a].recState) { rt[c.a].recState = 0; rt[c.a].queued = -1; }
            break;
        }
        case OP_TRK_SOLO_EXCL: {
            if (!okT(c.a)) break;
            const bool next = !trk[c.a].solo;
            if (next && c.b == 0) {
                for (int i = 0; i < MAX_TRACKS; i++) if (i != c.a) trk[i].solo = false;
            }
            trk[c.a].solo = next;
            break;
        }
        case OP_RET_SET: {
            int r = c.a & 1;
            if (c.b == 0) retVol[r] = clampf(c.f1, 0.f, 1.f); else if (c.b >= 1 && c.b <= 3) retP[r][c.b - 1] = clampf(c.f1, 0.f, 1.f); else if (c.b == 4) retSend[r] = clampf(c.f1, 0.f, 1.f);
            break;
        }
        case OP_MASTER_SET:
            switch (c.b) {
                case 0: masterVol = clampf(c.f1, 0.f, 1.f); break;
                case 1: xfPos = clampf(c.f1, 0.f, 1.f); break;
                case 2: limCeil = dbToLin(clampf(c.f1, -12.f, 0.f)); limiter.ceiling = limCeil; mlm.p.ceilDb = clampf(c.f1, -12.f, 0.f); break;
                case 3: { const bool on = c.f1 > 0.5f; if (on && !limOn) mlm.reset(); limOn = on; break; }
                case 4: metroVol = clampf(c.f1, 0.f, 1.f); break;
                case 5: emptyStop = c.f1 > 0.5f; break;
                case 6: recQuant = c.f1 > 0.5f; break;
                case 7: { const bool on = c.f1 > 0.5f; if (on && !clipOn) mclp.reset(); clipOn = on; break; }
                case 8: clipDriveDb = clampf(c.f1, 0.f, 18.f); clipGain = dbToLin(clipDriveDb); mclp.p.inDb = clipDriveDb; break;
                case 9: swingPct = clampf(c.f1, 50.f, 75.f); break;
                case 10: grooveIdx = std::max(0, std::min(mt::GROOVE_N - 1, (int)std::lround(c.f1))); break;
                case 11: grooveAmt = clampf(c.f1, 0.f, 1.f); break;
                case 13: grooveBase = std::max(0, std::min(2, (int)std::lround(c.f1))); break;
                case 14: grooveQuant = clampf(c.f1, 0.f, 1.f); break;
                case 15: grooveRand = clampf(c.f1, 0.f, 1.f); break;
                case 16: grooveVel = clampf(c.f1, 0.f, 2.f); break;
                case 12: xfCurve = std::max(0, std::min(3, (int)std::lround(c.f1))); break;
            }
            break;
        case OP_MASTER_FX: {
            const float v = c.f1;
            if (c.a == 0) {
                mclip::Params& q = mclp.p;
                switch (c.b) {
                    case 0: q.inDb = clampf(v, -12.f, 24.f); clipDriveDb = std::max(0.f, q.inDb); break;
                    case 1: q.ceilDb = clampf(v, -12.f, 0.f); break;
                    case 2: q.outDb = clampf(v, -12.f, 12.f); break;
                    case 3: q.softness = clampf(v, 0.f, 1.f); break;
                    case 4: q.mix = clampf(v, 0.f, 1.f); break;
                    case 5: q.link = v > 0.5f; break;
                    case 6: q.mode = std::max(0, std::min(3, (int)std::lround(v))); break;
                    case 7: { const int o = (int)std::lround(v); q.os = o >= 4 ? 4 : (o >= 2 ? 2 : 1); break; }
                    case 8: { const bool on = v > 0.5f; if (on && !clipOn) mclp.reset(); clipOn = on; break; }
                }
            } else {
                mlim::Params& q = mlm.p;
                switch (c.b) {
                    case 0: q.gainDb = clampf(v, 0.f, 30.f); break;
                    case 1: q.ceilDb = clampf(v, -12.f, 0.f); limCeil = dbToLin(q.ceilDb); break;
                    case 2: q.lookMs = clampf(v, 0.1f, 10.f); break;
                    case 3: q.attackMs = clampf(v, 1.f, 500.f); break;
                    case 4: q.releaseMs = clampf(v, 10.f, 1000.f); break;
                    case 5: q.linkTr = clampf(v, 0.f, 1.f); break;
                    case 6: q.linkRel = clampf(v, 0.f, 1.f); break;
                    case 7: q.style = std::max(0, std::min(mlim::N_STYLES - 1, (int)std::lround(v))); break;
                    case 8: q.truePeak = v > 0.5f; break;
                    case 9: q.unity = v > 0.5f; break;
                    case 10: q.dc = v > 0.5f; break;
                    case 11: { const bool on = v > 0.5f; if (on && !limOn) mlm.reset(); limOn = on; break; }
                }
            }
            break;
        }
        case OP_SCENE_BPM: if (c.a >= 0 && c.a < MAX_SCENES) sceneBpm[c.a] = c.f1; break;
        case OP_CLIP_SET: {
            if (!okT(c.a) || c.b < 0 || c.b >= MAX_SCENES) break;
            ClipCfg& k = clips[c.a][c.b]; float f = c.f1; int iv = (int)std::lround(f);
            switch (c.c) {
                case 0: k.gainDb = clampf(f, -48.f, 24.f); break;
                case 1: k.transpose = clampf(f, -48.f, 48.f); break;
                case 2: k.loop = f > 0.5f; break;
                case 4: k.warpMode = (uint8_t)std::max(0, std::min(6, iv)); k.reverse = k.reverse; break;
                case 5: k.lenBeats = clampf(f, 0.25f, 32768.f); break;   // до 8192 тактов (> 4 часов при 120 BPM)
                case 6: k.launchMode = (uint8_t)std::max(0, std::min(3, iv)); break;
                case 7: k.legato = (uint8_t)std::max(0, std::min(2, iv)); break;
                case 8: k.launchQ = (uint8_t)std::max(0, std::min(255, iv)); break;
                case 9: k.actA = (uint8_t)std::max(0, std::min(8, iv)); break;
                case 10: k.actB = (uint8_t)std::max(0, std::min(8, iv)); break;
                case 11: k.chance = (uint8_t)std::max(0, std::min(100, iv)); break;
                case 12: k.repeats = (uint8_t)std::max(1, std::min(64, iv)); break;
                case 13: k.releaseAct = (uint8_t)std::max(0, std::min(4, iv)); break;
                case 14: {
                    double endB = (k.loopEnd > 0.25f && k.loopEnd < k.lenBeats) ? k.loopEnd : std::max(0.25f, k.lenBeats);
                    k.startBeat = (float)std::min(std::max(0.0, (double)f), std::max(0.0, endB - 0.0625));
                    break;
                }
                case 15: k.reverse = f > 0.5f; break;
                case 16: k.srcBpm = clampf(f, 20.f, 420.f); break;
                case 17: k.detune = clampf(f, -50.f, 50.f); break;
                case 18: k.envShape = (uint8_t)std::max(0, std::min(5, iv)); break;
                case 19: k.envDepth = clampf(f, 0.f, 1.f); break;
                case 20: {
                    double endB = (k.loopEnd > 0.25f && k.loopEnd < k.lenBeats) ? k.loopEnd : std::max(0.25f, k.lenBeats);
                    k.loopStart = (float)std::min(std::max(0.0, (double)f), std::max(0.0, endB - 0.0625));
                    break;
                }
                case 21: k.fadeMs = clampf(f, 0.f, 100.f); break;
                case 22: k.fadeInMs = clampf(f, 0.f, 100.f); break;
                case 23: {
                    double maxL = std::max(0.25f, k.lenBeats);
                    double minE = std::max(0.25, std::max((double)k.startBeat, (double)k.loopStart) + 0.0625);
                    if (f <= 0.f || f >= maxL - 1e-4f) k.loopEnd = 0.f;
                    else k.loopEnd = (float)std::min(maxL, std::max(minE, (double)f));
                    break;
                }
                case 24: k.beatsEnv = clampf(f, 0.f, 100.f); break;
                case 25: k.beatsMode = (uint8_t)std::max(0, std::min(2, (int)std::lround(f))); break;   // 0 = →| , 1 = → (Loop Forward), 2 = ⇄ (Ping-Pong)
                case 26: k.formants = clampf(f, 0.f, 100.f); break;
                case 27: k.proEnv = clampf(f, 0.f, 100.f); break;
            }
            break;
        }
        case OP_CLIP_CLEAR: {
            if (!okT(c.a) || c.b < 0 || c.b >= MAX_SCENES) break;
            ClipCfg& k = clips[c.a][c.b];
            if (rt[c.a].playing == c.b) stopNow(c.a);
            retire(1, k.sample); retire(2, k.notes); retire(21, k.seq); retire(20, k.env); k = ClipCfg(); clipRev++;
            break;
        }
        case OP_CLIP_PUT: {
            ClipCfg* n = (ClipCfg*)c.ptr;
            if (!n) break;
            if (!okT(c.a) || c.b < 0 || c.b >= MAX_SCENES) { sampleRelease(n->sample); delete n->notes; delete n->seq; retire(20, n->env); n->sample = nullptr; n->notes = nullptr; n->seq = nullptr; n->env = nullptr; retire(5, n); break; }
            ClipCfg& k = clips[c.a][c.b];
            if (rt[c.a].playing == c.b && k.type != n->type) stopNow(c.a);
            retire(1, k.sample); retire(2, k.notes); retire(21, k.seq); retire(20, k.env);
            k = *n; retire(5, n); clipRev++;
            break;
        }
        case OP_CLIP_ENV_PUT: {   // a трек, b слот, ptr = новый cenv::Set (nullptr = удалить); старый уходит в retire
            cenv::Set* n = (cenv::Set*)c.ptr;
            if (!okT(c.a) || c.b < 0 || c.b >= MAX_SCENES) { retire(20, n); break; }
            ClipCfg& k = clips[c.a][c.b]; cenv::Set* o = k.env; k.env = n; retire(20, o); clipRev++;
            break;
        }
        case OP_INST_SET:
            if (okT(c.a) && trk[c.a].inst) { if (c.b >= 0 && c.b < 16) { trk[c.a].inst->p[c.b] = c.f1; overrideAuto(c.a, 100 + c.b); } else if (c.b >= 16 && c.b < 16 + WTX_N) trk[c.a].inst->setExt(c.b - 16, c.f1); }
            break;
        case OP_INST_TABLE: {
            WTable* w = (WTable*)c.ptr; if (!w) break;
            if (okT(c.a) && trk[c.a].inst && trk[c.a].inst->type == 7) retire(10, trk[c.a].inst->swapTable(c.b, w)); else retire(10, w);
            break;
        }
        case OP_INST_PUT: if (okT(c.a)) { Instrument* o = trk[c.a].inst; trk[c.a].inst = (Instrument*)c.ptr; retire(3, o); } else retire(3, c.ptr); break;
        case OP_NOTE_ON: if (okT(c.a)) { int p = std::max(0, std::min(127, c.b)); if (trk[c.a].inst) { capture.push(capClock, c.a, p, c.c, true); emitNoteOn(c.a, p, c.c / 127.f); rt[c.a].lastVel = c.c / 127.f; rt[c.a].idle = 0; if (rt[c.a].midiRec) midiNoteOn(c.a, p, c.c); } } break;
        case OP_NOTE_OFF: if (okT(c.a) && trk[c.a].inst) { int p = std::max(0, std::min(127, c.b)); capture.push(capClock, c.a, p, 0, false); midiNoteOff(c.a, p); } break;
        case OP_HARM_SET: if (okT(c.a)) hxSet(c.a, c.b, c.f1); break;
        case OP_HARM_PAD: if (okT(c.a) && trk[c.a].inst) { if (c.c) { trk[c.a].hx.padOn(std::max(0, std::min(7, c.b)), std::max(0.05f, std::min(1.f, c.f1 > 0 ? c.f1 : 0.8f))); rt[c.a].idle = 0; } else trk[c.a].hx.padOff(std::max(0, std::min(7, c.b))); drainHx(c.a); } break;
        case OP_ALL_OFF:
            for (int t = 0; t < MAX_TRACKS; t++) if ((c.a < 0 || c.a == t) && trk[t].exists && trk[t].inst) { trk[t].hx.allOff(); trk[t].hx.nOut = 0; trk[t].inst->allOff(); }
            break;
        case OP_INST_SAMPLE: {
            SampleData* s = (SampleData*)c.ptr;
            if (okT(c.a) && trk[c.a].inst && (trk[c.a].inst->type == 5 || trk[c.a].inst->type == 7 || trk[c.a].inst->type == 8 || trk[c.a].inst->type == 12)) retire(1, trk[c.a].inst->swapSample(s, c.b)); else retire(1, s);
            break;
        }
        case OP_INST_SLICES: {
            SliceSet* sset = (SliceSet*)c.ptr;
            if (okT(c.a) && trk[c.a].inst && (trk[c.a].inst->type == 5 || trk[c.a].inst->type == 12)) retire(7, trk[c.a].inst->swapSlices(sset)); else retire(7, sset);
            break;
        }
        case OP_CLIP_TR: {   // c.a трек, c.b слот; ptr = TrSet (передаётся из UI-потока)
            TrSet* ts = (TrSet*)c.ptr;
            if (okT(c.a) && c.b >= 0 && c.b < MAX_SCENES && ts) { ClipCfg& cl = clips[c.a][c.b]; cl.nTr = (uint8_t)std::min(64, ts->n); for (int i = 0; i < cl.nTr; i++) cl.tr[i] = ts->p[i]; }
            retire(9, ts); break;
        }
        case OP_MIDI_REC: if (okT(c.a)) rt[c.a].midiRec = c.b != 0; break;
        case OP_FX_PUT:
            if (okT(c.a) && c.b >= 0 && c.b < FX_SLOTS) { Effect* o = trk[c.a].fx[c.b]; trk[c.a].fx[c.b] = (Effect*)c.ptr; retire(4, o); } else retire(4, c.ptr);
            break;
        case OP_FX_SET: if (okT(c.a) && c.b >= 0 && c.b < FX_SLOTS && trk[c.a].fx[c.b] && c.c >= 0 && c.c < 8) { trk[c.a].fx[c.b]->p[c.c] = c.f1; overrideAuto(c.a, 1000 + c.b * 16 + c.c); } break;
        case OP_FX_EXT: if (okT(c.a) && c.b >= 0 && c.b < FX_SLOTS && trk[c.a].fx[c.b] && c.c >= 0 && c.c < 256) { trk[c.a].fx[c.b]->setExt(c.c, c.f1); if (c.c < 8) overrideAuto(c.a, 2000 + c.b * 16 + c.c); if (c.c == 0 || c.c == 3 || c.c == 93) orderDirty = true; } break;
        case OP_FX_BYPASS: if (okT(c.a) && c.b >= 0 && c.b < FX_SLOTS) trk[c.a].fxOn[c.b] = c.c == 0; break;
        case OP_FX_MOVE: {
            if (!okT(c.a) || c.b < 0 || c.b >= FX_SLOTS || c.c < 0 || c.c >= FX_SLOTS || c.b == c.c) break;
            Track& T = trk[c.a]; int fr = c.b, to = c.c;
            Effect* mvFx = T.fx[fr]; bool mvOn = T.fxOn[fr];
            if (fr < to) { for (int i = fr; i < to; i++) { T.fx[i] = T.fx[i + 1]; T.fxOn[i] = T.fxOn[i + 1]; } }
            else { for (int i = fr; i > to; i--) { T.fx[i] = T.fx[i - 1]; T.fxOn[i] = T.fxOn[i - 1]; } }
            T.fx[to] = mvFx; T.fxOn[to] = mvOn;
            for (int r = 0; r < MOD_ROUTES; r++) {
                Route& rt = T.route[r]; if (rt.tgt != 6) continue;
                int sl = rt.slot;
                if (sl == fr) rt.slot = (uint8_t)to;
                else if (fr < to && sl > fr && sl <= to) rt.slot = (uint8_t)(sl - 1);
                else if (fr > to && sl >= to && sl < fr) rt.slot = (uint8_t)(sl + 1);
            }
            break;
        }
        case OP_MOD_SET: {
            if (!okT(c.a) || c.b < 0 || c.b >= MOD_SLOTS) break;
            ModSlot& m = trk[c.a].mod[c.b];
            switch (c.c) {
                case 0: m.type = (uint8_t)c.f1; break; case 1: m.rate = c.f1; break; case 2: m.shape = (uint8_t)c.f1; break;
                case 3: m.sync = c.f1 > 0.5f; break; case 4: m.value = c.f1; break;
                case 5: m.stepCount = (uint8_t)std::max(1, std::min(16, (int)std::lround(c.f1))); break;
                case 6: m.stepSmooth = (uint8_t)std::max(0, std::min(3, (int)std::lround(c.f1))); break;
                default: if (c.c >= 10 && c.c < 26) m.steps[c.c - 10] = c.f1;
            }
            break;
        }
        case OP_ROUTE_SET: {
            if (!okT(c.a) || c.b < 0 || c.b >= MOD_ROUTES) break;
            Route& r = trk[c.a].route[c.b];
            r.src = c.c & 15; r.tgt = (c.c >> 4) & 7; r.slot = (c.c >> 7) & 31; r.param = (c.c >> 12) & 0x3FF; r.amount = c.f1;
            trk[c.a].hadMods = true;
            break;
        }
        case OP_ROUTE_CLEAR: if (okT(c.a) && c.b >= 0 && c.b < MOD_ROUTES) { trk[c.a].route[c.b] = Route(); trk[c.a].hadMods = true; } break;
        case OP_WARP_MK:   // c.a трек, c.b слот; c.c = индекс маркера (f1 = доля клипа, f2 = доля исходника) или 255: f1 = количество
            if (okT(c.a) && c.b >= 0 && c.b < MAX_SCENES) {
                ClipCfg& cl = clips[c.a][c.b];
                if (c.c == 255) cl.nMk = (uint8_t)std::max(0, std::min(64, (int)c.f1));
                else if (c.c >= 0 && c.c < 64) { cl.mk[c.c][0] = c.f1; cl.mk[c.c][1] = c.f2; }
            }
            break;
        case OP_SEC_PUT: case OP_SEC_ON: case OP_SEC_LAUNCH: case OP_SEC_QUEUE: case OP_SEC_BRANCH: case OP_SEC_FILL: case OP_SEC_STOP: secCommand(c); break;
        case OP_ARR_PUT: { Arr* o = arr; arr = (Arr*)c.ptr; retire(6, o); arrPrev = -1.0; reenableAuto(); break; }
        case OP_ARR_ON: arrOn = c.a != 0; arrPrev = -1.0; arrBack(); reenableAuto(); if (arrOn) secOn = false; break;
        case OP_AUTO_REENABLE: reenableAuto(); break;
        case OP_ARR_REC: {
            bool was = arrRec; arrRec = c.a != 0; if (arrRec) { arrOn = false; arrBack(); }
            if (arrRec && !was && playing)   // Global Record: уже играющие клипы открываются блоками с текущей доли
                for (int t = 0; t < MAX_TRACKS; t++) if (trk[t].exists && rt[t].playing >= 0) arrEmit(t, rt[t].playing, beat);
            break;
        }
        case OP_ARR_BACK: arrBack(); break;
        case OP_SEQ_SET: if (okT(c.a) && c.b >= 0 && c.b < MAX_SCENES && clips[c.a][c.b].seq) { stq::apply(*clips[c.a][c.b].seq, c.c, c.f1); clipRev++; } break;
        case OP_ARR_LOOP: loopOn = c.a != 0; loopS = std::max(0.f, std::round(c.f1 * 4.f) * 0.25f); loopE = std::max(loopS + 0.25f, std::round(c.f2 * 4.f) * 0.25f); break;
        case OP_ARR_PUNCH: punchOn = c.a != 0; punchIn = c.f1; punchOut = std::max(c.f1 + 0.25f, c.f2); punchPrev = -1.0; break;
        case OP_SEEK:
            beat = std::max(0.0, (double)c.f1); lastQ = -1; lastBi = -1; arrPrev = -1.0;
            for (int t = 0; t < MAX_TRACKS; t++) if (trk[t].exists) stopNow(t);
            break;
        case OP_REC_BUF: if (okT(c.a)) { SampleData* o = trk[c.a].recBuf; trk[c.a].recBuf = (SampleData*)c.ptr; retire(1, o); } else retire(1, c.ptr); break;
    }
}

// ------------------------------------------------------------------ структура / solo
void Engine::rebuildOrder() {
    orderDirty = false; nOrder = 0;
    int depth[MAX_TRACKS], maxD = 0;
    for (int t = 0; t < MAX_TRACKS; t++) {
        Track& T = trk[t]; depth[t] = 0;
        if (!T.exists) continue;
        if (T.parent == t || T.parent >= MAX_TRACKS || (T.parent >= 0 && (!trk[T.parent].exists || trk[T.parent].type != TT_GROUP))) T.parent = -1;
        if (T.type == TT_GROUP && false) continue;
    }
    for (int t = 0; t < MAX_TRACKS; t++) {
        if (!trk[t].exists) continue;
        if (trk[t].inSrc == t || trk[t].inSrc < -1 || trk[t].inSrc >= MAX_TRACKS || (trk[t].inSrc >= 0 && !trk[trk[t].inSrc].exists)) trk[t].inSrc = -1;
        if (trk[t].outDst == t || trk[t].outDst < -2 || trk[t].outDst >= MAX_TRACKS || (trk[t].outDst >= 0 && !trk[trk[t].outDst].exists)) trk[t].outDst = -1;
        int d = 0, p = trk[t].parent;
        while (p >= 0 && d < 16) { d++; p = trk[p].parent; }
        if (d >= 16) { trk[t].parent = -1; d = 0; }
        depth[t] = d; trk[t].depth = d;
    }
    // Учитываем зависимости Audio/MIDI роутинга: источник обрабатывается раньше приёмника (у приёмника depth меньше, т.к. цикл идёт от maxD к 0)
    int rRank[MAX_TRACKS];
    for (int t = 0; t < MAX_TRACKS; t++) rRank[t] = depth[t] * 16;
    for (int pass = 0; pass < 16; pass++) {
        bool chg = false;
        for (int t = 0; t < MAX_TRACKS; t++) {
            if (!trk[t].exists) continue;
            int src = trk[t].inSrc;
            if (src >= 0 && trk[src].exists && rRank[src] <= rRank[t]) { rRank[src] = rRank[t] + 1; chg = true; }
            int dst = trk[t].outDst;
            if (dst >= 0 && trk[dst].exists && rRank[t] <= rRank[dst]) { rRank[t] = rRank[dst] + 1; chg = true; }
            for (int s = 0; s < FX_SLOTS; s++) if (trk[t].fx[s] && trk[t].fxOn[s]) {
                int sc = fxSidechainSrc(trk[t].fx[s]);
                if (sc >= 0 && sc != t && trk[sc].exists && rRank[sc] <= rRank[t]) { rRank[sc] = rRank[t] + 1; chg = true; }
            }
        }
        if (!chg) break;
    }
    for (int t = 0; t < MAX_TRACKS; t++) if (trk[t].exists) maxD = std::max(maxD, rRank[t]);
    for (int d = maxD; d >= 0; d--) for (int t = 0; t < MAX_TRACKS; t++) if (trk[t].exists && rRank[t] == d) order[nOrder++] = t;
}

void Engine::computeAudible() {
    bool any = false;
    for (int i = 0; i < nOrder; i++) if (trk[order[i]].solo) { any = true; break; }
    for (int i = 0; i < nOrder; i++) rt[order[i]].audible = !any;
    if (!any) return;
    for (int i = 0; i < nOrder; i++) {
        int t = order[i]; if (!trk[t].solo) continue;
        rt[t].audible = true;
        for (int p = trk[t].parent, g = 0; p >= 0 && g < 16; p = trk[p].parent, g++) rt[p].audible = true;   // предки
        // потомки соло-группы
        if (trk[t].type == TT_GROUP) for (int k = 0; k < nOrder; k++) {
            int c = order[k]; for (int p = trk[c].parent, g = 0; p >= 0 && g < 16; p = trk[p].parent, g++) if (p == t) { rt[c].audible = true; break; }
        }
    }
}

// ------------------------------------------------------------------ запуск клипов
int Engine::unitFor(int t, bool stop) const {
    const TrackRT& R = rt[t];
    if (!stop && R.queued >= 0 && R.queued < MAX_SCENES) { uint8_t q = clips[t][R.queued].launchQ; if (q != 255) return Q_UNITS[std::min<int>(q, 8)]; }
    return Q_UNITS[globalQ];
}

void Engine::queueStop(int t) {
    TrackRT& R = rt[t];
    if (R.playing < 0 && R.recState == 0) { R.queued = -1; return; }
    R.queued = -2; R.qNow = !playing; R.qAlt = R.qRec = false;
}

void Engine::doLaunch(int t, int slot, bool alt, bool rec) {
    if (t < 0 || t >= MAX_TRACKS || !trk[t].exists || slot < 0 || slot >= MAX_SCENES) return;
    Track& T = trk[t]; TrackRT& R = rt[t];
    if (T.type == TT_GROUP) return;
    bool wasStopped = !playing;
    if (!playing) { playing = true; lastQ = -1; lastBi = -1; }
    ClipCfg& c = clips[t][slot];
    if (c.type == 0) {
        if (R.recState == 2 && R.recSlot == slot) { R.queued = -3; R.qNow = false; return; }       // остановить запись
        if (T.arm && T.type == TT_AUDIO && T.recBuf && R.recState == 0) { R.queued = slot; R.qRec = true; R.qAlt = false; R.qNow = wasStopped; R.recSlot = slot; R.recState = 1; return; }
        queueStop(t);
        return;
    }
    if (R.queued == slot && R.playing != slot && !alt && !rec) { R.queued = -1; R.held = false; return; }
    if (R.playing == slot && c.launchMode == LM_TOGGLE && !alt) { queueStop(t); return; }
    R.queued = slot; R.qAlt = alt; R.qRec = rec; R.qNow = alt || wasStopped; R.held = true;
}

void Engine::doRelease(int t, int slot) {
    if (t < 0 || t >= MAX_TRACKS || !trk[t].exists || slot < 0 || slot >= MAX_SCENES) return;
    TrackRT& R = rt[t]; ClipCfg& c = clips[t][slot];
    R.held = false;
    if (R.queued == slot && R.playing != slot && c.launchMode == LM_GATE) { R.queued = -1; return; }   // отпустили до старта
    if (R.playing != slot) return;
    int act = c.releaseAct;
    if (act == REL_NONE && c.launchMode == LM_GATE) act = REL_STOP;
    if (act == REL_NONE && R.altLaunched) act = REL_RETURN;
    bool imm = R.altLaunched;
    switch (act) {
        case REL_STOP: if (imm) stopNow(t); else queueStop(t); break;
        case REL_RETURN: if (R.prev >= 0 && clips[t][R.prev].type != 0) { int p = R.prev; R.prev = -1; startClip(t, p, LG_SYNCED); } else if (imm) stopNow(t); else queueStop(t); break;
        case REL_NEXT: case REL_PREV: { int tg = pickTarget(t, slot, act == REL_NEXT ? ACT_NEXT : ACT_PREV); if (tg >= 0) { R.queued = tg; R.qNow = imm; R.qAlt = false; } break; }
    }
    R.altLaunched = false;
}

void Engine::startClip(int t, int slot, int legato) {
    TrackRT& R = rt[t]; ClipCfg& c = clips[t][slot];
    if (c.type == 0) return;
    releaseMidi(t);
    double endB = clipEndBeat(c), stB = std::min<double>(std::max(0.f, c.startBeat), std::max(0.0, endB - 0.0625));
    double lsB = std::min<double>(std::max(0.f, c.loopStart), std::max(0.0, endB - 0.0625));
    double spanB = std::max(0.0625, endB - lsB);
    double nb = stB;
    if (legato == LG_CONTINUE || legato == LG_SYNCED) {
        double phaseB = (R.playing >= 0) ? std::max(0.0, R.clipBeat - std::max(0.f, clips[t][R.playing].startBeat)) : beat;
        nb = (phaseB < (endB - stB)) ? (stB + phaseB) : (lsB + std::fmod(phaseB - (endB - stB), spanB));
    }
    R.playing = slot; R.clipBeat = nb; R.loops = 0; R.xfN = 0; R.rdPos = -1.0;
    if (arrRec && playing) arrEmit(t, slot, beat);
    bool hadAudio = std::fabs(R.tailL) > 1e-6f || std::fabs(R.tailR) > 1e-6f;
    R.fadeIn = (legato == LG_OFF && hadAudio) ? 0.f : 1.f;
    R.fiG = (legato == LG_OFF && c.type == 1 && c.fadeInMs > 0.f) ? 0.f : 1.f;   // линейный Fade In клипа
    R.ws = warp::State();
    if (c.type == 2) { for (int i = 0; i < 128; i++) { R.noteHeld[i] = false; R.noteOff[i] = 0.f; } }
}

void Engine::stopNow(int t) {
    TrackRT& R = rt[t];
    releaseMidi(t);
    if (arrRec && R.playing >= 0) arrEmit(t, -1, beat);
    R.playing = -1; R.queued = -1; R.loops = 0; R.held = false; R.altLaunched = false; R.rdPos = -1.0;
    R.qAlt = R.qRec = R.qNow = false;
    if (R.recState == 1) R.recState = 0;
}

void Engine::releaseMidi(int t) {
    TrackRT& R = rt[t]; Track& T = trk[t];
    if (!T.inst) return;
    for (int i = 0; i < 128; i++) if (R.noteHeld[i]) { emitNoteOff(t, i); R.noteHeld[i] = false; }
}

int Engine::pickTarget(int t, int cur, int act) {
    int idx[MAX_SCENES], n = 0;
    for (int s = 0; s < MAX_SCENES; s++) if (clips[t][s].type != 0) idx[n++] = s;
    if (n == 0) return -1;
    int pos = 0; for (int i = 0; i < n; i++) if (idx[i] == cur) pos = i;
    switch (act) {
        case ACT_NEXT: return idx[(pos + 1) % n];
        case ACT_PREV: return idx[(pos + n - 1) % n];
        case ACT_FIRST: return idx[0];
        case ACT_LAST: return idx[n - 1];
        case ACT_ANY: return idx[(int)(rng.uni() * n) % n];
        case ACT_OTHER: if (n == 1) return idx[0]; { int k = (int)(rng.uni() * (n - 1)) % (n - 1); return idx[k >= pos ? k + 1 : k]; }
        default: return cur;
    }
}

// конец петли клипа. true = воспроизведение продолжается (тот же или новый клип)
bool Engine::handleWrap(int t) {
    TrackRT& R = rt[t]; ClipCfg& c = clips[t][R.playing];
    R.loops++;
    int act = ACT_NONE;
    if ((c.actA || c.actB) && R.loops >= c.repeats) act = (rng.uni() * 100.f < (float)c.chance) ? c.actA : c.actB;
    if (act == ACT_STOP) { stopNow(t); return false; }
    if (act != ACT_NONE) {
        int tg = pickTarget(t, R.playing, act);
        if (act == ACT_AGAIN || tg == R.playing) { R.loops = 0; }
        else if (tg >= 0) { startClip(t, tg, LG_OFF); R.fadeIn = 1.f; return true; }
    }
    if (!c.loop) { stopNow(t); return false; }
    double len = clipEndBeat(c);   // конец петли: Loop End внутри клипа или конец клипа
    const double ls = (!c.reverse) ? std::min<double>(std::max(0.f, c.loopStart), std::max(0.0, len - 0.0625)) : 0.0;   // Loop Start: возврат в точку петли
    const double span = std::max(0.0625, len - ls); double x = R.clipBeat - ls;
    if (x >= span - 1e-9) { x -= span * std::floor((x + 1e-9) / span); if (x < 0.0) x = 0.0; }   // допуск: позиция чуть меньше конца (ошибка округления) тоже считается концом петли
    R.clipBeat = ls + x;
    return true;
}

void Engine::launchScene(int s, bool immediate, const bool* mask) {
    if (s < 0 || s >= MAX_SCENES) return;
    if (sceneBpm[s] > 20.f) bpm = sceneBpm[s];
    for (int t = 0; t < MAX_TRACKS; t++) {
        if (!trk[t].exists || trk[t].type == TT_GROUP) continue;
        if (mask && !mask[t]) continue;
        if (clips[t][s].type != 0) {
            if (immediate) startClip(t, s, LG_OFF); else doLaunch(t, s, false, false);
        } else if (emptyStop) {
            if (immediate) stopNow(t); else queueStop(t);
        }
    }
}

void Engine::fireQuant(long long q) {
    for (int t = 0; t < MAX_TRACKS; t++) {
        if (!trk[t].exists) continue;
        TrackRT& R = rt[t];
        if (R.queued != -1) {
            int qd = R.queued, u = unitFor(t, qd < 0);
            bool go = R.qNow || u == 0 || (q >= 0 && (q % u) == 0);
            if (!go) continue;
            if (qd == -2) stopNow(t);
            else if (qd == -3) finalizeRec(t);
            else if (qd >= 0 && qd < MAX_SCENES) {
                ClipCfg& c = clips[t][qd];
                if (R.qRec && c.type == 0 && R.recState == 1) {
                    stopNow(t); R.recState = 2; R.recSlot = qd; R.recPos = 0; R.recBeats = 0; R.recBpm = bpm;
                } else if (c.type != 0) {
                    int lg = R.qAlt ? LG_SYNCED : c.legato;
                    if (R.qAlt && R.playing >= 0 && R.playing != qd) R.prev = R.playing;
                    bool alt = R.qAlt; bool rec = R.qRec;
                    startClip(t, qd, lg); R.altLaunched = alt;
                    if (c.type == 2 && rec) R.midiRec = true;
                }
            }
            R.queued = -1; R.qAlt = R.qRec = R.qNow = false;
        } else if (R.held && R.playing >= 0 && clips[t][R.playing].launchMode == LM_REPEAT && q >= 0) {
            uint8_t cq = clips[t][R.playing].launchQ;
            int u = (cq != 255) ? Q_UNITS[std::min<int>(cq, 8)] : unitFor(t, true);
            if (u > 0 && (q % u) == 0) startClip(t, R.playing, LG_OFF);
        }
    }
}

void Engine::finalizeRec(int t) {
    TrackRT& R = rt[t]; Track& T = trk[t];
    int slot = R.recSlot;
    if (R.recState == 0 || !T.recBuf || slot < 0 || slot >= MAX_SCENES || R.recPos < SR / 20) { R.recState = 0; return; }
    double beatsRec = R.recBeats, len;
    if (globalQ >= 3) len = std::max(1.0, std::round(beatsRec)); else len = std::max(1.0, std::round(beatsRec * 4.0) / 4.0);
    ClipCfg nc; nc.type = 1; nc.sample = T.recBuf; nc.lenBeats = (float)len; nc.srcBpm = (float)(60.0 * len * SR / std::max(1, R.recPos));
    nc.sample->frames = R.recPos; nc.warpMode = WM_COMPLEX;
    T.recBuf = nullptr;
    retire(1, clips[t][slot].sample); retire(2, clips[t][slot].notes); retire(21, clips[t][slot].seq); retire(20, clips[t][slot].env); clips[t][slot].env = nullptr;
    clips[t][slot] = nc;
    R.recState = 0; clipRev++;
    startClip(t, slot, LG_OFF); R.fadeIn = 1.f;
}

// ------------------------------------------------------------------ MIDI live
void Engine::midiNoteOn(int t, int pitch, int vel) {
    TrackRT& R = rt[t];
    if (R.playing < 0) return;
    ClipCfg& c = clips[t][R.playing];
    if (c.type != 2 || !c.notes) return;
    double L = std::max(0.25f, c.lenBeats), pos = std::fmod(R.clipBeat, L), q = pos;
    if (recQuant) { q = std::round(pos * 4.0) / 4.0; if (q > pos) q = pos; if (q >= L) q = 0; }
    int cnt = c.notes->count.load();
    if (cnt >= MAX_NOTES) return;
    float st = (float)(q + c.startBeat);
    int idx = cnt;
    while (idx > 0 && c.notes->n[idx - 1].start > st + 1e-5f) idx--;
    for (int i = cnt; i > idx; i--) c.notes->n[i] = c.notes->n[i - 1];
    for (int k = 0; k < 128; k++) if (R.recIdx[k] >= idx) R.recIdx[k]++;
    c.notes->n[idx] = NoteEv{st, 0.25f, (uint8_t)pitch, (uint8_t)std::max(1, std::min(127, vel))};
    R.recIdx[pitch] = idx;
    c.notes->count.store(cnt + 1, std::memory_order_release);
}

void Engine::midiNoteOff(int t, int pitch) {
    TrackRT& R = rt[t];
    if (trk[t].inst) emitNoteOff(t, pitch);
    int idx = R.recIdx[pitch];
    if (idx >= 0 && R.playing >= 0) {
        ClipCfg& c = clips[t][R.playing];
        if (c.type == 2 && c.notes && idx < c.notes->count.load()) {
            double L = std::max(0.25f, c.lenBeats), pos = std::fmod(R.clipBeat, L);
            double len = pos + c.startBeat - c.notes->n[idx].start; if (len < 0) len += L;
            c.notes->n[idx].len = (float)std::max(0.0625, len);
        }
    }
    R.recIdx[pitch] = -1;
}

// ------------------------------------------------------------------ главный цикл
void Engine::process(float* out, int frames, const float* in, int inCh) {
    if (!out || frames <= 0) return;   // защита от пустого/нулевого буфера (beta44: SIGSEGV в desktop-колбэке)
    streamTick.fetch_add(1, std::memory_order_relaxed);
    enableFlushToZero();   // вызывается из аудио-потока: субнормальные числа -> 0
    if (offline.load()) { std::memset(out, 0, sizeof(float) * 2 * frames); return; }
    busy.store(true);
    if (offline.load()) { busy.store(false); std::memset(out, 0, sizeof(float) * 2 * frames); return; }
    auto t0 = std::chrono::steady_clock::now();
    runFrames(out, frames, in, inCh);
    scrubOutput(out, frames);
    double el = std::chrono::duration<double>(std::chrono::steady_clock::now() - t0).count();
    float load = (float)(el / (frames / (double)SR));
    cpu.store(cpu.load() * 0.9f + load * 0.1f);
    if (load > cpuPeak.load(std::memory_order_relaxed)) cpuPeak.store(load, std::memory_order_relaxed);
    if (load > 0.7f) slowCalls.fetch_add(1, std::memory_order_relaxed);
    lastFrames.store(frames, std::memory_order_relaxed);
    busy.store(false);
}

/** Последняя линия защиты выхода (аудио-поток, без аллокаций): NaN/Inf в обратной связи фильтров, ревербератора или дилея
 *  остаются там навсегда и дают тишину или шум. Находим их, обнуляем блок и сбрасываем состояние эффектов.
 *  Остальное жёстко ограничивается диапазоном [-1, 1], чтобы драйвер не получил перегруженный сигнал. */
void Engine::scrubOutput(float* out, int frames) {
    bool bad = false;
    for (int i = 0, n = frames * 2; i < n; i++) {
        float v = out[i];
        if (!(v == v) || v > 1e6f || v < -1e6f) { bad = true; break; }
        out[i] = v > 1.f ? 1.f : (v < -1.f ? -1.f : v);
    }
    if (bad) {
        std::memset(out, 0, sizeof(float) * 2 * frames);
        resetAllFx();
        scrubCount.fetch_add(1, std::memory_order_relaxed);
    }
}

void Engine::runFrames(float* out, int frames, const float* in, int inCh) {
    Cmd cm;
    while (cmds.pop(cm)) applyCmd(cm);
    if (orderDirty) rebuildOrder();
    int done = 0;
    float inL[CHUNK], inR[CHUNK], oL[CHUNK], oR[CHUNK];
    while (done < frames) {
        int n = std::min(CHUNK, frames - done);
        if (playing) {
            double fpb = 60.0 * SR / bpm, pos = beat * 4.0, frac = pos - std::floor(pos + 1e-9);
            double toNext = frac < 1e-9 ? 1.0 : 1.0 - frac;
            int fr = (int)std::ceil(toNext * 0.25 * fpb - 1e-6); if (fr < 1) fr = 1;
            n = std::min(n, fr);
        }
        for (int i = 0; i < n; i++) {
            if (in && inCh >= 1) { inL[i] = in[(done + i) * inCh]; inR[i] = inCh >= 2 ? in[(done + i) * inCh + 1] : inL[i]; }
            else inL[i] = inR[i] = 0.f;
        }
        if (in) { float pk = 0; for (int i = 0; i < n; i++) pk = std::max(pk, std::fabs(inL[i])); if (pk > inPeak.load()) inPeak.store(pk); }
        processChunk(n, inL, inR, oL, oR);
        if (out) for (int i = 0; i < n; i++) { out[(done + i) * 2] = oL[i]; out[(done + i) * 2 + 1] = oR[i]; }
        if (capOut) {
            if ((capTrack >= 0 || renderRetBus > 0) && !renderWithMasterFx) for (int i = 0; i < n; i++) { capOut[(done + i) * 2] = capBufL[i]; capOut[(done + i) * 2 + 1] = capBufR[i]; }
            else for (int i = 0; i < n; i++) { capOut[(done + i) * 2] = oL[i]; capOut[(done + i) * 2 + 1] = oR[i]; }
        }
        done += n;
    }
}

void Engine::processChunk(int n, const float* inL, const float* inR, float* outL, float* outR) {
    bool off = offline.load(); capClock += (double)n / SR;
    if (playing && loopOn && !off && (arrOn || arrRec) && beat >= (double)loopE - 1e-7) {   // зацикливание выделения: чанк не пересекает границу, т.к. loopE кратен 1/4 доли
        beat = (double)loopS + (beat - (double)loopE); lastQ = -1; lastBi = -1; arrPrev = -1.0; punchPrev = -1.0;
        for (int t = 0; t < MAX_TRACKS; t++) if (trk[t].exists) stopNow(t);
    }
    if (playing && sec && secOn) { double b1s = beat + (double)n * bpm / (60.0 * SR); sectionStep(beat, b1s); }
    if (playing && arrRec && punchOn) punchStep(beat, beat + (double)n * bpm / (60.0 * SR));
    if (playing && arr && arrOn && !arrRec) { double b1 = beat + (double)n * bpm / (60.0 * SR); arrangementStep(beat, b1); applyAutomation(beat); }
    if (playing) {
        stepSceneFollow();
        long long q = (long long)std::floor(beat * 4.0 + 1e-6);
        bool cross = q != lastQ; lastQ = q;
        fireQuant(cross ? q : -1);
        long long bi = (long long)std::floor(beat + 1e-6);
        if (bi != lastBi) { lastBi = bi; if (metroOn && !off) { clickEnv = 1.f; clickPh = 0.f; clickHz = (bi % 4 == 0) ? 1600.f : 1000.f; } }
    }
    for (int i = 0; i < nOrder; i++) { int t = order[i]; std::memset(tbL[t], 0, sizeof(float) * n); std::memset(tbR[t], 0, sizeof(float) * n); }
    for (int k = 0; k < 2; k++) { std::memset(retL[k], 0, sizeof(float) * n); std::memset(retR[k], 0, sizeof(float) * n); }
    std::memset(mixL, 0, sizeof(float) * n); std::memset(mixR, 0, sizeof(float) * n);
    for (int i = 0; i < nOrder; i++) updateMods(order[i], n);
    for (int k = 0; k < 2; k++) for (int t = 0; t < MAX_TRACKS; t++) scNeed[k][t] = false;
    for (int i = 0; i < nOrder; i++) { const Track& Tq = trk[order[i]]; for (int s = 0; s < FX_SLOTS; s++) if (Tq.fx[s] && Tq.fxOn[s]) { int pp = 0, src = fxSidechainSrc(Tq.fx[s], &pp); if (src >= 0 && src != order[i]) scNeed[pp][src] = true; } }
    computeAudible(); recalcPdc();
    const int scSrc = scopeSource.load(std::memory_order_relaxed); const bool scOn = analyzerOn.load(std::memory_order_relaxed);
    if (scSrc != scopeLast) { scopeLast = scSrc; if (scSrc >= 0) { for (int k = 0; k < SCOPE_N; k++) scopeRing[0][k] = scopeRing[1][k] = 0.f; } }
    for (int i = 0; i < nOrder; i++) {
        int t = order[i]; if (renderMaskOn && !renderMask[t]) continue;
        const Track& T = trk[t]; TrackRT& R = rt[t];
        if (T.type != TT_GROUP && t != capTrack) {   // обрабатываем только активные дорожки
            bool act = R.playing >= 0 || R.queued >= 0 || R.recState != 0 || R.midiRec || R.envF > 1e-5f || T.hx.busy() ||
                       (T.type == TT_AUDIO && (T.monitor == 0 || (T.monitor == 1 && T.arm))) || T.inSrc >= 0 || T.outDst >= 0;
            if (act) R.idle = 0; else if (R.idle < IDLE_CHUNKS) R.idle++; else {
                for (int k = 0; k < 2; k++) if (scNeed[k][t]) { std::memset(scBuf[k][0][t], 0, sizeof(float) * CHUNK); std::memset(scBuf[k][1][t], 0, sizeof(float) * CHUNK); }
                if (scOn && t == scSrc) scopePush(nullptr, nullptr, n);
                continue;
            }
        }
        processTrack(t, n, inL, inR);
    }

    bool skipRet = renderMaskOn && capTrack >= 0 && !renderWithMasterFx;
    if (!skipRet) {
        double relSc = (playing && activeScene >= 0) ? std::max(0.0, beat - sceneStartBeat) : 0.0;
        float gA = faderToGain(retVol[0]) * evalRetEnv(0, activeScene, relSc);
        float gB = faderToGain(retVol[1]) * evalRetEnv(1, activeScene, relSc);
        reverb.room = 0.6f + retP[0][0] * 0.38f; reverb.damp = retP[0][1] * 0.8f; reverb.width = retP[0][2];
        float dt = DLY_BEATS[pick(retP[1][0], 7)] * (float)(60.0 * SR / bpm);
        float fb = retP[1][1] * 0.92f, tone = 0.05f + retP[1][2] * 0.9f;
        float pa = 0, pb = 0, qa = 0, qb = 0;
        float sAB = retSend[0] * retSend[0];
        for (int i = 0; i < n; i++) {
            float a, b, c, d;
            reverb.proc(retL[0][i], retR[0][i], a, b);
            float inBL = retL[1][i] + a * sAB, inBR = retR[1][i] + b * sAB;
            pingpong.proc(inBL, inBR, dt, fb, tone, 1.f, c, d);
            a *= gA; b *= gA; c *= gB; d *= gB;
            if (renderRetBus == 1) { capBufL[i] = a; capBufR[i] = b; mixL[i] = a; mixR[i] = b; }
            else if (renderRetBus == 2) { capBufL[i] = c; capBufR[i] = d; mixL[i] = c; mixR[i] = d; }
            else { mixL[i] += a + c; mixR[i] += b + d; }
            pa = std::max(pa, std::fabs(a)); pb = std::max(pb, std::fabs(b)); qa = std::max(qa, std::fabs(c)); qb = std::max(qb, std::fabs(d));
        }
        mtrR[0] = std::max(mtrR[0].load(), pa); mtrR[1] = std::max(mtrR[1].load(), pb);
        mtrR[2] = std::max(mtrR[2].load(), qa); mtrR[3] = std::max(mtrR[3].load(), qb);
    }
    float mg = faderToGain(masterVol), pl = 0, pr = 0;
    for (int i = 0; i < n; i++) {
        float l = mixL[i] * mg, r = mixR[i] * mg;
        if (clickEnv > 0.0005f && !off) {
            float cs = std::sin(TWO_PI_F * clickPh) * clickEnv * metroVol * 0.5f; clickPh += clickHz / SR; if (clickPh >= 1.f) clickPh -= 1.f;
            clickEnv *= 0.9985f; l += cs; r += cs;
        }
        outL[i] = l; outR[i] = r;
    }
    if (clipOn) mclp.process(outL, outR, n);     // Master Clipper (перед лимитером)
    if (limOn) mlm.process(outL, outR, n);       // Master Limiter: lookahead brickwall + True Peak
    else for (int i = 0; i < n; i++) { outL[i] = clampf(outL[i], -1.f, 1.f); outR[i] = clampf(outR[i], -1.f, 1.f); }
    for (int i = 0; i < n; i++) {
        float l = outL[i], r = outR[i];
        pl = std::max(pl, std::fabs(l)); pr = std::max(pr, std::fabs(r));
    }
    if (!off && analyzerOn.load(std::memory_order_relaxed)) an.push(outL, outR, n);
    mtrM[0] = std::max(mtrM[0].load(), pl); mtrM[1] = std::max(mtrM[1].load(), pr);
    if (playing) beat += (double)n * bpm / (60.0 * SR);
}

// ------------------------------------------------------------------ UI-хелперы
void Engine::snapshot(float* o) {
    drainRetired();
    for (int i = 0; i < SNAP_SIZE; i++) o[i] = 0.f;
    o[0] = (float)beat; o[1] = (float)bpm; o[2] = playing ? 1.f : 0.f; o[3] = metroOn ? 1.f : 0.f;
    o[4] = mtrM[0].exchange(0.f); o[5] = mtrM[1].exchange(0.f);
    for (int i = 0; i < 4; i++) o[6 + i] = mtrR[i].exchange(0.f);
    o[10] = (float)clipRev.load(); o[11] = progress.load(); o[12] = cpu.load(); o[13] = (float)sceneCount; o[14] = (float)globalQ; o[15] = inPeak.exchange(0.f);
    for (int t = 0; t < MAX_TRACKS; t++) {
        float* p = o + SNAP_HDR + t * SNAP_TRK; const TrackRT& R = rt[t];
        p[0] = mtr[t][0].exchange(0.f); p[1] = mtr[t][1].exchange(0.f);
        p[2] = (float)R.playing; p[3] = (float)R.queued;
        float pr = 0.f; if (R.playing >= 0) { float L = std::max(0.25f, clips[t][R.playing].lenBeats); pr = (float)(std::fmod(R.clipBeat, (double)L) / L); }
        p[4] = pr;
        p[5] = (float)R.recState + (trk[t].recBuf ? 10.f : 0.f) + (R.midiRec ? 20.f : 0.f);
        p[6] = R.recState ? (float)R.recSlot : -1.f; p[7] = trk[t].mod[0].out;
        p[8] = (float)R.loops;   // число завершённых проходов петли (для счётчика ×N в Session)
    }
}

bool Engine::putClipEnv(int t, int s, const float* d, int n) {
    if (t < 0 || t >= MAX_TRACKS || s < 0 || s >= MAX_SCENES) return false;
    cenv::Set* set = nullptr;
    if (d && n >= 1 && (int)d[0] > 0) {
        set = new cenv::Set(); int pos = 1, nl = std::min(cenv::MAX_LANES, (int)d[0]);
        for (int i = 0; i < nl; i++) {
            if (pos + 6 > n) break;
            cenv::Lane& L = set->l[set->n];
            L.target = (uint8_t)std::max(0.f, std::min(8.f, d[pos])); L.slot = (uint8_t)std::max(0.f, std::min(3.f, d[pos + 1])); L.param = (uint8_t)std::max(0.f, std::min(15.f, d[pos + 2]));
            L.linked = d[pos + 3] > 0.5f ? 1 : 0; L.loopLen = std::max(0.25f, d[pos + 4]);
            int np = std::max(0, std::min(cenv::MAX_PTS, (int)d[pos + 5])); pos += 6;
            if (pos + np * 3 > n) np = std::max(0, (n - pos) / 3);
            float last = -1e9f; int k = 0;
            for (int j = 0; j < np; j++) {
                float b = std::max(d[pos + j * 3], last); last = b;   // доли по возрастанию
                L.p[k++] = { b, std::max(-48.f, std::min(48.f, d[pos + j * 3 + 1])), std::max(-1.f, std::min(1.f, d[pos + j * 3 + 2])) };
            }
            pos += np * 3; L.n = (uint8_t)k;
            if (L.target != cenv::T_NONE && L.n) set->n++;
        }
        if (set->n == 0) { delete set; set = nullptr; }
    }
    cmd(OP_CLIP_ENV_PUT, t, s, 0, 0, 0, set); return true;
}

ClipCfg* Engine::newCfgFrom(int t, int s) {
    ClipCfg* n = new ClipCfg(clips[t][s]);
    if (n->sample) n->sample->refs++;
    if (n->env) n->env = new cenv::Set(*n->env);
    if (n->seq) n->seq = new stq::Seq(*n->seq);
    if (n->notes) {
        NoteList* nl = new NoteList(); int cnt = std::min(MAX_NOTES, n->notes->count.load());
        std::memcpy(nl->n, n->notes->n, sizeof(NoteEv) * cnt); nl->count.store(cnt); n->notes = nl;
    }
    return n;
}

static SampleData* makeSample(const float* in, int frames, int ch, int rate) {
    if (frames < 4 || ch < 1) return nullptr;
    double ratio = (double)rate / SR; int outN = rate == SR ? frames : (int)std::floor(frames / ratio);
    SampleData* sd = new SampleData(outN, ch >= 2);
    auto at = [&](int i, int c) { i = std::max(0, std::min(frames - 1, i)); return in[i * ch + c]; };
    for (int i = 0; i < outN; i++) {
        if (rate == SR) { sd->l[i] = at(i, 0); if (ch >= 2) sd->r[i] = at(i, 1); continue; }
        double pos = i * ratio; int i0 = (int)pos; float t = (float)(pos - i0);
        sd->l[i] = hermite(at(i0 - 1, 0), at(i0, 0), at(i0 + 1, 0), at(i0 + 2, 0), t);
        if (ch >= 2) sd->r[i] = hermite(at(i0 - 1, 1), at(i0, 1), at(i0 + 1, 1), at(i0 + 2, 1), t);
    }
    return sd;
}

// Транзиенты исходника (кадры). Секция Beats возвращает фазу окна WSOLA на каждую атаку.
static void findTransients(const SampleData* sd, double framesPerBeat, float sens, TrSet& out) {
    std::vector<int> v = slicer::slice(sd->l, sd->r == sd->l ? nullptr : sd->r, sd->frames, SR, slicer::TRANSIENT, 0, (float)framesPerBeat, sens);
    slicer::refine(sd->l, sd->r == sd->l ? nullptr : sd->r, sd->frames, v);
    out.n = std::min(64, (int)v.size()); for (int i = 0; i < out.n; i++) out.p[i] = (float)v[i];
}
bool Engine::setClipStream(int t, int s, const char* pathL, const char* pathR, int frames, float bars) {
    if (t < 0 || t >= MAX_TRACKS || s < 0 || s >= MAX_SCENES) return false;
    SampleData* sd = makeMappedSample(pathL, pathR, frames); if (!sd) return false;
    stream.tick = &streamTick; stream.add(sd);
    ClipCfg* cfg = new ClipCfg(); cfg->type = 1; cfg->sample = sd;
    double sec = sd->frames / (double)SR;
    double b = bars > 0.f ? bars : std::max(1.0, std::round((sec * bpm / 60.0) / 4.0));
    cfg->lenBeats = (float)(b * 4.0); cfg->srcBpm = (float)(60.0 * cfg->lenBeats / sec); cfg->nTr = 0;   // транзиенты для потоковых клипов не ищем (не читаем весь файл)
    cmd(OP_CLIP_PUT, t, s, 0, 0, 0, cfg);
    return true;
}
bool Engine::setClipAudio(int t, int s, const float* in, int frames, int ch, int rate, float bars) {
    if (t < 0 || t >= MAX_TRACKS || s < 0 || s >= MAX_SCENES) return false;
    SampleData* sd = makeSample(in, frames, ch, rate);
    if (!sd) return false;
    ClipCfg* cfg = new ClipCfg();
    cfg->type = 1; cfg->sample = sd;
    double sec = sd->frames / (double)SR, b;
    if (bars > 0.f) b = bars;
    else if (sec > 30.0) b = std::max(1.0, std::round((sec * bpm / 60.0) / 4.0));   // длинные треки и акапеллы: реальная длина в тактах по BPM проекта, без потолка в 16 тактов
    else {
        static const double C[5] = {1, 2, 4, 8, 16}; double est = sec / 2.0, best = 1e9; b = 1;
        for (double cand : C) { double d = std::fabs(std::log(std::max(est, 1e-3) / cand)); if (d < best) { best = d; b = cand; } }
    }
    cfg->lenBeats = (float)(b * 4.0); cfg->srcBpm = (float)(60.0 * cfg->lenBeats / sec);
    { TrSet ts; findTransients(sd, 60.0 * SR / std::max(20.f, cfg->srcBpm), 0.5f, ts); cfg->nTr = (uint8_t)ts.n; for (int i = 0; i < ts.n; i++) cfg->tr[i] = ts.p[i]; }
    cmd(OP_CLIP_PUT, t, s, 0, 0, 0, cfg);
    return true;
}

// Копия области исходника [a, a+L) кадров, недостающее дополняется тишиной; copies раз подряд.
static SampleData* regionCopy(const SampleData* sd, long a, long L, int copies) {
    SampleData* o = new SampleData((int)(L * copies), sd->r != sd->l);
    for (int c = 0; c < copies; c++) for (long i = 0; i < L; i++) {
        long k = a + i; float vl = (k >= 0 && k < sd->frames) ? sd->l[k] : 0.f, vr = (k >= 0 && k < sd->frames) ? sd->r[k] : 0.f;
        o->l[c * L + i] = vl; if (o->r != o->l) o->r[c * L + i] = vr;
    }
    return o;
}
bool Engine::swapClips(int t, int s, int t2, int s2) {
    auto ok = [](int a, int b) { return a >= 0 && a < MAX_TRACKS && b >= 0 && b < MAX_SCENES; };
    if (!ok(t, s) || !ok(t2, s2) || (t == t2 && s == s2)) return false;
    ClipCfg* a = newCfgFrom(t, s); ClipCfg* b = newCfgFrom(t2, s2);
    cmd(OP_CLIP_PUT, t2, s2, 0, 0, 0, a); cmd(OP_CLIP_PUT, t, s, 0, 0, 0, b); return true;
}
bool Engine::cropClip(int t, int s) {
    if (t < 0 || t >= MAX_TRACKS || s < 0 || s >= MAX_SCENES) return false;
    const ClipCfg& c0 = clips[t][s];
    if (c0.type == 2 && c0.notes) {   // MIDI: оставляем ноты, начинающиеся в Start..Start+Length, сдвигаем к 0 и укорачиваем выступающие за конец
        ClipCfg* n = newCfgFrom(t, s); if (!n || !n->notes) { delete n; return false; }
        const float a0 = c0.startBeat, L0 = std::max(0.25f, c0.lenBeats); int cnt = n->notes->count.load(), out = 0;
        for (int i = 0; i < cnt; i++) {
            NoteEv e = n->notes->n[i]; if (e.start < a0 - 1e-4f || e.start >= a0 + L0 - 1e-4f) continue;
            e.start -= a0; e.len = std::max(0.0625f, std::min(e.len, L0 - e.start)); n->notes->n[out++] = e;
        }
        n->notes->count.store(out); n->startBeat = 0.f; n->lenBeats = L0; cmd(OP_CLIP_PUT, t, s, 0, 0, 0, n); return true;
    }
    const ClipCfg& c = clips[t][s]; if (c.type != 1 || !c.sample) return false;
    double fpb = 60.0 * SR / std::max(20.f, c.srcBpm); long a = std::lround(c.startBeat * fpb), L = std::lround(c.lenBeats * fpb); if (L < 64) return false;
    SampleData* sd = regionCopy(c.sample, a, L, 1); ClipCfg* n = newCfgFrom(t, s);
    sampleRelease(n->sample); n->sample = sd; n->startBeat = 0.f; n->nMk = 0;
    { TrSet ts; findTransients(sd, fpb, 0.5f, ts); n->nTr = (uint8_t)ts.n; for (int i = 0; i < ts.n; i++) n->tr[i] = ts.p[i]; }
    cmd(OP_CLIP_PUT, t, s, 0, 0, 0, n); return true;
}
bool Engine::duplicateLoop(int t, int s) {
    if (t < 0 || t >= MAX_TRACKS || s < 0 || s >= MAX_SCENES) return false;
    const ClipCfg& c = clips[t][s]; if (c.type == 0 || c.lenBeats * 2.f > 4096.f) return false;
    ClipCfg* n = newCfgFrom(t, s);
    if (c.type == 1 && c.sample) {
        double fpb = 60.0 * SR / std::max(20.f, c.srcBpm); long a = std::lround(c.startBeat * fpb), L = std::lround(c.lenBeats * fpb); if (L < 64) { delete n; return false; }
        SampleData* sd = regionCopy(c.sample, a, L, 2); sampleRelease(n->sample); n->sample = sd; n->startBeat = 0.f; n->nMk = 0;
        TrSet ts; findTransients(sd, fpb, 0.5f, ts); n->nTr = (uint8_t)ts.n; for (int i = 0; i < ts.n; i++) n->tr[i] = ts.p[i];
    } else if (c.type == 2 && n->notes) {
        const float a0 = c.startBeat, len = c.lenBeats; int cnt = n->notes->count.load(), out = 0;
        std::vector<NoteEv> reg; for (int i = 0; i < cnt; i++) { NoteEv e = n->notes->n[i]; if (e.start < a0 - 1e-4f || e.start >= a0 + len - 1e-4f) continue; e.start -= a0; e.len = std::min(e.len, len - e.start); reg.push_back(e); }
        for (const NoteEv& e : reg) if (out < MAX_NOTES) n->notes->n[out++] = e;
        for (NoteEv e : reg) if (out < MAX_NOTES) { e.start += len; n->notes->n[out++] = e; }
        n->notes->count.store(out); n->startBeat = 0.f;
    } else { delete n; return false; }
    n->lenBeats = c.lenBeats * 2.f; cmd(OP_CLIP_PUT, t, s, 0, 0, 0, n); return true;
}

bool Engine::detectTransients(int t, int s, float sens) {
    if (t < 0 || t >= MAX_TRACKS || s < 0 || s >= MAX_SCENES) return false;
    SampleData* sd = clips[t][s].sample; if (clips[t][s].type != 1 || !sd || sd->frames < 1024) return false;
    TrSet* ts = new TrSet(); findTransients(sd, 60.0 * SR / std::max(20.f, clips[t][s].srcBpm), sens, *ts);
    cmd(OP_CLIP_TR, t, s, 0, 0, 0, ts); return true;
}
int Engine::getTransients(int t, int s, float* out, int cap) {
    if (t < 0 || t >= MAX_TRACKS || s < 0 || s >= MAX_SCENES || clips[t][s].type != 1) return 0;
    int n = std::min((int)clips[t][s].nTr, cap); for (int i = 0; i < n; i++) out[i] = clips[t][s].tr[i]; return n;
}

bool Engine::setClipNotes(int t, int s, const float* d, int count, float lenBeats, int stride) {
    if (t < 0 || t >= MAX_TRACKS || s < 0 || s >= MAX_SCENES) return false;
    ClipCfg* cfg = new ClipCfg();
    if (clips[t][s].type == 2) { *cfg = clips[t][s]; cfg->sample = nullptr; cfg->notes = nullptr; cfg->seq = nullptr; if (cfg->env) cfg->env = new cenv::Set(*cfg->env); }
    cfg->type = 2; cfg->lenBeats = std::max(0.25f, lenBeats);
    NoteList* nl = new NoteList(); count = std::min(count, MAX_NOTES);
    const int st = (stride >= 9) ? 9 : ((stride >= 6) ? 6 : 4);
    for (int i = 0; i < count; i++) {
        uint8_t pr = (st >= 6) ? (uint8_t)std::max(0, std::min(100, (int)std::lround(d[i * st + 4]))) : 100;
        int8_t vr = (st >= 6) ? (int8_t)std::max(-127, std::min(127, (int)std::lround(d[i * st + 5]))) : 0;
        int8_t bd = (st >= 9) ? (int8_t)std::max(-24, std::min(24, (int)std::lround(d[i * st + 6]))) : 0;
        uint8_t sl = (st >= 9) ? (uint8_t)std::max(0, std::min(127, (int)std::lround(d[i * st + 7]))) : 64;
        uint8_t ps = (st >= 9) ? (uint8_t)std::max(0, std::min(127, (int)std::lround(d[i * st + 8]))) : 64;
        nl->n[i] = NoteEv{d[i * st], d[i * st + 1], (uint8_t)d[i * st + 2], (uint8_t)d[i * st + 3], pr, vr, bd, sl, ps};
    }
    std::sort(nl->n, nl->n + count, [](const NoteEv& a, const NoteEv& b) { return a.start < b.start; });
    nl->count.store(count); cfg->notes = nl;
    cmd(OP_CLIP_PUT, t, s, 0, 0, 0, cfg);
    return true;
}

bool Engine::seqPut(int t, int s, const float* packed, float lenBeats) {
    if (t < 0 || t >= MAX_TRACKS || s < 0 || s >= MAX_SCENES) return false;
    ClipCfg* cfg = new ClipCfg();
    if (clips[t][s].type == 2) { *cfg = clips[t][s]; cfg->sample = nullptr; cfg->notes = nullptr; cfg->seq = nullptr; if (clips[t][s].env) cfg->env = new cenv::Set(*clips[t][s].env); }
    cfg->type = 2; cfg->lenBeats = std::max(0.25f, std::min(512.f, lenBeats));
    cfg->notes = new NoteList(); cfg->seq = new stq::Seq();
    if (packed) stq::unpack(packed, *cfg->seq); else stq::defaultSeq(*cfg->seq);
    cmd(OP_CLIP_PUT, t, s, 0, 0, 0, cfg);
    return true;
}
bool Engine::seqFromNotes(int t, int s) {
    if (t < 0 || t >= MAX_TRACKS || s < 0 || s >= MAX_SCENES || clips[t][s].type != 2 || clips[t][s].seq || !clips[t][s].notes) return false;
    const NoteList* nl = clips[t][s].notes; int n = std::min(nl->count.load(), MAX_NOTES); std::vector<float> d(n * 4);
    const float st = clips[t][s].startBeat;
    for (int i = 0; i < n; i++) { d[i * 4] = nl->n[i].start - st; d[i * 4 + 1] = nl->n[i].len; d[i * 4 + 2] = nl->n[i].pitch; d[i * 4 + 3] = nl->n[i].vel; }
    std::vector<float> pk(stq::packedSize()); stq::Seq q; stq::fromNotes(d.data(), n, std::max(0.25f, clips[t][s].lenBeats), q); stq::pack(q, pk.data());
    return seqPut(t, s, pk.data(), clips[t][s].lenBeats);
}
bool Engine::seqToNotes(int t, int s) {
    if (t < 0 || t >= MAX_TRACKS || s < 0 || s >= MAX_SCENES || !clips[t][s].seq) return false;
    std::vector<float> d(MAX_NOTES * 4); const float len = std::max(0.25f, clips[t][s].lenBeats);
    int n = stq::toNotes(*clips[t][s].seq, len, d.data(), MAX_NOTES);
    return setClipNotes(t, s, d.data(), n, len);
}
int Engine::seqGet(int t, int s, float* out, int cap) {
    if (t < 0 || t >= MAX_TRACKS || s < 0 || s >= MAX_SCENES || !clips[t][s].seq || cap < stq::packedSize()) return 0;
    stq::pack(*clips[t][s].seq, out); return stq::packedSize();
}

int Engine::getNotes(int t, int s, float* out, int cap, int stride) {
    const int st = (stride >= 9) ? 9 : ((stride >= 6) ? 6 : 4);
    if (t >= 0 && t < MAX_TRACKS && s >= 0 && s < MAX_SCENES && clips[t][s].seq) {
        if (st == 4) return stq::toNotes(*clips[t][s].seq, std::max(0.25f, clips[t][s].lenBeats), out, std::min(MAX_NOTES, cap / 4));
        std::vector<float> tmp(MAX_NOTES * 4);
        int n = stq::toNotes(*clips[t][s].seq, std::max(0.25f, clips[t][s].lenBeats), tmp.data(), std::min(MAX_NOTES, cap / st));
        for (int i = 0; i < n; i++) {
            out[i * st] = tmp[i * 4]; out[i * st + 1] = tmp[i * 4 + 1]; out[i * st + 2] = tmp[i * 4 + 2]; out[i * st + 3] = tmp[i * 4 + 3];
            out[i * st + 4] = 100.f; out[i * st + 5] = 0.f;
            if (st == 9) { out[i * 9 + 6] = 0.f; out[i * 9 + 7] = 64.f; out[i * 9 + 8] = 64.f; }
        }
        return n;
    }
    if (t < 0 || t >= MAX_TRACKS || s < 0 || s >= MAX_SCENES || clips[t][s].type != 2 || !clips[t][s].notes) return 0;
    NoteList* nl = clips[t][s].notes; int n = std::min(nl->count.load(), cap / st);
    for (int i = 0; i < n; i++) {
        out[i * st] = nl->n[i].start; out[i * st + 1] = nl->n[i].len; out[i * st + 2] = nl->n[i].pitch; out[i * st + 3] = nl->n[i].vel;
        if (st >= 6) { out[i * st + 4] = (float)nl->n[i].prob; out[i * st + 5] = (float)nl->n[i].velRange; }
        if (st == 9) { out[i * 9 + 6] = (float)nl->n[i].bend; out[i * 9 + 7] = (float)nl->n[i].slide; out[i * 9 + 8] = (float)nl->n[i].press; }
    }
    return n;
}

bool Engine::getClipInfo(int t, int s, float* o) {
    if (t < 0 || t >= MAX_TRACKS || s < 0 || s >= MAX_SCENES) return false;
    const ClipCfg& c = clips[t][s];
    o[0] = c.type; o[1] = c.lenBeats; o[2] = c.srcBpm; o[3] = c.sample ? (float)c.sample->frames : 0.f; o[4] = c.startBeat;
    o[5] = c.notes ? (float)c.notes->count.load() : 0.f; o[6] = c.gainDb; o[7] = c.transpose;
    o[8] = c.warpMode; o[9] = c.launchMode; o[10] = c.legato; o[11] = c.launchQ; o[12] = c.actA; o[13] = c.actB; o[14] = c.chance; o[15] = c.repeats;
    o[16] = c.releaseAct; o[17] = c.loop ? 1.f : 0.f; o[18] = c.reverse ? 1.f : 0.f; o[19] = c.detune;
    o[20] = c.envShape; o[21] = c.envDepth; o[22] = c.loopStart; o[23] = c.fadeMs; o[24] = c.fadeInMs; o[25] = c.loopEnd;
    o[26] = c.beatsEnv; o[27] = c.beatsMode; o[28] = c.formants; o[29] = c.proEnv; o[30] = c.seq ? 1.f : 0.f; o[31] = c.seq ? (float)c.seq->nLanes : 0.f;
    return true;
}


bool Engine::getTrackCfg(int t, float* o) {
    for (int i = 0; i < 820; i++) o[i] = 0.f;
    if (t < 0 || t >= MAX_TRACKS) return false;
    const Track& T = trk[t];
    o[0] = T.exists ? 1.f : 0.f; o[1] = T.type; o[2] = (float)T.parent; o[3] = T.vol; o[4] = T.pan; o[5] = T.sendA; o[6] = T.sendB;
    o[7] = T.active ? 1.f : 0.f; o[8] = T.solo ? 1.f : 0.f; o[9] = T.xf; o[10] = T.arm ? 1.f : 0.f; o[11] = T.monitor;
    o[12] = T.stripType; o[13] = T.stripCut; o[14] = T.stripRes; o[15] = T.stripDrive;
    o[172] = T.frozen ? 1.f : 0.f; o[173] = T.delayMs; o[174] = T.sendPre[0] ? 1.f : 0.f; o[175] = T.sendPre[1] ? 1.f : 0.f; o[817] = (float)T.inSrc; o[818] = (float)T.outDst; o[819] = T.sendsOnly ? 1.f : 0.f;
    o[16] = T.inst ? (float)T.inst->type : -1.f;
    for (int s = 0; s < 4; s++) { o[17 + s] = T.fx[s] ? (float)T.fx[s]->type : -1.f; o[21 + s] = T.fxOn[s] ? 1.f : 0.f; }
    if (T.inst) for (int i = 0; i < 16; i++) o[25 + i] = T.inst->p[i];
    for (int s = 0; s < 4; s++) if (T.fx[s]) for (int i = 0; i < 8; i++) { o[41 + s * 8 + i] = T.fx[s]->p[i]; o[176 + s * 8 + i] = T.fx[s]->x[i]; }
    for (int s = 4; s < FX_SLOTS; s++) {
        int d = s - 4;
        o[208 + d] = T.fx[s] ? (float)T.fx[s]->type : -1.f;
        o[236 + d] = T.fxOn[s] ? 1.f : 0.f;
        if (T.fx[s]) for (int i = 0; i < 8; i++) {
            o[264 + d * 8 + i] = T.fx[s]->p[i];
            o[488 + d * 8 + i] = T.fx[s]->x[i];
        }
    }
    for (int s = 0; s < 4; s++) {
        const ModSlot& m = T.mod[s]; float* q = o + 80 + s * 13;
        q[0] = m.type; q[1] = m.rate; q[2] = m.shape; q[3] = m.sync; q[4] = m.value; for (int i = 0; i < 8; i++) q[5 + i] = m.steps[i];
    }
    for (int m = 0; m < 8; m++) o[720 + m] = T.mod[4 + m].value;
    o[808] = T.rackChains ? 1.f : 0.f; o[809] = T.chainSel; o[810] = (float)T.chSelIdx; o[811] = (float)(T.chFlags[0] | (T.chFlags[1] << 3) | (T.chFlags[2] << 6) | (T.chFlags[3] << 9));
    for (int i = 0; i < 4; i++) { o[812 + i] = T.chVol[i]; o[816 + i] = T.chPan[i]; o[712 + i] = (float)T.chLo[i]; o[716 + i] = (float)T.chHi[i]; }
    for (int r = 0; r < 8; r++) { const Route& ro = T.route[r]; float* q = o + 132 + r * 5; q[0] = ro.src; q[1] = ro.tgt; q[2] = ro.slot; q[3] = ro.param; q[4] = ro.amount; }
    for (int r = 8; r < MOD_ROUTES; r++) { const Route& ro = T.route[r]; float* q = o + 728 + (r - 8) * 5; q[0] = ro.src; q[1] = ro.tgt; q[2] = ro.slot; q[3] = ro.param; q[4] = ro.amount; }
    return true;
}

void Engine::getMasterFx(float* o) {
    for (int i = 0; i < 48; i++) o[i] = 0.f;
    const mclip::Params& c = mclp.p; o[0] = c.inDb; o[1] = c.ceilDb; o[2] = c.outDb; o[3] = c.softness; o[4] = c.mix; o[5] = c.link ? 1.f : 0.f; o[6] = (float)c.mode; o[7] = (float)c.os; o[8] = clipOn ? 1.f : 0.f;
    const mlim::Params& l = mlm.p; o[16] = l.gainDb; o[17] = l.ceilDb; o[18] = l.lookMs; o[19] = l.attackMs; o[20] = l.releaseMs; o[21] = l.linkTr; o[22] = l.linkRel; o[23] = (float)l.style;
    o[24] = l.truePeak ? 1.f : 0.f; o[25] = l.unity ? 1.f : 0.f; o[26] = l.dc ? 1.f : 0.f; o[27] = limOn ? 1.f : 0.f;
}
// 0 clip pre (лин.), 1 clip post (лин.), 2 clipped dB, 3 GR dB (<=0), 4 lim in (лин.), 5 out L, 6 out R, 7 clip latency, 8 lim latency
void Engine::masterFxMeters(float* o) {
    for (int i = 0; i < 16; i++) o[i] = 0.f;
    o[0] = mclp.preMax.exchange(0.f); o[1] = mclp.postMax.exchange(0.f); o[2] = mclp.clipDb.exchange(0.f);
    const float g = mlm.grMax.exchange(1.f); o[3] = g > 1e-6f ? 20.f * std::log10(g) : -60.f;
    o[4] = mlm.inPk.exchange(0.f); o[5] = mlm.outL.exchange(0.f); o[6] = mlm.outR.exchange(0.f);
    o[7] = (float)mclp.latency(); o[8] = (float)mlm.latency();
}

void Engine::getProjectCfg(float* o) {
    for (int i = 0; i < 64; i++) o[i] = 0.f;
    o[0] = (float)bpm; o[1] = (float)globalQ; o[2] = retVol[0]; o[3] = retVol[1];
    for (int i = 0; i < 3; i++) { o[4 + i] = retP[0][i]; o[7 + i] = retP[1][i]; }
    o[10] = masterVol; o[11] = xfPos; o[12] = metroVol; o[13] = linToDb(limCeil); o[14] = limOn ? 1.f : 0.f; o[15] = emptyStop ? 1.f : 0.f; o[16] = recQuant ? 1.f : 0.f;
    o[17] = (float)sceneCount; o[18] = metroOn ? 1.f : 0.f; o[19] = clipOn ? 1.f : 0.f; o[52] = clipDriveDb; o[53] = swingPct; o[54] = (float)grooveIdx; o[55] = grooveAmt; o[56] = (float)xfCurve; o[57] = (float)grooveBase; o[58] = grooveQuant; o[59] = grooveRand; o[60] = grooveVel;
    for (int i = 0; i < 32 && i < MAX_SCENES; i++) o[20 + i] = sceneBpm[i];
}

float Engine::evalRetEnv(int r, int sc, double relBeat) const {
    if (sc < 0 || sc >= MAX_SCENES) return 1.f;
    uint8_t e = retEnv[r & 1][sc];
    if (e == 0) return 1.f;
    double ph = std::fmod(std::max(0.0, relBeat), 4.0) / 4.0;
    switch (e) {
        case 1: return (float)std::min(1.0, std::max(0.0, relBeat / 4.0));
        case 2: return (float)std::max(0.0, 1.0 - std::min(1.0, relBeat / 4.0));
        case 3: { double f = std::fmod(std::max(0.0, relBeat), 1.0); return (float)(1.0 - (1.0 - f) * (1.0 - f)); }
        case 4: return 0.55f + 0.45f * std::sin(TWO_PI_F * (float)(relBeat * 2.0));
        case 5: { int s16 = (int)std::floor(ph * 16.0) & 15; return (s16 == 0 || s16 == 3 || s16 == 6 || s16 == 8 || s16 == 11 || s16 == 14) ? 1.f : 0.12f; }
        default: return 1.f;
    }
}

void Engine::stepSceneFollow() {
    if (!playing || activeScene < 0 || activeScene >= MAX_SCENES || sceneCount <= 0) return;
    int s = activeScene;
    uint8_t aA = sceneFollowAct[s], aB = sceneFollowActB[s];
    if (aA == ACT_NONE && aB == ACT_NONE) return;
    double targetBeats = std::max(1, (int)sceneFollowBars[s]) * 4.0;
    if (beat - sceneStartBeat < targetBeats - 1e-4) return;
    int act = (rng.uni() * 100.f < (float)sceneFollowChance[s]) ? aA : aB;
    if (act == ACT_NONE) { sceneStartBeat = beat; return; }
    int maxS = std::max(0, std::min(MAX_SCENES - 1, sceneCount - 1));
    int next = -1;
    switch (act) {
        case ACT_STOP: next = -1; break;
        case ACT_AGAIN: next = s; break;
        case ACT_PREV: next = (s - 1 >= 0) ? (s - 1) : maxS; break;
        case ACT_NEXT: next = (s + 1 <= maxS) ? (s + 1) : 0; break;
        case ACT_FIRST: next = 0; break;
        case ACT_LAST: next = maxS; break;
        case ACT_ANY: next = (int)(rng.uni() * (maxS + 1)) % (maxS + 1); break;
        case ACT_OTHER: if (maxS == 0) next = 0; else { int k = (int)(rng.uni() * maxS) % maxS; next = (k >= s) ? (k + 1) : k; } break;
    }
    if (next < 0) {
        activeScene = -1;
        for (int t = 0; t < MAX_TRACKS; t++) if (trk[t].exists) { markTaken(t); queueStop(t); }
    } else {
        activeScene = next; sceneStartBeat = beat;
        for (int t = 0; t < MAX_TRACKS; t++) if (trk[t].exists) markTaken(t);
        launchScene(next, false, nullptr);
    }
}

void Engine::getSceneState(float* o) {
    o[0] = (float)activeScene;
    float prog = 0.f;
    if (playing && activeScene >= 0 && activeScene < MAX_SCENES && (sceneFollowAct[activeScene] || sceneFollowActB[activeScene])) {
        double tb = std::max(1, (int)sceneFollowBars[activeScene]) * 4.0;
        prog = clampf((float)((beat - sceneStartBeat) / tb), 0.f, 1.f);
    }
    o[1] = prog;
    for (int i = 0; i < MAX_SCENES; i++) { o[2 + i] = (float)retEnv[0][i]; o[2 + MAX_SCENES + i] = (float)retEnv[1][i]; }
    o[258] = autoOverride.load(std::memory_order_relaxed) ? 1.f : 0.f;
}

bool Engine::duplicateClip(int t, int s, int t2, int s2) {
    if (t < 0 || t >= MAX_TRACKS || s < 0 || s >= MAX_SCENES || t2 < 0 || t2 >= MAX_TRACKS || s2 < 0 || s2 >= MAX_SCENES || clips[t][s].type == 0) return false;
    cmd(OP_CLIP_PUT, t2, s2, 0, 0, 0, newCfgFrom(t, s));
    return true;
}

void Engine::captureScene(int dst) {
    if (dst < 0 || dst >= MAX_SCENES) return;
    for (int t = 0; t < MAX_TRACKS; t++) if (trk[t].exists && trk[t].type != TT_GROUP && rt[t].playing >= 0) duplicateClip(t, rt[t].playing, t, dst);
    cmd(OP_SCENE_BPM, dst, 0, 0, (float)bpm, 0);
    if (dst >= sceneCount) sceneCount = dst + 1;
}

bool Engine::setInstrument(int t, int type) { cmd(OP_INST_PUT, t, 0, 0, 0, 0, type >= 0 ? makeInstrument(type) : nullptr); return true; }
bool Engine::setEffect(int t, int slot, int type) { cmd(OP_FX_PUT, t, slot, 0, 0, 0, type >= 0 ? makeEffect(type) : nullptr); return true; }

bool Engine::setInstrumentSample(int t, const float* in, int frames, int ch, int rate, int root) {
    SampleData* sd = makeSample(in, frames, ch, rate);
    if (!sd) return false;
    cmd(OP_INST_SAMPLE, t, root, 0, 0, 0, sd);
    if (t >= 0 && t < MAX_TRACKS && trk[t].exists && trk[t].inst && trk[t].inst->type == 12) {
        std::vector<int> pts = slicer::slice(sd->l, sd->r, sd->frames, SR, slicer::TRANSIENT, 16, (float)SR * 0.5f, 0.55f);
        if ((int)pts.size() < 4) pts = slicer::slice(sd->l, sd->r, sd->frames, SR, slicer::REGIONS, 16, (float)SR * 0.5f, 0.55f);
        SliceSet* ss = new SliceSet();
        ss->n = std::min((int)pts.size(), slicer::MAX_SLICES);
        for (int i = 0; i < ss->n; i++) ss->pos[i] = pts[i];
        cmd(OP_INST_SLICES, t, ss->n, 0, 0, 0, ss);
    }
    return true;
}

int Engine::setInstrumentTable(int t, int slot, const float* mono, int len, int frameSize, int mode, const char* name) {
    if (t < 0 || t >= MAX_TRACKS || slot < WT_BUILTIN || slot >= WT_SLOTS) return 0;
    WTable* w = wtFromAudio(mono, len, frameSize, mode, name); if (!w) return 0;
    int frames = w->frames; w->refs.fetch_add(1);
    { std::lock_guard<std::mutex> g(uiTabMtx); wtRelease(uiTab[t][slot]); uiTab[t][slot] = w; }
    cmd(OP_INST_TABLE, t, slot, 0, 0, 0, w); return frames;
}
void Engine::getFxMeters(int t, float* out8) {
    const bool ok = t >= 0 && t < MAX_TRACKS;
    for (int i = 0; i < FX_SLOTS; i++) out8[i] = ok ? fxMeter[t][i].load(std::memory_order_relaxed) : 0.f;
    for (int i = 0; i < MOD_SLOTS; i++) out8[FX_SLOTS + i] = ok ? trk[t].mod[i].out : 0.f;   // текущие выходы модуляторов (для анимации в стойке)
}
int Engine::editTableFrame(int t, int slot, int frame, const float* wave) {
    if (t < 0 || t >= MAX_TRACKS || slot < WT_BUILTIN || slot >= WT_SLOTS || !wave) return 0;
    WTable* w = nullptr;
    { std::lock_guard<std::mutex> g(uiTabMtx); if (!uiTab[t][slot] || frame < 0 || frame >= uiTab[t][slot]->frames) return 0; w = wtClone(uiTab[t][slot]); }
    wtSetFrameFromWave(w, frame, wave);
    int frames = w->frames; w->refs.fetch_add(1);
    { std::lock_guard<std::mutex> g(uiTabMtx); wtRelease(uiTab[t][slot]); uiTab[t][slot] = w; }
    cmd(OP_INST_TABLE, t, slot, 0, 0, 0, w); return frames;
}
static WTable* builtinCache(int i) {
    static std::mutex m; static WTable* c[WT_BUILTIN] = {};
    std::lock_guard<std::mutex> g(m); if (!c[i]) c[i] = wtBuiltin(i); return c[i];
}
bool Engine::getInstExt(int t, float* out) {
    if (t < 0 || t >= MAX_TRACKS || !trk[t].exists || !trk[t].inst || (trk[t].inst->type != 5 && trk[t].inst->type != 7 && trk[t].inst->type != 8 && trk[t].inst->type != 9 && trk[t].inst->type != 10 && trk[t].inst->type != 11)) return false;
    for (int i = 0; i < WTX_N; i++) out[i] = trk[t].inst->getExt(i); return true;
}
bool Engine::loopletToClip(int t, int slot, int dt, int ds) {
    if (t < 0 || t >= MAX_TRACKS || !trk[t].exists || slot < 0 || slot >= FX_SLOTS || !trk[t].fx[slot] || trk[t].fx[slot]->type != 24) return false;
    if (dt < 0 || dt >= MAX_TRACKS || !trk[dt].exists || trk[dt].type != TT_AUDIO || ds < 0 || ds >= MAX_SCENES) return false;
    const FxLooplet* L = static_cast<const FxLooplet*>(trk[t].fx[slot]); std::vector<float> d; int frames = 0;
    if (!L->snapshot(d, frames) || frames < 256) return false;
    const float bars = L->barsOfLoop > 0 ? (float)L->barsOfLoop : (float)std::max(0.25, std::round(frames / (double)SR * bpm / 60.0 / 4.0 * 4.0) / 4.0);
    return setClipAudio(dt, ds, d.data(), frames, 2, SR, bars);
}
bool Engine::getFxExt(int t, int slot, float* out, int n) {
    if (t < 0 || t >= MAX_TRACKS || !trk[t].exists || slot < 0 || slot >= FX_SLOTS || !trk[t].fx[slot]) return false;
    for (int i = 0; i < n; i++) out[i] = trk[t].fx[slot]->getExt(i); return true;
}
int Engine::tableFrames(int t, int slot) {
    if (slot >= 0 && slot < WT_BUILTIN) return builtinCache(slot)->frames;
    if (t < 0 || t >= MAX_TRACKS || slot < 0 || slot >= WT_SLOTS) return 0;
    std::lock_guard<std::mutex> g(uiTabMtx); return uiTab[t][slot] ? uiTab[t][slot]->frames : 0;
}
bool Engine::tableFrame(int t, int slot, float pos, float* out) {
    const WTable* w = nullptr; WTable* held = nullptr;
    if (slot >= 0 && slot < WT_BUILTIN) w = builtinCache(slot);
    else if (t >= 0 && t < MAX_TRACKS && slot >= 0 && slot < WT_SLOTS) { std::lock_guard<std::mutex> g(uiTabMtx); held = uiTab[t][slot]; if (held) held->refs.fetch_add(1); w = held; }
    if (!w) return false;
    for (int i = 0; i < WT_N; i++) out[i] = w->read(0, clampf(pos, 0.f, 1.f), (float)i / (float)WT_N);
    if (held) wtRelease(held); return true;
}
bool Engine::tableSpectrum(int t, int slot, float pos, float* out128) {
    std::vector<float> fr(WT_N), im(WT_N, 0.f); if (!tableFrame(t, slot, pos, fr.data())) return false;
    wtFft(fr.data(), im.data(), WT_N, false);
    float mx = 1e-9f; for (int h = 1; h <= 128; h++) { out128[h - 1] = std::sqrt(fr[h] * fr[h] + im[h] * im[h]); mx = std::max(mx, out128[h - 1]); }
    for (int h = 0; h < 128; h++) out128[h] /= mx; return true;
}

void Engine::armBuffer(int t) { cmd(OP_REC_BUF, t, 0, 0, 0, 0, new SampleData(SR * REC_SECONDS, true)); }

// ---- Harmony Engine: маршрутизация нот через MIDI-процессор дорожки (если включён) или напрямую в инструмент
void Engine::drainHx(int t) {
    hm::HarmonyFx& H = trk[t].hx; Instrument* in = trk[t].inst;
    auto fwdNote = [&](int pit, float vel, bool on) {
        if (on) { if (in) { in->noteOn(pit, vel); rt[t].lastVel = vel; rt[t].idle = 0; } }
        else { if (in) in->noteOff(pit); }
        for (int d = 0; d < MAX_TRACKS; d++) {
            if (d == t || !trk[d].exists || trk[d].type != TT_INST || !trk[d].inst || trk[d].monitor == 2) continue;
            if (trk[t].outDst == d || trk[d].inSrc == t) {
                if (on) { trk[d].inst->noteOn(pit, vel); rt[d].lastVel = vel; rt[d].idle = 0; }
                else trk[d].inst->noteOff(pit);
            }
        }
    };
    for (int i = 0; i < H.nOut; i++) fwdNote(H.out[i].p, H.out[i].v, H.out[i].on);
    H.nOut = 0;
}
void Engine::emitNoteOn(int t, int p, float v) {
    if (trk[t].hx.on) { trk[t].hx.sourceOn(p, v); drainHx(t); return; }
    if (trk[t].inst) trk[t].inst->noteOn(p, v);
    for (int d = 0; d < MAX_TRACKS; d++) {
        if (d == t || !trk[d].exists || trk[d].type != TT_INST || !trk[d].inst || trk[d].monitor == 2) continue;
        if (trk[t].outDst == d || trk[d].inSrc == t) { trk[d].inst->noteOn(p, v); rt[d].lastVel = v; rt[d].idle = 0; }
    }
}
void Engine::emitNoteOff(int t, int p) {
    if (trk[t].hx.on) { trk[t].hx.sourceOff(p); drainHx(t); return; }
    if (trk[t].inst) trk[t].inst->noteOff(p);
    for (int d = 0; d < MAX_TRACKS; d++) {
        if (d == t || !trk[d].exists || trk[d].type != TT_INST || !trk[d].inst || trk[d].monitor == 2) continue;
        if (trk[t].outDst == d || trk[d].inSrc == t) trk[d].inst->noteOff(p);
    }
}
/** id: 0 on, 1 root, 2 scale, 3 ext, 4 voicing, 5 mode, 6 arpDir, 7 rate, 8 strum ms, 9 voice leading, 10 borrowed, 11 gate. */
void Engine::hxSet(int t, int id, float v) {
    hm::HarmonyFx& H = trk[t].hx; const int i = (int)std::lround(v);
    switch (id) {
        case 0: { const bool on = v > 0.5f; if (H.on && !on) { H.allOff(); drainHx(t); H.prevN = 0; } H.on = on; break; }
        case 1: H.root = std::max(0, std::min(11, i)); break;
        case 2: H.scale = std::max(0, std::min(theory::N_SCALES - 1, i)); break;
        case 3: H.ext = std::max(0, std::min(3, i)); break;
        case 4: H.voicing = std::max(0, std::min(3, i)); break;
        case 5: { const int m = std::max(0, std::min(5, i)); if (m != H.mode) { H.allOff(); drainHx(t); } H.mode = m; break; }
        case 6: H.arpDir = std::max(0, std::min(3, i)); break;
        case 7: H.rate = std::max(0, std::min(3, i)); break;
        case 8: H.strumMs = std::max(0, std::min(400, i)); break;
        case 9: H.vl = v > 0.5f; if (!H.vl) H.prevN = 0; break;
        case 10: H.borrow = v > 0.5f; break;
        case 11: H.gate = std::max(0.05f, std::min(2.f, v)); break;
        case 12: H.arpOct = std::max(1, std::min(4, i)); break;
        case 13: H.randChance = std::max(0.f, std::min(1.f, v)); break;
        case 14: H.randSpan = std::max(1, std::min(24, i)); break;
        case 15: H.velHuman = std::max(0.f, std::min(1.f, v)); break;
        case 16: H.stepOn = v > 0.5f; break;
        case 17: H.stepLen = std::max(1, std::min(16, i)); break;
        case 18: H.applyStepPreset(i); H.stepOn = true; break;
        case 19: H.ascProfile = std::max(0, std::min(4, i)); break;
        case 20: H.ascSpan = std::max(1, std::min(4, i)); break;
        case 21: H.ascCenter = std::max(36, std::min(96, i)); break;
        case 22: H.ascSpread = std::max(0.15f, std::min(1.f, v)); break;
        case 23: H.ascPoly = std::max(1, std::min(4, i)); break;
        default:
            if (id >= 32 && id < 48) H.stepGate[id - 32] = (uint8_t)std::max(0, std::min(3, i));
            else if (id >= 48 && id < 64) H.stepVel[id - 48] = std::max(0.05f, std::min(1.f, v));
            else if (id >= 64 && id < 80) H.stepPitch[id - 64] = (int8_t)std::max(-24, std::min(24, i));
            break;
    }
}

int Engine::harmStepGet(int trk, float* out64) {
    if (trk < 0 || trk >= MAX_TRACKS || !out64) return 0;
    const hm::HarmonyFx& H = this->trk[trk].hx;
    for (int i = 0; i < 16; i++) { out64[i] = (float)H.stepGate[i]; out64[16 + i] = H.stepVel[i]; out64[32 + i] = (float)H.stepPitch[i]; }
    out64[48] = H.stepOn ? 1.f : 0.f; out64[49] = (float)H.stepLen; out64[50] = (float)H.stepCur;
    return 51;
}

int Engine::modStepGet(int trk, int slot, float* out20) {
    if (trk < 0 || trk >= MAX_TRACKS || slot < 0 || slot >= MOD_SLOTS || !out20) return 0;
    const ModSlot& m = this->trk[trk].mod[slot];
    for (int i = 0; i < 16; i++) out20[i] = m.steps[i];
    out20[16] = (float)m.stepCount; out20[17] = (float)m.stepSmooth;
    return 18;
}

int Engine::harmLast(int trk, int* out, int cap) {
    if (trk < 0 || trk >= MAX_TRACKS) return 0; const hm::HarmonyFx& H = this->trk[trk].hx; const int n = std::max(0, std::min(std::min(H.lastN, hm::MAXN), cap));
    for (int i = 0; i < n; i++) out[i] = H.last[i]; return n;
}
int Engine::captureGet(int trk, float* out, int cap, float* lenBeats) {
    static thread_local hm::CapEv e[hm::CaptureRing::N]; const int n = capture.snapshot(e); float L = 0.f;
    const int m = hm::buildCapture(e, n, trk, bpm, capClock, out, cap, L); if (lenBeats) *lenBeats = L; return m;
}
int Engine::captureCommit(int trk, int slot, bool overdub) {
    if (trk < 0 || trk >= MAX_TRACKS || slot < 0 || slot >= MAX_SCENES) return 0;
    float buf[512 * 4]; float L = 0.f;
    const int n = captureGet(trk, buf, 512, &L);
    if (n <= 0) return 0;
    if (overdub && clips[trk][slot].type == 2 && clips[trk][slot].notes) {
        const ClipCfg& c = clips[trk][slot];
        const float clipL = std::max(0.25f, c.lenBeats);
        const int en = std::min((int)MAX_NOTES, c.notes->count.load(std::memory_order_acquire));
        struct TmpN { float s, l, p, v; };
        TmpN all[MAX_NOTES]; int tot = 0;
        for (int i = 0; i < en && tot < MAX_NOTES; i++) {
            const NoteEv& ev = c.notes->n[i];
            all[tot++] = TmpN{ev.start, ev.len, (float)ev.pitch, (float)ev.vel};
        }
        for (int i = 0; i < n && tot < MAX_NOTES; i++) {
            all[tot++] = TmpN{std::fmod(buf[i * 4], clipL), buf[i * 4 + 1], buf[i * 4 + 2], buf[i * 4 + 3]};
        }
        std::sort(all, all + tot, [](const TmpN& a, const TmpN& b) { return a.s < b.s; });
        float merged[MAX_NOTES * 4];
        for (int i = 0; i < tot; i++) {
            merged[i * 4] = all[i].s; merged[i * 4 + 1] = all[i].l;
            merged[i * 4 + 2] = all[i].p; merged[i * 4 + 3] = all[i].v;
        }
        setClipNotes(trk, slot, merged, tot, clipL);
    } else {
        setClipNotes(trk, slot, buf, n, L);
    }
    return n;
}

}  // namespace mdaw
