// test_ableton_mech: C++ Capture MIDI commit, Back to Arrangement, Automation Override & Spectrogram
#include "Engine.h"
#include "Meters.h"
#include <cmath>
#include <cstdio>
#include <memory>
#include <vector>
using namespace mdaw;

int main() {
    int fails = 0;
    auto e = std::make_unique<Engine>();
    std::vector<float> o(32768);
    e->cmd(OP_BPM, 0, 0, 0, 120.f, 0);
    e->cmd(OP_GLOBALQ, 0, 0, 0, 0, 0);
    e->cmd(OP_TRK_CREATE, 0, TT_INST, -1, 0, 0);
    e->process(o.data(), 256, nullptr, 0);
    e->setInstrument(0, 1);
    e->process(o.data(), 256, nullptr, 0);

    // 1. Capture MIDI + Overdub sorting
    e->cmd(OP_NOTE_ON, 0, 60, 100, 0, 0);
    e->process(o.data(), 12000, nullptr, 0);
    e->cmd(OP_NOTE_OFF, 0, 60, 0, 0, 0);
    e->process(o.data(), 256, nullptr, 0);
    int cap1 = e->captureCommit(0, 0, false);
    e->process(o.data(), 256, nullptr, 0);
    if (cap1 != 1) { printf("FAIL captureCommit initial=%d\n", cap1); fails++; }

    e->cmd(OP_NOTE_ON, 0, 67, 110, 0, 0);
    e->process(o.data(), 12000, nullptr, 0);
    e->cmd(OP_NOTE_OFF, 0, 67, 0, 0, 0);
    e->process(o.data(), 256, nullptr, 0);
    int cap2 = e->captureCommit(0, 0, true);
    e->process(o.data(), 256, nullptr, 0);
    if (cap2 != 2) { printf("FAIL captureCommit overdub=%d\n", cap2); fails++; }

    // 2. Back to Arrangement clears queued & activeScene
    float pl[8] = {0, 0, 0, 16, 0, 0, 0, 0};
    float ln[11] = {0, 0, 2, 0, 0.25f, 0, 0, 8, 0.25f, 0, 0};
    e->setArrangement(pl, 1, ln, 11);
    e->cmd(OP_ARR_ON, 1, 0, 0, 0, 0);
    e->cmd(OP_PLAY, 0, 0, 0, 0, 0);
    e->process(o.data(), 256, nullptr, 0);

    e->cmd(OP_LAUNCH_SCENE, 0, 0, 0, 0, 0);
    e->process(o.data(), 256, nullptr, 0);
    if ((e->arrTakenBits() & 1ull) == 0) { printf("FAIL arrTaken not set\n"); fails++; }

    e->cmd(OP_ARR_BACK, 0, 0, 0, 0, 0);
    e->process(o.data(), 256, nullptr, 0);
    float st[259] = {};
    e->getSceneState(st);
    if ((int)st[0] != -1 || e->arrTakenBits() != 0) { printf("FAIL arrBack scene=%f taken=%llu\n", st[0], (unsigned long long)e->arrTakenBits()); fails++; }

    // 3. Automation Override & Re-enable Automation
    e->cmd(OP_TRK_SET, 0, 0, 0, 0.90f, 0);
    e->process(o.data(), 256, nullptr, 0);
    e->getSceneState(st);
    if (st[258] < 0.5f) { printf("FAIL autoOverride not triggered\n"); fails++; }
    float cfg[64] = {};
    e->getTrackCfg(0, cfg);
    if (std::fabs(cfg[3] - 0.90f) > 0.02f) { printf("FAIL manual vol overridden by auto: %f\n", cfg[3]); fails++; }

    e->cmd(OP_AUTO_REENABLE, 0, 0, 0, 0, 0);
    e->process(o.data(), 256, nullptr, 0);
    e->getSceneState(st);
    if (st[258] > 0.5f) { printf("FAIL autoOverride not cleared\n"); fails++; }
    e->getTrackCfg(0, cfg);
    if (std::fabs(cfg[3] - 0.25f) > 0.02f) { printf("FAIL auto curve not restored: %f\n", cfg[3]); fails++; }

    // 4. C++ Spectrogram & Audio Similarity
    meters::Spectrogram sg;
    float spec[meters::NB];
    for (int i = 0; i < meters::NB; i++) spec[i] = -20.f;
    sg.push(spec);
    std::vector<float> sgOut(meters::Spectrogram::COLS * meters::Spectrogram::ROWS, 0.f);
    sg.copyNorm(sgOut.data(), -90.f);
    if (sgOut[(meters::Spectrogram::COLS - 1) * meters::Spectrogram::ROWS] < 0.6f) { printf("FAIL spectrogram norm\n"); fails++; }

    std::vector<float> tone(48000);
    for (int i = 0; i < 48000; i++) tone[i] = 0.5f * std::sin(2.0f * 3.14159265f * 440.0f * i / 48000.0f);
    float f1[16], f2[16];
    meters::audioFeatures(tone.data(), 48000, 1, 48000, f1);
    meters::audioFeatures(tone.data(), 48000, 1, 48000, f2);
    float sim = meters::audioSimilarity(f1, f2);
    if (sim < 99.9f) { printf("FAIL audioSimilarity identical=%f\n", sim); fails++; }

    // 5. Quantize Cancel & C++ consolidateMidi
    float nA[4] = {0.f, 1.f, 60.f, 100.f};
    float nB[4] = {0.f, 1.f, 64.f, 110.f};
    e->setClipNotes(0, 0, nA, 1, 4.f);
    e->setClipNotes(0, 1, nB, 1, 4.f);
    e->process(o.data(), 256, nullptr, 0);

    e->cmd(OP_GLOBALQ, 4, 0, 0, 0, 0); // 1 Bar quantization
    e->cmd(OP_LAUNCH, 0, 1, 0, 0, 0);  // queue slot 1
    e->process(o.data(), 256, nullptr, 0);
    std::vector<float> snap2(4096, 0.f);
    e->snapshot(snap2.data());
    if ((int)snap2[16 + 3] != 1) { printf("FAIL queue slot 1: %f\n", snap2[16 + 3]); fails++; }
    e->cmd(OP_LAUNCH, 0, 1, 0, 0, 0);  // second press cancels queue
    e->process(o.data(), 256, nullptr, 0);
    e->snapshot(snap2.data());
    if ((int)snap2[16 + 3] != -1) { printf("FAIL quantize cancel: %f\n", snap2[16 + 3]); fails++; }
    float pl2[16] = {0, 0, 0.f, 4.f, 0, 0, 0, 0,   0, 1, 4.f, 4.f, 0, 0, 0, 0};
    e->setArrangement(pl2, 2, nullptr, 0);
    e->process(o.data(), 256, nullptr, 0);
    if (!e->consolidateMidi(0, 2, 0.f, 8.f)) { printf("FAIL consolidateMidi\n"); fails++; }
    e->process(o.data(), 256, nullptr, 0);
    float outN[64] = {};
    int mCnt = e->getNotes(0, 2, outN, 16);
    if (mCnt != 2 || std::fabs(outN[4] - 4.f) > 1e-3f) { printf("FAIL consolidated notes cnt=%d secondStart=%f\n", mCnt, outN[4]); fails++; }

    printf(fails ? "FAILED\n" : "ALL OK\n");
    return fails ? 1 : 0;
}
