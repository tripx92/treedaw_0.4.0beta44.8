#include <cassert>
#include "MetaCatalog.h"

int main() {
    std::string inst = mdaw::meta::queryList(0, 7);
    assert(inst.find("Harmonic Ascend") != std::string::npos);
    std::string ascP = mdaw::meta::queryList(1, 14);
    assert(ascP.find("Glide") != std::string::npos && ascP.find("Space") != std::string::npos);
    assert(mdaw::meta::queryList(2, 23).empty());
    assert(mdaw::meta::queryList(3, 0).find("Phonk") != std::string::npos);
    assert(mdaw::meta::queryList(4, 0).find("Reese Bass") != std::string::npos);
    return 0;
}
