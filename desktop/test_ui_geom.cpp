#include <cassert>
#include <cmath>
#include <vector>
#include "UiGeom.h"

int main() {
    using namespace mdaw::uigeom;
    assert(std::fabs(freqToNorm(20.f) - 0.f) < 1e-5f);
    assert(std::fabs(freqToNorm(20000.f) - 1.f) < 1e-5f);
    assert(std::fabs(normToFreq(0.5f) - std::sqrt(20.f * 20000.f)) < 0.1f);
    assert(freqToMidi(440.f) == 69);

    std::vector<float> pre(EQ_NPTS, -45.f), post(EQ_NPTS, -30.f), resp(EQ_NPTS, 6.f);
    std::vector<float> band(EQ_BANDS * EQ_NPTS, 0.f);
    band[2 * EQ_NPTS + 10] = -6.f;
    float freqs[EQ_BANDS]{}, gains[EQ_BANDS]{}, used[EQ_BANDS]{};
    freqs[2] = 632.4555f; gains[2] = 6.f; used[2] = 1.f;

    float out[1312]{};
    buildEqGeometry(pre.data(), post.data(), resp.data(), band.data(), freqs, gains, used, 2, 12.f, 800.f, 400.f, out);
    assert(std::fabs(out[0] - 0.f) < 1e-4f);
    assert(std::fabs(out[1] - 200.f) < 1e-4f);
    assert(std::fabs(out[640 + 1] - 100.f) < 1e-4f);
    assert(std::fabs(out[960 + 10 * 2 + 1] - 300.f) < 1e-4f);
    assert(std::fabs(out[1280 + 2 * 2] - 400.f) < 1.f);
    assert(std::fabs(out[1280 + 2 * 2 + 1] - 100.f) < 1e-4f);

    float peaks[4] = {-0.5f, 0.8f, -1.0f, 0.2f};
    float wave[6]{};
    buildWaveEnvelope(peaks, 2, 10.f, 100.f, 0.f, 200.f, 1.f, wave);
    assert(std::fabs(wave[0] - 35.f) < 1e-4f);
    assert(std::fabs(wave[1] - 20.f) < 1e-4f);
    assert(std::fabs(wave[2] - 150.f) < 1e-4f);

    // C Major mask: C(0), D(2), E(4), F(5), G(7), A(9), B(11)
    const int cMaj = (1<<0)|(1<<2)|(1<<4)|(1<<5)|(1<<7)|(1<<9)|(1<<11);
    assert(snapPitchToScale(61, 0, cMaj) == 60);
    assert(std::fabs(snapBeat(1.14f, 0.25f, false) - 1.25f) < 1e-5f);
    float pl[10] = {0.f, 0.f, 0.f, 8.f, 0.f, 1.f, 0.f, 0.f, 0.f, 3.f};
    float plOut[30]{};
    const int nw = trimPlaces(pl, 1, 3, 0, 2.f, 5.f, plOut);
    assert(nw == 2);
    assert(std::fabs(plOut[2] - 0.f) < 1e-5f && std::fabs(plOut[3] - 2.f) < 1e-5f);
    assert(std::fabs(plOut[12] - 5.f) < 1e-5f && std::fabs(plOut[13] - 3.f) < 1e-5f && std::fabs(plOut[14] - 5.f) < 1e-5f);
    float fy[121]{}; buildFilterCurve(0.5f, 0.2f, 0.f, 100.f, fy);
    assert(fy[0] >= 0.f && fy[0] <= 100.f && fy[120] > fy[0]);
    float eqy[127]{}; buildRackEqCurve(0.5f, 0.5f, 0.5f, 0.5f, 0.5f, 200.f, 100.f, eqy);
    assert(std::fabs(eqy[60] - 50.f) < 1e-3f && std::fabs(eqy[122] - 50.f) < 1e-3f);
    float mk[4] = {2.f, 4.f, 6.f, 6.f};
    assert(std::fabs(warpMapSorted(mk, 2, 0.f, 1.f) - 2.f) < 1e-4f);
    assert(std::fabs(warpInvSorted(mk, 2, 0.f, 2.f) - 1.f) < 1e-4f);
    assert(std::fabs(gridStepBeats(100.f) - 0.25f) < 1e-5f);
    assert(std::fabs(parseBeatText("2.3.1") - 6.f) < 1e-4f);
    float sp[17 * 4]{};
    assert(buildAutoShape(1, 0.f, 0.f, 4.f, sp) == 17);
    assert(std::fabs(sp[8 * 4 + 1] - 1.f) < 1e-4f);
    float splOut[20]{};
    assert(splitPlacesAtBeat(pl, 1, 2, 0, 3.f, true, splOut) == 2);
    assert(std::fabs(splOut[3] - 3.f) < 1e-4f && std::fabs(splOut[12] - 3.f) < 1e-4f && std::fabs(splOut[13] - 5.f) < 1e-4f);
    assert(snapPitchToScale(61, 21, 108, 0xAB5, true) == 62);
    int up[2] = {60, 64}, rr[128]{};
    int rn = buildRollRows(up, 2, 21, 108, 0xAB5, 1, rr);
    assert(rn >= 2 && rr[0] >= 64 && rr[rn - 1] <= 60);
    assert(std::fabs(macroCurve(1, 0.5f) - 0.25f) < 1e-4f);
    float cfg[300]{}; cfg[132] = 2.f; cfg[133] = 7.f; cfg[135] = 3.f; cfg[136] = 0.5f;
    assert(findModRoute(cfg, 300, 2, 7, 0, 3) == 0 && findFreeModRoute(cfg, 300) == 1);
    float mp[48]{}; assert(collectKnobMods(cfg, 300, 7, 0, 3, 1.f, mp) == 1 && std::fabs(mp[1] - 0.5f) < 1e-4f);
    int ti[2]={1,2}, tp[2]={-1,1}, tf[2]={0,0}; float xyh[6]{}; layoutTree(ti, tp, tf, 2, xyh); assert(xyh[3] > xyh[0]);
    float tst[1695]{}, specBuf[256]; for(int i=0;i<256;i++) specBuf[i]=-20.f; tunnelInit(tst); tunnelStep(tst, specBuf, 256, 1.f, 0.02f); assert(tst[0] > 0.1f);
    float ovIn[20] = {
        0.f, 0.f, 0.f, 8.f, 0.f, 0.f, 0.f, 0.f, 0.f, 1.f,
        0.f, 1.f, 2.f, 3.f, 0.f, 0.f, 0.f, 0.f, 0.f, 2.f
    };
    float ovOut[30]{};
    int ovN = trimOverlappedPlaces(ovIn, 2, 3, 1, true, ovOut);
    assert(ovN == 3);
    assert(std::fabs(ovOut[3] - 2.f) < 1e-4f && ovOut[5] > 0.5f);
    assert(std::fabs(ovOut[12] - 2.f) < 1e-4f && std::fabs(ovOut[13] - 3.f) < 1e-4f);
    assert(std::fabs(ovOut[22] - 5.f) < 1e-4f && std::fabs(ovOut[23] - 3.f) < 1e-4f && std::fabs(ovOut[24] - 5.f) < 1e-4f);
    float ap[8] = {1.f, 0.f, 0.f, 1.f, 5.f, 1.f, 0.f, 0.f};
    float poly[32]{};
    int pn = buildAutoPoly(ap, 2, 8.f, poly, 16);
    assert(pn == 15 && std::fabs(poly[0] - 0.f) < 1e-4f && std::fabs(poly[pn * 2 - 2] - 8.f) < 1e-4f);
    int hit[2]{};
    hitAutoLane(ap, 2, 3.f, hit);
    assert(hit[0] == -1 && hit[1] == 0);
    hitAutoLane(ap, 2, 1.2f, hit);
    assert(hit[0] == 0);
    float cy[41]{};
    buildCompCurve(0.5f, 0.5f, 6.f, 0, 100.f, cy);
    assert(std::fabs(cy[0] - 100.f) < 1e-4f && cy[40] > 0.f && cy[40] < 100.f);
    float adsr[10]{};
    buildAdsrPreview(0.f, 0.f, 0.5f, 0.f, 100.f, 50.f, 4.f, adsr);
    assert(std::fabs(adsr[0] - 4.f) < 1e-4f && std::fabs(adsr[3] - 4.f) < 1e-4f && std::fabs(adsr[5] - 25.f) < 1e-4f);
    float wt[518]{};
    buildWtMiniLayers(0.f, 100.f, 80.f, 0.5f, 0.2f, wt);
    assert(std::fabs(wt[0] - 6.f) < 1e-4f && std::fabs(wt[36 * 2] - 94.f) < 1e-4f);
    float nt3[6] = {0.f, 1.f, 60.f, 0.5f, 1.f, 60.f};
    assert(hitNote(nt3, 2, 0.7f, 60, 0.05f) == 1);
    int rowOf[128]; for (int i = 0; i < 128; i++) rowOf[i] = 127 - i;
    int lOut[8]{};
    assert(lassoNotes(nt3, 2, rowOf, 40.f, 0.f, 20.f, 0.f, 0.f, 60.f * 20.f, 30.f, 68.f * 20.f, lOut) == 2);
    float wmm[4] = {-0.4f, 0.6f, -0.8f, 0.9f};
    float cols[8]{};
    buildWarpedWaveCols(nullptr, 0, wmm, 2, 0, 100, 50.f, 0.f, 50.f, 2.f, 4, cols);
    assert(std::fabs(cols[0] - (-0.4f)) < 1e-4f && std::fabs(cols[1] - 0.6f) < 1e-4f);
    return 0;



}
