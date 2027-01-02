#include <cassert>
#include "HelpCatalog.h"
int main() {
    assert(mdaw::help::describe("Tap", false).find("20-300 BPM") != std::string::npos);
    assert(mdaw::help::describe("3", false).find("Track Activator") != std::string::npos);
    assert(mdaw::help::describe("CustomBtn", false) == "Button \"CustomBtn\".");
    return 0;
}
