package com.minidaw.app

/** JNI-мост к C++ движку. Коды команд совпадают с enum Op в Engine.h. */
object Native {
    init {
        try { System.loadLibrary("minidaw") }   // Android; Desktop при запуске из Gradle (-Djava.library.path)
        catch (e: UnsatisfiedLinkError) {
            // Desktop, упакованное приложение (createDistributable): библиотека лежит в каталоге ресурсов Compose.
            // System.mapLibraryName даёт libminidaw.so / minidaw.dll / libminidaw.dylib в зависимости от ОС.
            val dir = System.getProperty("compose.application.resources.dir") ?: throw e
            System.load(java.io.File(dir, System.mapLibraryName("minidaw")).absolutePath)
        }
    }

    const val SNAP_HDR = 16
    const val SNAP_TRK = 9
    const val MAX_TRACKS = 128
    const val MAX_SCENES = 128
    const val SNAP_SIZE = SNAP_HDR + MAX_TRACKS * SNAP_TRK

    // операции
    const val OP_PLAY = 1; const val OP_STOP = 2; const val OP_BPM = 3; const val OP_GLOBALQ = 4; const val OP_METRO = 5
    const val OP_LAUNCH = 10; const val OP_RELEASE = 11; const val OP_STOP_TRACK = 12; const val OP_STOP_ALL = 13; const val OP_LAUNCH_SCENE = 14
    const val OP_MASTER_FX = 120
    const val OP_TRK_SET = 20; const val OP_RET_SET = 21; const val OP_MASTER_SET = 22; const val OP_SCENE_BPM = 23
    const val OP_TRK_CREATE = 25; const val OP_TRK_DELETE = 26
    const val OP_CLIP_SET = 30; const val OP_CLIP_CLEAR = 31
    const val OP_INST_SET = 40; const val OP_NOTE_ON = 43; const val OP_NOTE_OFF = 44; const val OP_ALL_OFF = 45; const val OP_MIDI_REC = 47
    const val OP_FX_SET = 51; const val OP_FX_BYPASS = 52; const val OP_FX_EXT = 53; const val OP_FX_MOVE = 54
    const val OP_ARR_PUT = 80; const val OP_ARR_ON = 81; const val OP_ARR_REC = 82; const val OP_SEEK = 83; const val OP_WARP_MK = 84
    const val OP_MOD_SET = 60; const val OP_ROUTE_SET = 61; const val OP_ROUTE_CLEAR = 62

    // параметры трека (OP_TRK_SET)
    const val T_VOL = 0; const val T_PAN = 1; const val T_SENDA = 2; const val T_SENDB = 3; const val T_ACTIVE = 4; const val T_SOLO = 5
    const val T_XF = 6; const val T_ARM = 7; const val T_MON = 8; const val T_STRIP = 9; const val T_CUT = 10; const val T_RES = 11
    const val T_DRIVE = 12; const val T_PARENT = 13; const val T_TYPE = 14; const val T_FROZEN = 15; const val T_DELAY = 16; const val T_PREA = 17; const val T_PREB = 18; const val T_SENDS_ONLY = 19; const val T_IN_SRC = 44; const val T_OUT_DST = 45

    // параметры клипа (OP_CLIP_SET)
    const val C_GAIN = 0; const val C_TRANSPOSE = 1; const val C_LOOP = 2; const val C_WARP = 4; const val C_LEN = 5; const val C_LMODE = 6
    const val C_LEGATO = 7; const val C_LQ = 8; const val C_ACTA = 9; const val C_ACTB = 10; const val C_CHANCE = 11; const val C_REPEATS = 12
    const val C_RELEASE = 13; const val C_START = 14; const val C_REVERSE = 15; const val C_BPM = 16; const val C_DETUNE = 17; const val C_ENV = 18; const val C_ENVD = 19; const val C_LSTART = 20; const val C_FADE = 21; const val C_FADEIN = 22; const val C_LEND = 23
    const val C_BENV = 24; const val C_BMODE = 25; const val C_FORM = 26; const val C_PENV = 27   // Beats Envelope / →| ⇄; Complex Pro Formants / Envelope

    external fun nativeStart(input: Boolean): Boolean
    external fun nativeSetInput(on: Boolean): Boolean
    external fun nativeXRuns(): Int
    external fun nativePerf(out: FloatArray)
    external fun nativePerfReset()
    external fun nativeSetBufferMode(mode: Int): Int
    /** Desktop: список устройств "P:<имя>" (вывод) и "C:<имя>" (ввод); индекс считается внутри своего вида. На Android пусто. */
    external fun getAudioDevices(): Array<String>
    /** Desktop: выбор устройств (-1 = по умолчанию), частота 44100/48000, буфер в кадрах (0 = по режиму Low/Normal/Safe). */
    external fun setAudioConfig(playbackIndex: Int, captureIndex: Int, sampleRate: Int, bufferFrames: Int): Boolean
    external fun nativeScrubs(): Int
    external fun nativeCheckInput()
    /** Единый реестр параметров: scope 0 track, 1 returnA, 2 returnB, 3 master. */
    external fun paramSet(scope: Int, obj: Int, idx: Int, v: Float): Boolean
    external fun paramFormat(scope: Int, idx: Int, v: Float): String
    external fun analyzerEnable(on: Boolean)
    // музыкальная теория (Theory.h)
    // режим сэмплера для аудиоклипа
    external fun sliceClip(t: Int, s: Int, mode: Int, param: Int, sens: Float, out: IntArray): Int
    external fun clipToSampler(t: Int, s: Int, dt: Int, root: Int, playMode: Int, sliceMode: Int, param: Int, sens: Float): Boolean
    external fun theoryScales(): String
    external fun theoryScaleMask(scale: Int, root: Int): Int
    external fun theoryDiatonic(root: Int, scale: Int, ext: Int): String
    external fun theoryBuild(spec: String, out: FloatArray): String
    external fun theoryAnalyze(data: FloatArray, count: Int, lenBeats: Float, step: Float): String
    external fun theoryDetect(pitches: IntArray, flats: Boolean): String
    external fun nativeStop()
    external fun cmd(op: Int, a: Int, b: Int, c: Int, f1: Float, f2: Float)
    external fun snapshot(out: FloatArray)
    external fun clipStream(t: Int, s: Int, pathL: String, pathR: String?, frames: Int, bars: Float): Boolean
    external fun setClipAudio(t: Int, s: Int, data: FloatArray, frames: Int, ch: Int, rate: Int, bars: Float): Boolean
    external fun setClipNotes(t: Int, s: Int, data: FloatArray, count: Int, lenBeats: Float): Boolean
    external fun consolidateMidi(t: Int, dstSlot: Int, s0: Float, s1: Float): Boolean
    external fun getNotes(t: Int, s: Int, out: FloatArray): Int
    external fun seqPut(t: Int, s: Int, data: FloatArray?, lenBeats: Float): Boolean
    external fun seqFromNotes(t: Int, s: Int): Boolean
    external fun seqToNotes(t: Int, s: Int): Boolean
    external fun seqGet(t: Int, s: Int, out: FloatArray): Int
    external fun seqSet(t: Int, s: Int, packed: Int, v: Float)
    external fun getClipInfo(t: Int, s: Int, out: FloatArray): Boolean
    external fun trackCfg(t: Int, out: FloatArray): Boolean
    external fun projectCfg(out: FloatArray)
    external fun duplicateClip(t: Int, s: Int, t2: Int, s2: Int): Boolean
    external fun captureScene(dst: Int)
    external fun setInstrument(t: Int, type: Int)
    external fun setEffect(t: Int, slot: Int, type: Int)
    external fun setInstrumentSample(t: Int, data: FloatArray, frames: Int, ch: Int, rate: Int, root: Int): Boolean
    external fun armBuffer(t: Int)
    // Wavetable
    external fun instTable(t: Int, slot: Int, data: FloatArray, len: Int, frameSize: Int, mode: Int, name: String): Int
    external fun tableFrames(t: Int, slot: Int): Int
    external fun fxMeters(t: Int, out: FloatArray)
    external fun tableEditFrame(t: Int, slot: Int, frame: Int, data: FloatArray): Int
    external fun tableFrame(t: Int, slot: Int, pos: Float, out: FloatArray): Boolean
    external fun tableSpectrum(t: Int, slot: Int, pos: Float, out: FloatArray): Boolean
    external fun instExt(t: Int, out: FloatArray): Boolean
    external fun fxExt(t: Int, slot: Int, out: FloatArray): Boolean
    external fun loopletToClip(t: Int, slot: Int, dstTrack: Int, dstScene: Int): Boolean
    /** Vocal Strip: запуск Auto-Set Gain (ext 1). Значение не сохраняется в сессии: ядро читает индекс как 0. */
    fun vocalAutoSet(t: Int, slot: Int) = c(OP_FX_EXT, t, slot, 1, 1f)
    external fun buildDemo()
    external fun cancelRender()
    external fun openFd(path: String): Int   // Desktop: дескриптор для exportToFd (Android берёт fd у MediaStore)
    external fun exportToFd3(fd: Int, source: Int, srcTrack: Int, startScene: Int, beats: Double, tail: Double, pre: Boolean, ign: Boolean, bits: Int, dither: Boolean, normMode: Int, targetLufs: Float, incMasterFx: Boolean, sampleRate: Int): Int
    external fun exportToFd2(fd: Int, source: Int, srcTrack: Int, startScene: Int, beats: Double, tail: Double, pre: Boolean, ign: Boolean, bits: Int, dither: Boolean, norm: Boolean, sampleRate: Int): Int   // sampleRate: 48000 или 44100
    external fun exportToFd(fd: Int, source: Int, srcTrack: Int, startScene: Int, beats: Double, tail: Double, pre: Boolean, ign: Boolean, bits: Int, dither: Boolean, norm: Boolean): Int
    external fun bounce(source: Int, srcTrack: Int, startScene: Int, beats: Double, tail: Double, pre: Boolean, dstTrack: Int, dstSlot: Int): Int
    external fun bounce2(source: Int, srcTrack: Int, startScene: Int, beats: Double, tail: Double, pre: Boolean, dstTrack: Int, dstSlot: Int, wrap: Boolean): Int
    external fun bounceDry(source: Int, srcTrack: Int, startScene: Int, beats: Double, tail: Double, dstTrack: Int, dstSlot: Int, wrap: Boolean): Int

    external fun strudelCompile(code: String, out: FloatArray): String
    external fun arrPut(places: FloatArray, nPlaces: Int, lanes: FloatArray, laneFloats: Int): Boolean
    external fun arrPoll(out: FloatArray): Int
    external fun analyzerStats(out: FloatArray)
    external fun analyzerScope(l: FloatArray, r: FloatArray, n: Int)
    external fun analyzerReset()
    // --- анализаторы (Meters.h)
    external fun metersFftSize(n: Int)
    external fun metersFftSizeGet(): Int
    external fun scopeSource(src: Int)
    external fun metersCfg(channel: Int, slope: Float, attack: Float, release: Float, holdFall: Float)
    external fun metersSpectrum(out: FloatArray, clearPeaks: Boolean)
    external fun metersSpectrogram(out: FloatArray, floorDb: Float)
    external fun metersTargetPcm(pcm: FloatArray, n: Int, sr: Float): Boolean
    external fun metersTargetFromAverage(): Boolean
    external fun metersTargetClear()
    external fun metersResetAverage()
    external fun metersScope(out: FloatArray, points: Int, winLen: Int, periods: Float, track: Boolean, info: FloatArray)
    external fun metersVector(xs: FloatArray, ys: FloatArray, band: FloatArray, n: Int, mode: Int)
    external fun metersStats(out: FloatArray)
    external fun metersWave(out: FloatArray, cols: Int): Int
    external fun metersWaveSide(out: FloatArray, cols: Int): Int
    external fun metersCapture(seconds: Int, sr: Int): Boolean
    external fun metersSave(path: String, seconds: Float): Int
    external fun audioFeatures(pcm: FloatArray, frames: Int, channels: Int, rate: Int, out16: FloatArray)
    external fun audioSimilarity(a: FloatArray, b: FloatArray): Float
    // --- Tree Arrangement: setSections(данные по SEC_ROW float на узел), sectionCmd(0 on/off, 1 launch, 2 queue, 3 branch, 4 fill(a=узел, b=удержание), 5 stop), sectionState(cur, overlay, pending, phase)
    const val SEC_ROW = 26 + 48 * 4
    // --- внешние MIDI-контроллеры и MIDI Learn (ID параметров - из реестра Params.h)
    external fun midiSetTrack(t: Int)
    external fun midiIn(status: Int, d1: Int, d2: Int): Int
    external fun midiLastCc(): Int
    external fun midiLearn(id: Int)
    external fun midiLearning(): Int
    external fun midiBind(ch: Int, cc: Int, id: Int)
    external fun midiUnbindId(id: Int)
    external fun midiMapClear()
    external fun midiMapList(out: IntArray): Int
    external fun paramId(scope: Int, obj: Int, idx: Int): Int
    external fun paramCount(scope: Int): Int
    external fun paramName(scope: Int, index: Int): String
    external fun paramIdx(scope: Int, index: Int): Int
    external fun swapClips(t: Int, s: Int, t2: Int, s2: Int): Boolean
    external fun cropClip(t: Int, s: Int): Boolean
    external fun duplicateLoop(t: Int, s: Int): Boolean
    external fun detectTransients(t: Int, s: Int, sens: Float): Boolean
    external fun getTransients(t: Int, s: Int, out: FloatArray): Int
    external fun arrPunch(on: Boolean, inBeat: Float, outBeat: Float)
    external fun arrLoop(on: Boolean, startBeat: Float, endBeat: Float)
    external fun arrBack()
    external fun arrTaken(): Long
    external fun clipEnvPut(t: Int, s: Int, data: FloatArray): Boolean
    external fun masterFx(out: FloatArray)
    external fun masterFxMeters(out: FloatArray)
    external fun midiParse(data: ByteArray, out: FloatArray): Int
    external fun midiBuild(bpm: Double, tsNum: Int, tsDen: Int, title: String, names: Array<String>, channels: IntArray, notes: FloatArray, count: Int): ByteArray
    external fun audioToMidi(t: Int, s: Int, frames: Int, lenBeats: Float, mode: Int, sens: Float, grid: Float, mask: Int, out: FloatArray): Int
    external fun paramHint(scope: Int, idx: Int, ru: Boolean): String
    external fun clipAudio(t: Int, s: Int, frames: Int): FloatArray?
    external fun genomeEvolve(target: FloatArray, n: Int, sr: Int, start: FloatArray, seed: Int, gens: Int, outGenes: FloatArray, errHist: FloatArray): Int
    external fun genomeProgress(): Int
    external fun genomeCancel()
    external fun harmDetect(pitches: IntArray, n: Int, flats: Boolean): String
    external fun harmKey(hist: FloatArray): Int
    external fun harmPad(root: Int, scale: Int, ext: Int, borrow: Boolean, pad: Int, voicing: Int, out: IntArray): Int
    external fun harmExport(spec: FloatArray, pads: IntArray, out: FloatArray): Int
    external fun harmLast(trk: Int, out: IntArray): Int
    external fun harmStepGet(trk: Int, out64: FloatArray): Int
    external fun modStepGet(trk: Int, slot: Int, out20: FloatArray): Int
    external fun captureGet(trk: Int, out: FloatArray, lenOut: FloatArray): Int
    external fun captureCommit(trk: Int, slot: Int, overdub: Boolean): Int
    const val OP_HARM_SET = 132; const val OP_HARM_PAD = 133; const val OP_SCENE_FOLLOW = 136; const val OP_RET_ENV = 137; const val OP_AUTO_REENABLE = 138; const val OP_TRK_ARM_EXCL = 139; const val OP_TRK_SOLO_EXCL = 140
    external fun midiTool(op: Int, data: FloatArray, n: Int, prm: FloatArray, mask: Int, clipLen: Float, out: FloatArray): Int
    external fun setSections(data: FloatArray, count: Int): Boolean
    external fun sectionCmd(action: Int, a: Int, b: Int)
    external fun sectionState(out: FloatArray)
    external fun setArrExportStart(beat: Double)
    external fun splitStems(t: Int, s: Int, dst: IntArray): Boolean
    external fun waveform(t: Int, s: Int, bins: Int, out: FloatArray): Int
    external fun waveformRange(t: Int, s: Int, from: Int, to: Int, bins: Int, out: FloatArray): Int
    external fun gravScope(trk: Int, fxSlot: Int, out8: FloatArray): Boolean
    external fun gravPresetName(idx: Int): String
    external fun gravPresetBank(idx: Int): Int
    external fun gravPresetCount(): Int
    external fun sceneState(out258: FloatArray)
    external fun uiEqGeom(preDb: FloatArray, postDb: FloatArray, tele: FloatArray, selBand: Int, rangeDb: Float, w: Float, h: Float, out1312: FloatArray)
    external fun uiWaveEnv(peaks: FloatArray, bins: Int, x0: Float, w: Float, yTop: Float, h: Float, gain: Float, out: FloatArray)
    external fun uiFreqNorm(f: Float): Float
    external fun uiNormFreq(n: Float): Float
    external fun uiSnapBeat(beat: Float, grid: Float, triplet: Boolean): Float
    external fun uiSnapScale(pitch: Int, root: Int, scaleMask: Int): Int
    external fun uiTrimPlaces(inArr: FloatArray, count: Int, tid: Int, s0: Float, s1: Float, outArr: FloatArray): Int
    external fun presetEncode(trk: Int, slot: Int, kind: Int, name: String): String
    external fun presetDecode(trk: Int, slot: Int, kind: Int, json: String): Boolean
    external fun uiFilterCurve(p0: Float, p1: Float, p2: Float, h: Float, out121: FloatArray)
    external fun uiRackEqCurve(p0: Float, p1: Float, p2: Float, p3: Float, p4: Float, w: Float, h: Float, out127: FloatArray)
    external fun uiWarpMap(mk: FloatArray, count: Int, start: Float, cb: Float): Float
    external fun uiWarpInv(mk: FloatArray, count: Int, start: Float, sb: Float): Float
    external fun uiGridStep(ppb: Float): Float
    external fun uiParseBeat(raw: String): Float
    external fun uiAutoShape(shapeIdx: Int, lo: Float, s0: Float, e0: Float, outPts: FloatArray): Int
    external fun uiSplitPlaces(inArr: FloatArray, count: Int, trackId: Int, at: Float, autoFade: Boolean, outArr: FloatArray): Int
    external fun uiTrimOverlappedPlaces(inArr: FloatArray, count: Int, keepIdx: Int, autoFade: Boolean, outArr: FloatArray): Int
    external fun uiBuildAutoPoly(ptsArr: FloatArray, count: Int, maxBeat: Float, outBV: FloatArray): Int
    external fun uiHitAutoLane(ptsArr: FloatArray, count: Int, beat: Float, outHit2: IntArray)
    external fun uiBuildCompCurve(p0: Float, p1: Float, kneeDb: Float, subMode: Int, h: Float, outY41: FloatArray)
    external fun uiBuildAdsrPreview(a: Float, d: Float, s: Float, r: Float, w: Float, h: Float, pad: Float, outXY10: FloatArray)
    external fun uiBuildWtMiniLayers(x0: Float, tw: Float, h: Float, pos: Float, warp: Float, outXY518: FloatArray)
    external fun uiHitNote(notes3: FloatArray, count: Int, beat: Float, pitch: Int, tol: Float): Int
    external fun uiLassoNotes(notes3: FloatArray, count: Int, rowOf128: IntArray, bw: Float, sx: Float, rh: Float, sy: Float, l: Float, t: Float, r: Float, b: Float, outIdx: IntArray): Int
    external fun uiWarpedWaveCols(mkArr: FloatArray, mkCount: Int, waveArr: FloatArray, nb: Int, fa: Int, fb: Int, srcFpb: Float, vs: Float, ppb: Float, len: Float, widthPx: Int, outMinMax2: FloatArray)
    external fun sessionMasterJson(): String
    external fun sessionTrackJson(trk: Int): String
    external fun sessionClipNotesJson(trk: Int, scene: Int): String
    external fun sessionApplyMaster(json: String)
    external fun sessionApplyClipNotes(trk: Int, scene: Int, notesJson: String, lenBeats: Float): Int
    external fun sessionSeqToJson(d: FloatArray): String
    external fun sessionSeqFromJson(json: String, outPack: FloatArray)
    external fun sessionMidiMapToJson(bindings: IntArray, count: Int): String
    external fun sessionMidiMapFromJson(json: String, outRows5: IntArray): Int
    external fun metaList(cat: Int, idx: Int): String
    external fun helpDescribe(key: String, isRu: Boolean): String
    external fun pfmtFx(type: Int, idx: Int, v: Float): String
    external fun pfmtSampler(idx: Int, v: Float): String
    external fun pfmtWt(idx: Int, v: Float): String
    external fun pfmtCompLabel(cMode: Int, idx: Int, fallback: String): String
    external fun pfmtComp(cMode: Int, idx: Int, v: Float): String
    external fun uiSnapPitch(p: Int, low: Int, high: Int, mask: Int, lock: Boolean): Int
    external fun uiRollRows(used: IntArray, low: Int, high: Int, mask: Int, mode: Int, outRows: IntArray): Int
    external fun pfmtFxEdit(type: Int, idx: Int, v: Float, out6: FloatArray): String
    external fun pfmtFxInv(type: Int, idx: Int, x: Float): Float
    external fun notesToStrudel(notes9: FloatArray, count: Int, lenBeats: Float): String
    external fun uiMacroCurve(curve: Int, x: Float): Float
    external fun uiFindModRoute(cfg: FloatArray, src: Int, tgt: Int, slot: Int, param: Int): Int
    external fun uiFreeModRoute(cfg: FloatArray): Int
    external fun uiKnobMods(cfg: FloatArray, tgt: Int, slot: Int, param: Int, scale: Float, out48: FloatArray): Int
    external fun midiPreviewEvents(notes4: FloatArray, nNotes: Int, out4: FloatArray): Int
    external fun wavProbe(path: String): Double
    external fun wavDecode(path: String, maxSec: Int, meta3: IntArray): FloatArray?
    external fun wavStream(wavPath: String, pathL: String, pathR: String, peaks2048: FloatArray, meta2: IntArray): Boolean
    external fun collectMidiPack(trkIds: IntArray, useArr: Boolean, rangeOnly: Boolean, selS: Float, selE: Float, places5: FloatArray, nPlaces: Int): FloatArray
    external fun uiTreeLayout(ids: IntArray, parents: IntArray, flags: IntArray, n: Int, outXYH: FloatArray)
    external fun uiTunnelInit(st: FloatArray)
    external fun uiTunnelStep(st: FloatArray, spec: FloatArray, nb: Int, speedMul: Float, dt: Float)
    external fun clipEnvToJson(packed: FloatArray): String
    external fun clipEnvFromJson(json: String): FloatArray
    external fun slicerBuildNotes(ext: FloatArray, out64: FloatArray): Int
    external fun slicerGenRhythm(ext: FloatArray, mode: Int, presetIdx: Int, seed: Int): Int
    external fun appendChordNotes(cur4: FloatArray, nCur: Int, pitches: IntArray, curLen: Float, vel: Float, out4: FloatArray, outLen1: FloatArray): Int
    external fun midiBytesIn(data: ByteArray, offset: Int, count: Int, runState1: IntArray): Boolean

    fun c(op: Int, a: Int = 0, b: Int = 0, c: Int = 0, f1: Float = 0f, f2: Float = 0f) = cmd(op, a, b, c, f1, f2)
    fun trk(t: Int, param: Int, v: Float) = cmd(OP_TRK_SET, t, param, 0, v, 0f)
    fun clip(t: Int, s: Int, param: Int, v: Float) = cmd(OP_CLIP_SET, t, s, param, v, 0f)
}
