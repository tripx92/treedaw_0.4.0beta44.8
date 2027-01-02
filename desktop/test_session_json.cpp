#include <cassert>
#include <memory>
#include "Engine.h"
#include "SessionJson.h"

int main() {
    auto pEng = std::make_unique<mdaw::Engine>();
    auto& eng = *pEng;
    eng.cmd(mdaw::OP_TRK_CREATE, 0, 1, -1, 0.f, 0.f);
    eng.cmd(mdaw::OP_FX_PUT, 0, 0, 1, 0.f, 0.f);
    float notes[9] = {0.f, 1.f, 60.f, 100.f, 100.f, 0.f, 0.f, 64.f, 64.f};
    eng.setClipNotes(0, 0, notes, 1, 4.f);
    float tmp[128]{};
    eng.renderBlock(tmp, 64);

    std::string mj = mdaw::sjson::masterJson(eng);
    assert(mj.find("\"mfx\":[") != std::string::npos);

    std::string tj = mdaw::sjson::trackCoreJson(eng, 0);
    assert(tj.find("\"fx\":[") != std::string::npos);
    assert(tj.find("\"routes\":[") != std::string::npos);

    std::string nj = mdaw::sjson::clipNotesJson(eng, 0, 0);
    assert(nj == "[[0,1,60,100]]");
    float pk[13] = {1.f, 2.f, 0.f, 0.f, 1.f, 4.f, 2.f, 0.f, 0.f, 0.f, 4.f, 1.f, 0.5f};
    std::string ej = mdaw::sjson::clipEnvToJson(pk, 13);
    std::vector<float> upk; mdaw::sjson::clipEnvFromJson(ej, upk);
    assert(upk.size() == 13 && upk[0] == 1.f && std::fabs(upk[12] - 0.5f) < 1e-4f);
    std::vector<float> sq(12417, 0.f);
    sq[0] = 1.f; sq[1] = 64.f; sq[2] = 16.f; sq[4] = 3.f;
    sq[1 + 8 + 0] = 1.f; sq[1 + 8 + 1] = 110.f; sq[1 + 8 + 2] = 0.f; sq[1 + 8 + 3] = 100.f; sq[1 + 8 + 4] = 1.f; sq[1 + 8 + 5] = 100.f;
    std::string sj = mdaw::sjson::seqToJson(sq.data(), (int)sq.size());
    std::vector<float> sq2(12417, 0.f);
    mdaw::sjson::seqFromJson(sj, sq2.data());
    assert(sq2[0] == 1.f && sq2[1] == 64.f && sq2[1 + 8 + 0] == 1.f && sq2[1 + 8 + 1] == 110.f);

    int mb[3] = {1, 74, (int)((0u << 28) | (2u << 12) | 5u)};
    std::string mmj = mdaw::sjson::midiMapToJson(mb, 3);
    assert(mmj == "[[1,74,0,2,5]]");
    std::vector<int> mmOut;
    assert(mdaw::sjson::midiMapFromJson(mmj, mmOut) == 1 && mmOut[1] == 74 && mmOut[3] == 2 && mmOut[4] == 5);
    return 0;

}
