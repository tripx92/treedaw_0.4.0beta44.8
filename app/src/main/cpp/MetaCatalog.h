#pragma once
// MetaCatalog.h — единый C++20 справочник имён устройств, параметров инструментов/FX и перечислений DAW.
#include <string>
#include <vector>

namespace mdaw::meta {

inline std::string joinSep(const std::vector<const char*>& items) {
    std::string out;
    for (size_t i = 0; i < items.size(); ++i) {
        if (i) out.push_back('\n');
        out += items[i];
    }
    return out;
}

// cat:
// 0: enums (idx: 0 quant, 1 launchMode, 2 legato, 3 clipEnv, 4 actions, 5 release, 6 warp, 7 inst, 8 fx, 9 modType, 10 lfoShape, 11 modTarget, 12 div, 13 drumPads)
// 1: instParams (idx: 0..14)
// 2: fxParams (idx: 0..28)
inline std::string queryList(int cat, int idx) {
    if (cat == 0) {
        switch (idx) {
            case 0: return joinSep({"None", "1/16", "1/8", "1/4", "1/2", "1 Bar", "2 Bars", "4 Bars", "8 Bars"});
            case 1: return joinSep({"Trigger", "Gate", "Toggle", "Repeat"});
            case 2: return joinSep({"From start", "Continue", "Synced"});
            case 3: return joinSep({"Env: Off", "Env: Fade In", "Env: Fade Out", "Env: Duck", "Env: Tremolo", "Env: Gate"});
            case 4: return joinSep({"None", "Stop", "Again", "Previous", "Next", "First", "Last", "Any", "Other"});
            case 5: return joinSep({"None", "Stop", "Return", "Next", "Previous"});
            case 6: return joinSep({"Off", "Re-Pitch", "Beats", "Tones", "Texture", "Complex", "Complex Pro"});
            case 7: return joinSep({"Analog Poly", "Hybrid", "Wave Morph", "FM Four", "Drum Kit", "Sampler", "Pluck", "Wavetable", "Pure Sub", "Genome", "Drum Synth", "Vortex 4", "Slicer", "GravSynth", "Harmonic Ascend"});
            case 8: return joinSep({"Filter", "Compressor", "EQ", "Saturator", "Bitcrush", "Chorus", "Phaser", "Flanger", "Delay", "Reverb", "Tremolo/Pan", "Gate", "Pump", "Utility", "Stutter", "Ring Mod", "Limiter", "OTT", "Multi-FX / OTT", "Phase Disperser", "Morph Rack", "Beat Repeat", "Vocal Strip", "EQ Eight", "Looplet", "MB / M-S Rack", "S4BR", "Studio EQ", "GravFX"});
            case 9: return joinSep({"Off", "LFO", "Steps", "Env Follow", "Macro", "Velocity", "Clip Pos"});
            case 10: return joinSep({"Sine", "Tri", "Saw", "Square", "S&H", "Smooth"});
            case 11: return joinSep({"Off", "Volume", "Pan", "Send A", "Send B", "Strip Cut", "FX Param", "Inst Param"});
            case 12: return joinSep({"16", "8", "4", "2", "1", "1/2", "1/4", "1/8"});
            case 13: return joinSep({"Kick", "Kick 808", "Snare", "Snare 2", "Clap", "Rim", "Hat C", "Hat O", "Shaker", "Crash", "Tom L", "Tom M", "Tom H", "Cowbell", "Conga", "Zap"});
            default: return "";
        }
    }
    if (cat == 1) {
        switch (idx) {
            case 0: case 1: return joinSep({"Osc1 Shape", "Osc2 Shape", "Osc2 Mix", "Osc2 Detune", "Sub", "Unison", "Spread", "Cutoff", "Reso", "Env>Cut", "Attack", "Decay", "Sustain", "Release", "Shape Amt", "Volume"});
            case 2: return joinSep({"Table A", "Table B", "Morph A>B", "B Detune", "Sub", "Unison", "Spread", "Cutoff", "Reso", "Env>Cut", "Attack", "Decay", "Sustain", "Release", "Twist", "Volume"});
            case 3: return joinSep({"Algorithm", "Ratio 1", "Ratio 2", "Ratio 3", "Ratio 4", "Mod 2", "Mod 3", "Mod 4", "Feedback", "Attack", "Decay", "Sustain", "Release", "Mod Env", "Detune", "Volume"});
            case 4: return joinSep({"Kick Tune", "Kick Decay", "Snare Tone", "Snare Decay", "Hat Decay", "Tom Tune", "Perc Tune", "Drive", "Volume"});
            case 5: return joinSep({"Start", "Loop", "Tune", "Cutoff", "Reso", "Env>Cut", "Attack", "Decay", "Sustain", "Release", "Volume", "Mode (Classic/1-Shot/Slice)", "End", "Gate"});
            case 6: return joinSep({"Bright", "Decay", "Pick Color", "Stereo", "Volume"});
            case 7: return joinSep({"Pos A", "Pos B", "Osc B Mix", "B Detune", "Sub", "Unison", "Detune", "Cutoff", "Reso", "Env>Cut", "Attack", "Decay", "Sustain", "Release", "Warp A", "Volume"});
            case 8: return joinSep({"Wave", "Octave", "Harm 2", "Harm 3", "H.Tone", "Punch", "Punch Time", "Sub Drive", "LPF", "Attack", "Decay", "Sustain", "Release", "Duck", "Duck Rel", "Volume"});
            case 9: return joinSep({"Atonality", "Release", "Tone", "Tuning", "Volume"});
            case 10: return "Volume";
            case 11: return joinSep({"Cutoff 1", "Reso 1", "Cutoff 2", "Reso 2", "Env2>Cut", "Osc1 Det", "Osc2 Det", "FM / CtrlA", "X-Comp", "Warm", "Attack", "Decay", "Sustain", "Release", "LFO Amt", "Volume"});
            case 12: return joinSep({"Gate", "Tight", "Rnd Pitch", "Chance", "Pitch", "Grid", "Steps", "Volume"});
            case 13: return joinSep({"Mass Ratio q", "Kerr Spin", "Ringdown", "Space Drone", "Merger Sub", "Horizon Drive", "QNM Filter", "QNM Bell", "Attack", "Decay", "Sustain", "Release", "Out Gain", "Bank", "Preset", "Inspiral Time"});
            case 14: return joinSep({"Glide", "Profile", "Span", "Layers", "Timbre", "Cutoff", "Space", "Env"});
            default: return "";
        }
    }
    if (cat == 2) {
        switch (idx) {
            case 0: return joinSep({"Cutoff", "Reso", "Mode", "LFO Amt", "LFO Rate", "Drive", "Mix"});
            case 1: return joinSep({"Thresh", "Ratio", "Attack", "Release", "Makeup", "Mix"});
            case 2: return joinSep({"Low", "Mid", "Mid Freq", "Mid Q", "High", "Low Cut"});
            case 3: return joinSep({"Drive", "Type", "Tone", "Output", "Mix"});
            case 4: return joinSep({"Bits", "Downsample", "Mix"});
            case 5: return joinSep({"Rate", "Depth", "Delay", "Mix"});
            case 6: return joinSep({"Rate", "Depth", "Feedback", "Center", "Mix"});
            case 7: return joinSep({"Rate", "Depth", "Feedback", "Mix"});
            case 8: return joinSep({"Time", "Feedback", "Tone", "PingPong", "Mix"});
            case 9: return joinSep({"Size", "Damp", "Width", "Mix"});
            case 10: return joinSep({"Rate", "Depth", "Mode", "Shape"});
            case 11: return joinSep({"Thresh", "Release", "Floor"});
            case 12: return joinSep({"Rate", "Depth", "Curve", "Offset"});
            case 13: return joinSep({"Gain", "Width", "Pan", "Mono"});
            case 14: return joinSep({"Grid", "Chance", "Interval", "Mix"});
            case 15: return joinSep({"Freq", "Mix"});
            case 16: return joinSep({"Gain", "Ceiling", "Release"});
            case 17: return joinSep({"Depth", "Time", "In", "Out", "Upward", "Downward", "Low gain", "High gain"});
            case 18: return "Mix";
            case 19: return joinSep({"Amount", "Freq", "Pinch", "Spread", "Mix"});
            case 20: return joinSep({"Morph", "Mix", "Output"});
            case 21: return joinSep({"Interval", "Offset", "Grid", "Variation", "Chance", "Gate", "Pitch", "Pitch Decay"});
            case 22: return joinSep({"Output", "Mix"});
            case 24: return joinSep({"Feedback", "Input", "Mix"});
            case 26: return joinSep({"Rate", "Depth", "Polarization", "Stereo Phase", "Mode", "Sensitivity", "Drive", "Mix"});
            default: return "";
        }
    }
    if (cat == 3) {
        if (idx == 0) return joinSep({"Phonk: Drift Cowbell (130 BPM)", "Phonk: 808 Bassline (130 BPM)", "Trap: Hi-Hat Rolls (140 BPM)", "DnB: 2-Step Beat (175 BPM)", "DnB: Reese / Neuro Bass (175 BPM)", "DnB: Liquid FM Arp (174 BPM)", "DnB: Jungle Chop (172 BPM)", "Tech House: Club Groove (126 BPM)", "Tech House: Rolling Bass (126 BPM)", "Techno: Acid 303 (132 BPM)", "Techno: Industrial Rumble (132 BPM)", "Dubstep: Half-Time Wobble (140 BPM)", "Dubstep: Wobble Bass (140 BPM)", "UK Garage: 2-Step Shuffle (130 BPM)", "UK Garage: FM Chord Stabs (130 BPM)", "Lo-Fi: Chill Chords (85 BPM)", "Synthwave: Outrun Bass (118 BPM)", "Synthwave: Outrun Arp (118 BPM)", "Funk: Electro-Funk Octaves (114 BPM)", "Funk: Slap Bass (110 BPM)", "Funk: 16th Groove Beat (110 BPM)", "Funk: Wah-Wah Pluck Guitar (108 BPM)", "Funk: Clavinet Stabs (112 BPM)", "Prog House: Pluck Chords (128 BPM)", "Prog House: Melodic Arp (126 BPM)", "Prog House: Deep Pulse Bass (126 BPM)", "Psytrance: Full-On Triplets (140 BPM)", "Psytrance: Rolling Bass 16ths (138 BPM)", "Psytrance: Kick & Offbeat (138 BPM)", "Psytrance: Forest / Goa Lead (142 BPM)"});
        if (idx == 1) return joinSep({"s(\"bd*4, cb ~ [cb cb] ~ cb ~ cb [~ cb], [~ hh]*4\").gain(0.9)", "s(\"808 ~ [~ 808] ~ 808 ~ ~ [808 808], ~ ~ ~ ~ cp ~ ~ ~, hh*8\")", "s(\"808(3,8), ~ ~ ~ ~ sn ~ ~ ~, hh*8 hh*8 [hh*6 hh*3] hh*8\")", "s(\"bd [~ bd] sn [~ bd], hh*16, <~ ~ ~ [~ cp*2]>\")", "note(\"c1 [~ c1] eb1 <g1 f1>\").s(\"wavetable\").lpf(sine.range(160, 2200))", "n(\"<[0 3 7 10 12 10 7 3] [8 12 15 19 20 19 15 12] [5 8 12 15 17 15 12 8] [7 11 14 17 19 17 14 11]>\").s(\"fm\").lpf(1600).gain(0.75)", "s(\"bd [~ bd] sn [~ bd] [~ sn] bd sn [rm sn], hh*8\").every(4, \"rev\")", "s(\"bd*4, ~ cp ~ cp, [~ oh]*4, hh*8\").gain(0.9)", "note(\"[~ c2 ~ c2] [~ c2 eb2 ~] [~ c2 ~ g1] [~ c2 bb1 ~]\").s(\"sawtooth\").lpf(sine.range(250, 1400))", "note(\"c2 c2 [c3 c2] eb2 c2 [g2 c2] c3 c2\").s(\"sawtooth\").lpf(sine.range(300, 3000)).fast(2)", "s(\"bd*4, [~ rm]*4, ~ fx ~ ~, hh*16?\").gain(0.9)", "s(\"bd ~ sn ~, hh*8?\")", "note(\"c1 [c1 c1] ~ c1 eb1 [~ eb1] ~ f1\").s(\"wavetable\").lpf(sine.range(120, 2000))", "s(\"bd [~ ~ bd] sn [~ bd], [~ hh]*4, ~ ~ ~ [~ cp]\")", "note(\"~ [c4,eb4,g4,bb4] ~ [~ [f4,ab4,c5]]\").s(\"fm\").lpf(2400).gain(0.8)", "note(\"<[c3,eb3,g3,bb3] [f3,ab3,c4,eb4] [ab2,c3,eb3,g3] [g2,b2,d3,f3]>*2?\").s(\"pluck\").lpf(1200).gain(0.7)", "note(\"c2*8\").s(\"sawtooth\").lpf(sine.range(300, 1100))", "n(\"0 4 7 12 7 4 0 -5\").add(60).s(\"sawtooth\").lpf(2600).gain(0.8)", "note(\"c2 c3 [~ c2] c3 eb2 eb3 [f2 g2] bb2\").s(\"square\").lpf(sine.range(400, 1900))", "note(\"c2 c3 [~ c2] c3 [~ eb2] c3 g2 [bb2 c3]\").s(\"sawtooth\").lpf(sine.range(500, 2200))", "s(\"bd [~ bd] sn [~ bd] [~ bd] bd sn [~ sn?], hh*16\")", "note(\"[c4,eb4,g4,bb4](3,8) [~ [c4,eb4,g4,bb4]]*2\").s(\"pluck\").lpf(sine.range(350, 2600)).gain(0.85)", "note(\"~ [c4,eb4,g4,bb4] ~ [c4,eb4,g4,bb4] ~ [c4,eb4,g4,bb4] ~ [f4,ab4,c5]\").s(\"pluck\").lpf(sine.range(800, 3000))", "note(\"<[c3,eb3,g3,bb3] [ab2,c3,eb3,g3] [f2,ab2,c3,eb3] [g2,b2,d3,f3]>*8\").s(\"pluck\").lpf(sine.range(300, 3200)).slow(2)", "n(\"<[0 4 7 11 14 11 7 4] [-2 2 5 9 12 9 5 2]>*2\").add(48).s(\"sawtooth\").lpf(sine.range(250, 2800)).slow(4)", "note(\"c2*8\").s(\"sine\").gain(0.9)", "note(\"[~ c2 c2] [~ c2 c2] [~ eb2 eb2] [~ g1 g1]\").s(\"sawtooth\").lpf(750)", "note(\"[~ c2 c2 c2]*4\").s(\"sawtooth\").lpf(sine.range(300, 1800))", "s(\"bd*4, [~ hh]*4, ~ ~ ~ [~ cp?]\")", "n(\"<0(5,8) 3(5,8) 7(3,8) 10(5,8)>\").add(48).s(\"fm\").lpf(sine.range(600, 4000))"});
        return "";
    }
    if (cat == 4) {
        return joinSep({"Init|0:0,1:0.5,2:0,3:0.5,4:0,5:0,6:0.3,7:0.85,8:0.1,9:0.5,10:0.02,11:0.45,12:0.6,13:0.3,14:0|0:0,1:1,10:0,11:0,36:1,40:0,6:1,15:0", "Reese Bass|0:0.62,1:0.62,2:0.8,3:0.58,4:0.3,5:0.2,6:0.35,7:0.45,8:0.25,9:0.5,10:0.01,11:0.5,12:0.8,13:0.25,14:0|0:0,1:1,36:1,39:0.25,11:0,13:-1,72:1,73:9,74:0.25,48:0.5", "Growl Bass|0:0.2,1:0.6,2:0.6,3:0.52,4:0.4,5:0.1,6:0.25,7:0.5,8:0.4,9:0.5,10:0.01,11:0.4,12:0.8,13:0.2,14:0.2|0:5,1:5,36:1,39:0.4,10:3,72:1,73:1,74:0.6,75:2,76:9,77:0.4,48:1.5,56:3.5", "Vowel Lead|0:0.1,1:0.3,2:0.3,3:0.55,4:0.1,5:0.3,6:0.3,7:0.75,8:0.15,9:0.5,10:0.03,11:0.5,12:0.6,13:0.35,14:0|0:3,1:2,36:0,72:1,73:1,74:0.35,48:0.3", "Glass Pluck|0:0.35,1:0.7,2:0.4,3:0.5,4:0,5:0,6:0.2,7:0.6,8:0.15,9:0.7,10:0,11:0.38,12:0,13:0.4,14:0|0:6,1:2,36:1,28:0,29:0.4,30:0,72:5,73:1,74:-0.5", "Warm Pad|0:0.1,1:0.4,2:0.5,3:0.53,4:0.15,5:0.4,6:0.4,7:0.55,8:0.1,9:0.5,10:0.6,11:0.7,12:0.7,13:0.75,14:0|0:7,1:0,36:0,20:0.9,72:2,73:2,74:0.3,56:0.2"});
    }
    return "";
}

}  // namespace mdaw::meta
