// test_session_follow: C++ sample-accurate Scene Follow Actions & Return Envelope Clips
#include "Engine.h"
#include <cmath>
#include <cstdio>
#include <memory>
#include <vector>
using namespace mdaw;

int main() {
    int fails = 0;
    auto e = std::make_unique<Engine>();
    std::vector<float> o(2048), in(2 * 48000, 0.25f);
    e->cmd(OP_BPM, 0, 0, 0, 120.f, 0);
    e->cmd(OP_GLOBALQ, 0, 0, 0, 0, 0);   // None (мгновенный запуск по сетке)
    e->cmd(OP_TRK_CREATE, 0, TT_AUDIO, -1, 0, 0);
    e->process(o.data(), 256, nullptr, 0);

    // Клипы в сценах 0, 1, 2
    for (int sc = 0; sc < 3; sc++) {
        e->setClipAudio(0, sc, in.data(), 48000, 2, 48000, 1.f);
    }
    e->process(o.data(), 256, nullptr, 0);

    // Сцена 0 -> Next (ACT_NEXT = 4) через 1 такт (4 доли = 2 с при 120 BPM)
    e->cmd(OP_SCENE_FOLLOW, 0, ACT_NEXT, 100 | (1 << 8), 0, 0);
    // Сцена 1 -> Other (ACT_OTHER = 8) через 1 такт
    e->cmd(OP_SCENE_FOLLOW, 1, ACT_OTHER, 100 | (1 << 8), 0, 0);
    // Return A Envelope на сцене 0: Fade In (1)
    e->cmd(OP_RET_ENV, 0, 0, 1, 0, 0);
    e->cmd(OP_TRK_SET, 0, 2, 0, 0.8f, 0);   // Send A = 0.8

    e->cmd(OP_LAUNCH_SCENE, 0, 0, 0, 0, 0);
    e->process(o.data(), 256, nullptr, 0);

    float st[259] = {};
    e->getSceneState(st);
    if ((int)st[0] != 0) { printf("FAIL initial scene=%f\n", st[0]); fails++; }
    if ((int)st[2] != 1) { printf("FAIL retA env=%f\n", st[2]); fails++; }

    // Прогоняем 1 такт (2.05 с = 98400 сэмплов) -> должна сработать Follow Action Scene 0 -> Scene 1
    for (int done = 0; done < 98400; done += 192) e->process(o.data(), 192, nullptr, 0);
    e->getSceneState(st);
    if ((int)st[0] != 1) { printf("FAIL follow 0->1, got scene=%f\n", st[0]); fails++; }

    // Прогоняем ещё 1 такт -> Scene 1 -> ACT_OTHER (должна выбрать сцену != 1)
    for (int done = 0; done < 98400; done += 192) e->process(o.data(), 192, nullptr, 0);
    e->getSceneState(st);
    int sc2 = (int)st[0];
    if (sc2 == 1 || sc2 < 0 || sc2 >= 8) { printf("FAIL follow ACT_OTHER, got scene=%d\n", sc2); fails++; }

    printf("sceneAfter1=%d sceneAfter2=%d\n", 1, sc2);
    printf(fails ? "FAILED\n" : "ALL OK\n");
    return fails ? 1 : 0;
}
