#include <cassert>
#include <cmath>
#include <memory>
#include "Engine.h"
#include "PresetCodec.h"

int main() {
    auto pEng = std::make_unique<mdaw::Engine>();
    auto& eng = *pEng;
    eng.cmd(mdaw::OP_TRK_CREATE, 0, 1, -1, 0.f, 0.f);
    eng.cmd(mdaw::OP_FX_PUT, 0, 0, 1, 0.f, 0.f);
    eng.cmd(mdaw::OP_FX_SET, 0, 0, 2, 0.77f, 0.f);
    

    float tmp[128]{}; eng.renderBlock(tmp, 64);
    std::string j = mdaw::preset::encode(eng, 0, 0, 0, "Test Rack");
    assert(j.find("\"name\":\"Test Rack\"") != std::string::npos);

    eng.cmd(mdaw::OP_FX_SET, 0, 0, 2, 0.11f, 0.f);
    
    assert(mdaw::preset::decode(eng, 0, 0, 0, j));
    

    eng.renderBlock(tmp, 64);
    float cfg[820]{};
    assert(eng.getTrackCfg(0, cfg));
    assert(std::fabs(cfg[42 + 4] - 0.77f) < 1e-4f);
    return 0;
}
