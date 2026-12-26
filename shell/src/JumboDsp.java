package __PACKAGE__;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Streaming 16-bit PCM processing for BCW Jumbo Media Editor.
 *
 * Everything here works on temporary raw PCM files frame by
 * frame or block by block; a long naat, lecture or video
 * soundtrack is never loaded whole into memory.  The only
 * sizeable buffers are delay lines (echo/reverb), one STFT
 * frame for noise reduction, and a capped crossfade tail.
 *
 * Noise reduction is an own spectral-subtraction/Wiener
 * processor, not RNNoise: RNNoise is BSD-3-Clause and small,
 * but it is native C with a separate model download and this
 * app has no NDK build step for it.  Rather than pretend, the
 * UI calls this "Noise reduction" and the report states the
 * limit.  It is still real: noise is estimated from the
 * quietest frames of the chosen region, then each frequency
 * bin is reduced with a kept floor so speech does not turn
 * watery at gentle settings.
 */
public final class JumboDsp {
    private JumboDsp() {}

    public interface Progress {
        void onProgress(int percent);
        boolean cancelled();
    }

    public static final class Cancelled extends Exception {
        public Cancelled() { super("Export cancelled."); }
    }

    /** Raw little-endian signed 16-bit PCM file. */
    public static final class Pcm {
        public File file;
        public int rate;
        public int channels;
        public long frames;
        public Pcm(File file, int rate, int channels, long frames) {
            this.file = file;
            this.rate = rate;
            this.channels = channels;
            this.frames = frames;
        }
        public long durationMs() {
            return rate > 0 ? frames * 1000L / rate : 0;
        }
    }

    public static final class Segment {
        public Pcm pcm;
        public long gapBeforeMs;
        public long crossfadeMs;
        public double volumePercent = 100;
        public long fadeInMs;
        public long fadeOutMs;
    }

    public static final class Track {
        public Pcm pcm;
        public JumboCore.MusicTrack settings;
    }

    // ================= PCM file IO =================

    private static final class Reader {
        final RandomAccessFile raf;
        final int channels;
        final long frames;
        private byte[] block = new byte[0];
        private long blockStart = -1;
        private static final int BLOCK = 65536;

        Reader(Pcm pcm) throws Exception {
            raf = new RandomAccessFile(pcm.file, "r");
            channels = pcm.channels;
            frames = pcm.frames;
        }

        int sample(long frame, int channel) throws Exception {
            if (frame < 0 || frame >= frames) return 0;
            if (blockStart < 0 || frame < blockStart
                    || frame >= blockStart + BLOCK) {
                blockStart = (frame / BLOCK) * BLOCK;
                int want = (int) Math.min(BLOCK, frames - blockStart);
                block = new byte[want * channels * 2];
                raf.seek(blockStart * channels * 2L);
                raf.readFully(block);
            }
            int at = (int) ((frame - blockStart) * channels
                + channel) * 2;
            return (short) ((block[at] & 0xff) | (block[at + 1] << 8));
        }

        void close() {
            try { raf.close(); } catch (Exception ignored) {}
        }
    }

    private static final class Writer {
        final BufferedOutputStream out;
        final int channels;
        long frames;
        private final byte[] buf = new byte[65536];
        private int used;

        Writer(File file, int channels) throws Exception {
            out = new BufferedOutputStream(
                new FileOutputStream(file), 65536);
            this.channels = channels;
        }

        void frame(double[] samples) throws Exception {
            for (int c = 0; c < channels; c++) {
                double v = samples[c];
                // Ordinary samples pass through bit-exact;
                // true overs clamp instead of wrapping.
                if (v > 32767) v = 32767;
                else if (v < -32768) v = -32768;
                int s = (int) Math.round(v);
                if (s > 32767) s = 32767;
                if (s < -32768) s = -32768;
                if (used + 2 > buf.length) flushBuf();
                buf[used++] = (byte) (s & 0xff);
                buf[used++] = (byte) ((s >> 8) & 0xff);
            }
            frames++;
        }

        private void flushBuf() throws Exception {
            out.write(buf, 0, used);
            used = 0;
        }

        void close() throws Exception {
            flushBuf();
            out.close();
        }
    }

    private static void check(Progress progress) throws Cancelled {
        if (progress != null && progress.cancelled()) {
            throw new Cancelled();
        }
    }

    private static void report(Progress progress, long done,
            long total) {
        if (progress != null && total > 0) {
            progress.onProgress((int) Math.max(0,
                Math.min(100, done * 100 / total)));
        }
    }

    public static Pcm copy(Pcm in, File outFile, Progress progress)
            throws Exception {
        BufferedInputStream inStream = new BufferedInputStream(
            new FileInputStream(in.file), 65536);
        BufferedOutputStream out = new BufferedOutputStream(
            new FileOutputStream(outFile), 65536);
        try {
            byte[] buf = new byte[65536];
            long done = 0;
            int n;
            while ((n = inStream.read(buf)) > 0) {
                check(progress);
                out.write(buf, 0, n);
                done += n;
                report(progress, done, Math.max(1, in.file.length()));
            }
            out.close();
            return new Pcm(outFile, in.rate, in.channels, in.frames);
        } finally {
            try { inStream.close(); } catch (Exception ignored) {}
            try { out.close(); } catch (Exception ignored) {}
        }
    }

    /** Copy keep-ranges (milliseconds) into one PCM file. */
    public static Pcm copyRanges(Pcm in, File outFile,
            List<long[]> rangesMs, Progress progress)
            throws Exception {
        Reader reader = new Reader(in);
        Writer writer = new Writer(outFile, in.channels);
        try {
            long total = 0;
            for (long[] range : rangesMs) {
                total += Math.max(0, range[1] - range[0]);
            }
            long doneMs = 0;
            double[] frame = new double[in.channels];
            for (long[] range : rangesMs) {
                long from = Math.max(0,
                    range[0] * in.rate / 1000L);
                long to = Math.min(in.frames,
                    range[1] * in.rate / 1000L);
                for (long f = from; f < to; f++) {
                    if ((f & 0xffff) == 0) {
                        check(progress);
                        report(progress,
                            doneMs + (f - from) * 1000L / in.rate,
                            Math.max(1, total));
                    }
                    for (int c = 0; c < in.channels; c++) {
                        frame[c] = reader.sample(f, c);
                    }
                    writer.frame(frame);
                }
                doneMs += Math.max(0, range[1] - range[0]);
            }
            writer.close();
            return new Pcm(outFile, in.rate, in.channels,
                writer.frames);
        } finally {
            reader.close();
        }
    }

    /** 10 ms peak blocks, for silence analysis. */
    public static int[] blockPeaks(Pcm in, Progress progress)
            throws Exception {
        int blockFrames = Math.max(1, in.rate / 100);
        long blocks = (in.frames + blockFrames - 1) / blockFrames;
        if (blocks > Integer.MAX_VALUE - 8) {
            throw new Exception("That file is too long to analyse.");
        }
        int[] peaks = new int[(int) blocks];
        Reader reader = new Reader(in);
        try {
            for (long b = 0; b < blocks; b++) {
                if ((b & 0x3ff) == 0) {
                    check(progress);
                    report(progress, b, blocks);
                }
                long start = b * blockFrames;
                long end = Math.min(in.frames, start + blockFrames);
                int peak = 0;
                for (long f = start; f < end; f += 2) {
                    for (int c = 0; c < in.channels; c++) {
                        peak = Math.max(peak,
                            Math.abs(reader.sample(f, c)));
                    }
                }
                peaks[(int) b] = peak;
            }
            return peaks;
        } finally {
            reader.close();
        }
    }

    public static List<long[]> silenceRanges(Pcm in,
            double thresholdDb, long minGapMs, long padMs,
            boolean edgesOnly, Progress progress) throws Exception {
        int[] peaks = blockPeaks(in, progress);
        List<long[]> ranges = JumboCore.silenceKeepRanges(peaks,
            10, thresholdDb, minGapMs, padMs, edgesOnly);
        long duration = in.durationMs();
        for (long[] range : ranges) {
            range[0] = Math.max(0, Math.min(duration, range[0]));
            range[1] = Math.max(range[0],
                Math.min(duration, range[1]));
        }
        return ranges;
    }

    // ================= timeline assembly =================

    /**
     * Assemble decoded parts in order with silence gaps,
     * per-part volume/fades and equal-power audio crossfades.
     * All parts must already share rate/channels. Crossfade is
     * capped at 10 seconds so the held tail stays small on a
     * low-memory phone; longer overlaps belong in music tracks.
     */
    public static Pcm assemble(List<Segment> segments, File outFile,
            Progress progress) throws Exception {
        if (segments.isEmpty()) {
            throw new Exception("Add at least one part first.");
        }
        int rate = segments.get(0).pcm.rate;
        int channels = segments.get(0).pcm.channels;
        long maxCrossfade = 0;
        long totalFrames = 0;
        for (int i = 0; i < segments.size(); i++) {
            Segment s = segments.get(i);
            if (s.pcm.rate != rate || s.pcm.channels != channels) {
                throw new Exception(
                    "Timeline parts must be matched before joining.");
            }
            if (s.crossfadeMs > 10000) {
                throw new Exception("Crossfade can be at most "
                    + "10 seconds. Use a music track for a longer "
                    + "overlap.");
            }
            long cross = i == 0 ? 0
                : Math.min(s.crossfadeMs * rate / 1000L,
                    Math.min(s.pcm.frames,
                        segments.get(i - 1).pcm.frames));
            maxCrossfade = Math.max(maxCrossfade, cross);
            totalFrames += Math.max(0, s.gapBeforeMs) * rate / 1000L
                + s.pcm.frames - cross;
        }

        Writer writer = new Writer(outFile, channels);
        // Ring of not-yet-written frames so a crossfade can
        // still fade the previous part's tail.
        int ringSize = (int) Math.max(1, maxCrossfade + 1);
        double[][] ring = new double[ringSize][channels];
        long ringStart = 0;      // timeline frame of ring[0] slot
        long cursor = 0;         // next timeline frame to add
        double[] frame = new double[channels];
        try {
            for (int i = 0; i < segments.size(); i++) {
                Segment s = segments.get(i);
                long gap = Math.max(0, s.gapBeforeMs) * rate / 1000L;
                for (long g = 0; g < gap; g++) {
                    Arrays.fill(frame, 0);
                    cursor = addFrame(writer, ring, ringStart,
                        cursor, frame);
                    ringStart = writer.frames;
                    if ((g & 0xffff) == 0) {
                        check(progress);
                        report(progress, cursor, totalFrames);
                    }
                }
                long cross = i == 0 ? 0
                    : Math.min(s.crossfadeMs * rate / 1000L,
                        Math.min(s.pcm.frames,
                            segments.get(i - 1).pcm.frames));
                long segmentStart = cursor - cross;
                Reader reader = new Reader(s.pcm);
                try {
                    long fadeIn = Math.max(0, s.fadeInMs)
                        * rate / 1000L;
                    long fadeOut = Math.max(0, s.fadeOutMs)
                        * rate / 1000L;
                    double volume = JumboCore.clampPercent(
                        s.volumePercent) / 100.0;
                    for (long f = 0; f < s.pcm.frames; f++) {
                        if ((f & 0xffff) == 0) {
                            check(progress);
                            report(progress, segmentStart + f,
                                totalFrames);
                        }
                        double gain = volume;
                        if (fadeIn > 0 && f < fadeIn) {
                            gain *= f / (double) fadeIn;
                        }
                        if (fadeOut > 0
                                && f >= s.pcm.frames - fadeOut) {
                            gain *= Math.max(0,
                                (s.pcm.frames - f)
                                    / (double) fadeOut);
                        }
                        long at = segmentStart + f;
                        if (cross > 0 && f < cross) {
                            double phase = (f + 1)
                                / (double) (cross + 1);
                            double inGain = Math.sin(
                                phase * Math.PI / 2);
                            double outGain = Math.cos(
                                phase * Math.PI / 2);
                            int slot = slot(ringSize, at);
                            for (int c = 0; c < channels; c++) {
                                ring[slot][c] = ring[slot][c]
                                    * outGain
                                    + reader.sample(f, c)
                                        * gain * inGain;
                            }
                        } else {
                            for (int c = 0; c < channels; c++) {
                                frame[c] = reader.sample(f, c)
                                    * gain;
                            }
                            cursor = addFrame(writer, ring,
                                ringStart, at, frame);
                            ringStart = writer.frames;
                        }
                    }
                    cursor = Math.max(cursor,
                        segmentStart + s.pcm.frames);
                } finally {
                    reader.close();
                }
            }
            // Flush the held tail.
            while (writer.frames < cursor) {
                int slot = slot(ringSize, writer.frames);
                writer.frame(ring[slot]);
                Arrays.fill(ring[slot], 0);
            }
            writer.close();
            return new Pcm(outFile, rate, channels, writer.frames);
        } finally {
            try { writer.out.close(); } catch (Exception ignored) {}
        }
    }

    private static int slot(int ringSize, long timelineFrame) {
        return (int) (timelineFrame % ringSize);
    }

    /** Add one frame at the cursor; frames older than the
     *  ring are written out. Returns the new cursor. */
    private static long addFrame(Writer writer, double[][] ring,
            long ringStart, long at, double[] frame)
            throws Exception {
        while (writer.frames <= at - ring.length) {
            int slot = slot(ring.length, writer.frames);
            writer.frame(ring[slot]);
            Arrays.fill(ring[slot], 0);
        }
        int slot = slot(ring.length, at);
        System.arraycopy(frame, 0, ring[slot], 0, frame.length);
        return at + 1;
    }

    // ================= mixing =================

    /**
     * Mix added music/effect tracks under/over the main PCM.
     * Each track has its own region, source range, volume,
     * fades, repeat, automation points and sidechain ducking
     * against the main sound. Output length is the main length:
     * a music region never silently extends the file.
     */
    public static Pcm mix(Pcm main, List<Track> tracks,
            File outFile, Progress progress) throws Exception {
        if (tracks.isEmpty()) return copy(main, outFile, progress);
        Reader mainReader = new Reader(main);
        List<Reader> readers = new ArrayList<Reader>();
        double[] duckGain = new double[tracks.size()];
        Arrays.fill(duckGain, 1.0);
        Writer writer = new Writer(outFile, main.channels);
        try {
            for (Track track : tracks) {
                if (track.pcm.rate != main.rate
                        || track.pcm.channels != main.channels) {
                    throw new Exception("Music tracks must be "
                        + "matched to the main sound before mixing.");
                }
                readers.add(new Reader(track.pcm));
            }
            int block = Math.max(1, main.rate / 100); // 10 ms
            double[] frame = new double[main.channels];
            for (long start = 0; start < main.frames;
                    start += block) {
                if ((start & 0xffff) < block) {
                    check(progress);
                    report(progress, start, main.frames);
                }
                long end = Math.min(main.frames, start + block);
                // Main loudness for ducking (mono RMS).
                double sumSq = 0;
                int counted = 0;
                for (long f = start; f < end; f += 2) {
                    double mono = 0;
                    for (int c = 0; c < main.channels; c++) {
                        mono += mainReader.sample(f, c);
                    }
                    mono /= main.channels;
                    sumSq += mono * mono;
                    counted++;
                }
                double rms = counted > 0
                    ? Math.sqrt(sumSq / counted) / 32768.0 : 0;
                long blockMs = start * 1000L / main.rate;
                double[] trackGain = new double[tracks.size()];
                for (int i = 0; i < tracks.size(); i++) {
                    JumboCore.MusicTrack s = tracks.get(i).settings;
                    double target = s.duckEnabled
                        ? JumboCore.duckTargetGain(rms,
                            s.duckThresholdDb, s.duckPercent)
                        : 1.0;
                    duckGain[i] = JumboCore.smoothGain(duckGain[i],
                        target, s.duckAttackMs, s.duckReleaseMs, 10);
                    trackGain[i] = JumboCore.automationGain(
                        s.automation, blockMs,
                        s.volumePercent) * duckGain[i];
                }
                for (long f = start; f < end; f++) {
                    long atMs = f * 1000L / main.rate;
                    for (int c = 0; c < main.channels; c++) {
                        frame[c] = mainReader.sample(f, c);
                    }
                    for (int i = 0; i < tracks.size(); i++) {
                        Track track = tracks.get(i);
                        JumboCore.MusicTrack s = track.settings;
                        long regionEnd = s.timelineEndMs
                                > s.timelineStartMs
                            ? s.timelineEndMs : main.durationMs();
                        if (atMs < s.timelineStartMs
                                || atMs >= regionEnd) {
                            continue;
                        }
                        long sourceStart = Math.max(0,
                            s.sourceStartMs) * main.rate / 1000L;
                        long sourceEnd = s.sourceEndMs
                                > s.sourceStartMs
                            ? Math.min(track.pcm.frames,
                                s.sourceEndMs * main.rate / 1000L)
                            : track.pcm.frames;
                        long sourceLength = sourceEnd - sourceStart;
                        if (sourceLength <= 0) continue;
                        long offset = f
                            - s.timelineStartMs * main.rate / 1000L;
                        long sourceFrame;
                        if (s.repeat) {
                            sourceFrame = sourceStart
                                + offset % sourceLength;
                        } else {
                            if (offset >= sourceLength) continue;
                            sourceFrame = sourceStart + offset;
                        }
                        double gain = trackGain[i];
                        long intoRegionMs = atMs
                            - s.timelineStartMs;
                        long leftRegionMs = regionEnd - atMs;
                        if (s.fadeInMs > 0
                                && intoRegionMs < s.fadeInMs) {
                            gain *= intoRegionMs
                                / (double) s.fadeInMs;
                        }
                        if (s.fadeOutMs > 0
                                && leftRegionMs < s.fadeOutMs) {
                            gain *= Math.max(0, leftRegionMs
                                / (double) s.fadeOutMs);
                        }
                        Reader reader = readers.get(i);
                        for (int c = 0; c < main.channels; c++) {
                            frame[c] += reader.sample(
                                sourceFrame, c) * gain;
                        }
                    }
                    writer.frame(frame);
                }
            }
            writer.close();
            return new Pcm(outFile, main.rate, main.channels,
                writer.frames);
        } finally {
            mainReader.close();
            for (Reader reader : readers) reader.close();
            try { writer.out.close(); } catch (Exception ignored) {}
        }
    }

    // ================= region effects =================

    /**
     * Apply effect regions in list order. Each region is a
     * full streaming pass, so several naat echo places, a
     * noise-reduced speech region and a compressor can stack
     * without memory growing with file length.
     */
    public static Pcm applyEffects(Pcm in, File outFile,
            List<JumboCore.EffectRegion> effects,
            File tempDir, Progress progress) throws Exception {
        List<JumboCore.EffectRegion> active =
            new ArrayList<JumboCore.EffectRegion>();
        for (JumboCore.EffectRegion e : effects) {
            if (e.effect != JumboCore.EFFECT_NONE) active.add(e);
        }
        if (active.isEmpty()) return copy(in, outFile, progress);
        Pcm current = in;
        boolean deleteCurrent = false;
        for (int i = 0; i < active.size(); i++) {
            boolean last = i == active.size() - 1;
            File nextFile = last ? outFile
                : File.createTempFile("bcw-jumbo-fx-", ".pcm",
                    tempDir);
            Progress sub = subProgress(progress,
                i * 100 / active.size(),
                (i + 1) * 100 / active.size());
            Pcm next = applyOneEffect(current, nextFile,
                active.get(i), tempDir, sub);
            if (deleteCurrent) current.file.delete();
            current = next;
            deleteCurrent = !last;
        }
        return current;
    }

    private static Progress subProgress(final Progress progress,
            final int from, final int to) {
        if (progress == null) return null;
        return new Progress() {
            public void onProgress(int percent) {
                progress.onProgress(from + (int) Math.round(
                    Math.max(0, Math.min(100, percent))
                        * (to - from) / 100.0));
            }
            public boolean cancelled() {
                return progress.cancelled();
            }
        };
    }

    private static Pcm applyOneEffect(Pcm in, File outFile,
            JumboCore.EffectRegion effect, File tempDir,
            Progress progress) throws Exception {
        effect.validate(in.durationMs());
        if (effect.effect == JumboCore.EFFECT_NOISE) {
            return spectralNoise(in, outFile, effect, tempDir,
                progress);
        }
        Reader reader = new Reader(in);
        Writer writer = new Writer(outFile, in.channels);
        EffectState state = new EffectState(in.rate, in.channels,
            effect);
        try {
            long startFrame = Math.max(0, effect.startMs)
                * in.rate / 1000L;
            long endFrame = effect.endMs > effect.startMs
                ? Math.min(in.frames,
                    effect.endMs * in.rate / 1000L)
                : in.frames;
            long tailFrames = effect.tailSpill
                ? state.tailFrames() : 0;
            long edge = Math.max(0, effect.edgeFadeMs)
                * in.rate / 1000L;
            double[] dry = new double[in.channels];
            double[] wet = new double[in.channels];
            double[] out = new double[in.channels];
            for (long f = 0; f < in.frames; f++) {
                if ((f & 0xffff) == 0) {
                    check(progress);
                    report(progress, f, in.frames);
                }
                for (int c = 0; c < in.channels; c++) {
                    dry[c] = reader.sample(f, c);
                }
                boolean inside = f >= startFrame && f < endFrame;
                boolean tail = !inside && f >= endFrame
                    && f < endFrame + tailFrames;
                if (!inside && !tail) {
                    writer.frame(dry);
                    continue;
                }
                // State is fed only inside the region; during
                // the tail it receives silence so echo/reverb
                // decay over the following original sound.
                state.process(inside ? dry : new double[dry.length], wet);
                double envelope = 1.0;
                if (inside && edge > 0) {
                    if (f - startFrame < edge) {
                        envelope = Math.min(envelope,
                            (f - startFrame + 1) / (double) edge);
                    }
                    if (!effect.tailSpill
                            && endFrame - f <= edge) {
                        envelope = Math.min(envelope,
                            Math.max(0, (endFrame - f)
                                / (double) edge));
                    }
                }
                if (tail) {
                    long left = endFrame + tailFrames - f;
                    long fade = Math.min(tailFrames,
                        in.rate / 5L);
                    if (fade > 0 && left < fade) {
                        envelope = left / (double) fade;
                    }
                }
                double wetGain = effect.wetPercent / 100.0
                    * envelope;
                double dryGain = effect.dryPercent / 100.0;
                if (state.wetOnly()) {
                    for (int c = 0; c < in.channels; c++) {
                        out[c] = dry[c] * dryGain
                            + wet[c] * wetGain;
                    }
                } else {
                    // Insert effect: wet percent blends the
                    // processed signal with the dry signal.
                    double blend = Math.max(0,
                        Math.min(1, wetGain));
                    for (int c = 0; c < in.channels; c++) {
                        out[c] = (dry[c] * (1 - blend)
                            + wet[c] * blend) * dryGain;
                    }
                    if (tail) {
                        // Insert effects have no tail; keep dry.
                        System.arraycopy(dry, 0, out, 0,
                            in.channels);
                    }
                }
                writer.frame(out);
            }
            writer.close();
            return new Pcm(outFile, in.rate, in.channels,
                writer.frames);
        } finally {
            reader.close();
            try { writer.out.close(); } catch (Exception ignored) {}
        }
    }

    private static final double[] ZERO = new double[8];

    /** Per-effect DSP state. One instance per region pass. */
    private static final class EffectState {
        final int rate;
        final int channels;
        final JumboCore.EffectRegion e;
        long frame;
        // Delay line (echo/chorus/flanger/reverb pre-delay).
        double[][] delay;
        int delayPos;
        double[] delayLowpass;
        // Reverb combs/allpasses.
        double[][][] comb;
        int[][] combPos;
        double[][] combLowpass;
        double[][][] allpass;
        int[][] allpassPos;
        // Biquads: [channel][filter][x1,x2,y1,y2], coeffs shared.
        double[][][] biquadState;
        double[][] biquadCoeffs;
        // Dynamics.
        double envelope;
        double gateGain = 1;
        double deesserEnvelope;
        double[] crossoverLow;
        double tremoloPhase;
        double modPhase;
        double[] heldSample;
        int holdCounter;

        EffectState(int rate, int channels,
                JumboCore.EffectRegion effect) {
            this.rate = rate;
            this.channels = channels;
            this.e = effect;
            int delayFrames = (int) Math.min(rate * 6L,
                Math.max(4096, (Math.max(e.delayMs,
                    (long) e.preDelayMs) + 100) * rate / 1000L));
            delay = new double[channels][delayFrames];
            delayLowpass = new double[channels];
            heldSample = new double[channels];
            crossoverLow = new double[channels];
            if (e.effect == JumboCore.EFFECT_REVERB) {
                double scale = rate / 44100.0
                    * (0.45 + e.roomSizePercent / 100.0);
                int[] combBase = {1116, 1188, 1277, 1356,
                    1422, 1491, 1557, 1617};
                comb = new double[channels][combBase.length][];
                combPos = new int[channels][combBase.length];
                combLowpass = new double[channels][combBase.length];
                for (int c = 0; c < channels; c++) {
                    for (int i = 0; i < combBase.length; i++) {
                        int len = Math.max(32,
                            (int) Math.round(combBase[i] * scale)
                                + (c == 1 ? 23 : 0));
                        comb[c][i] = new double[len];
                    }
                }
                int[] apBase = {556, 441, 341, 225};
                allpass = new double[channels][apBase.length][];
                allpassPos = new int[channels][apBase.length];
                for (int c = 0; c < channels; c++) {
                    for (int i = 0; i < apBase.length; i++) {
                        int len = Math.max(16,
                            (int) Math.round(apBase[i]
                                * rate / 44100.0)
                                + (c == 1 ? 19 : 0));
                        allpass[c][i] = new double[len];
                    }
                }
            }
            buildBiquads();
        }

        boolean wetOnly() {
            return e.effect == JumboCore.EFFECT_ECHO
                || e.effect == JumboCore.EFFECT_REVERB
                || e.effect == JumboCore.EFFECT_CHORUS
                || e.effect == JumboCore.EFFECT_FLANGER;
        }

        long tailFrames() {
            switch (e.effect) {
                case JumboCore.EFFECT_ECHO:
                    return Math.min(rate * 12L,
                        (e.delayMs * Math.max(1, e.repeats)
                            + 500) * rate / 1000L);
                case JumboCore.EFFECT_REVERB:
                    return rate * (2L
                        + Math.round(e.roomSizePercent / 25.0));
                case JumboCore.EFFECT_CHORUS:
                case JumboCore.EFFECT_FLANGER:
                    return rate / 2L;
                default:
                    return 0;
            }
        }

        private void buildBiquads() {
            List<double[]> coeffs = new ArrayList<double[]>();
            switch (e.effect) {
                case JumboCore.EFFECT_TELEPHONE:
                    coeffs.add(highpass(300, 0.707));
                    coeffs.add(lowpass(3400, 0.707));
                    break;
                case JumboCore.EFFECT_BASS_TREBLE:
                    coeffs.add(lowShelf(180, e.bassDb));
                    coeffs.add(highShelf(5200, e.trebleDb));
                    break;
                case JumboCore.EFFECT_HUM:
                    coeffs.add(notch(e.humHz, 28));
                    coeffs.add(notch(e.humHz * 2, 28));
                    coeffs.add(notch(e.humHz * 3, 24));
                    break;
                default:
                    break;
            }
            biquadCoeffs = coeffs.toArray(new double[0][]);
            biquadState = new double[channels]
                [Math.max(1, biquadCoeffs.length)][4];
        }

        private double[] highpass(double freq, double q) {
            double w = 2 * Math.PI * freq / rate;
            double alpha = Math.sin(w) / (2 * q);
            double cos = Math.cos(w);
            double a0 = 1 + alpha;
            return new double[]{(1 + cos) / 2 / a0,
                -(1 + cos) / a0, (1 + cos) / 2 / a0,
                -2 * cos / a0, (1 - alpha) / a0};
        }

        private double[] lowpass(double freq, double q) {
            double w = 2 * Math.PI * freq / rate;
            double alpha = Math.sin(w) / (2 * q);
            double cos = Math.cos(w);
            double a0 = 1 + alpha;
            return new double[]{(1 - cos) / 2 / a0,
                (1 - cos) / a0, (1 - cos) / 2 / a0,
                -2 * cos / a0, (1 - alpha) / a0};
        }

        private double[] notch(double freq, double q) {
            double w = 2 * Math.PI * freq / rate;
            double alpha = Math.sin(w) / (2 * q);
            double cos = Math.cos(w);
            double a0 = 1 + alpha;
            return new double[]{1 / a0, -2 * cos / a0, 1 / a0,
                -2 * cos / a0, (1 - alpha) / a0};
        }

        private double[] lowShelf(double freq, double gainDb) {
            double a = Math.pow(10, gainDb / 40);
            double w = 2 * Math.PI * freq / rate;
            double alpha = Math.sin(w) / 2 * Math.sqrt(2);
            double cos = Math.cos(w);
            double a0 = (a + 1) + (a - 1) * cos
                + 2 * Math.sqrt(a) * alpha;
            return new double[]{
                a * ((a + 1) - (a - 1) * cos
                    + 2 * Math.sqrt(a) * alpha) / a0,
                2 * a * ((a - 1) - (a + 1) * cos) / a0,
                a * ((a + 1) - (a - 1) * cos
                    - 2 * Math.sqrt(a) * alpha) / a0,
                -2 * ((a - 1) + (a + 1) * cos) / a0,
                ((a + 1) + (a - 1) * cos
                    - 2 * Math.sqrt(a) * alpha) / a0};
        }

        private double[] highShelf(double freq, double gainDb) {
            double a = Math.pow(10, gainDb / 40);
            double w = 2 * Math.PI * freq / rate;
            double alpha = Math.sin(w) / 2 * Math.sqrt(2);
            double cos = Math.cos(w);
            double a0 = (a + 1) - (a - 1) * cos
                + 2 * Math.sqrt(a) * alpha;
            return new double[]{
                a * ((a + 1) + (a - 1) * cos
                    + 2 * Math.sqrt(a) * alpha) / a0,
                -2 * a * ((a - 1) + (a + 1) * cos) / a0,
                a * ((a + 1) + (a - 1) * cos
                    - 2 * Math.sqrt(a) * alpha) / a0,
                2 * ((a - 1) - (a + 1) * cos) / a0,
                ((a + 1) - (a - 1) * cos
                    - 2 * Math.sqrt(a) * alpha) / a0};
        }

        private double biquad(int channel, int filter, double x) {
            double[] c = biquadCoeffs[filter];
            double[] s = biquadState[channel][filter];
            double y = c[0] * x + c[1] * s[0] + c[2] * s[1]
                - c[3] * s[2] - c[4] * s[3];
            s[1] = s[0]; s[0] = x;
            s[3] = s[2]; s[2] = y;
            return y;
        }

        private double delayRead(int channel, double delayFrames) {
            double[] line = delay[channel];
            double pos = delayPos - delayFrames;
            while (pos < 0) pos += line.length;
            int i0 = (int) pos % line.length;
            int i1 = (i0 + 1) % line.length;
            double frac = pos - Math.floor(pos);
            return line[i0] * (1 - frac) + line[i1] * frac;
        }

        void process(double[] in, double[] out) {
            frame++;
            switch (e.effect) {
                case JumboCore.EFFECT_ECHO: echo(in, out); break;
                case JumboCore.EFFECT_REVERB: reverb(in, out); break;
                case JumboCore.EFFECT_CHORUS:
                case JumboCore.EFFECT_FLANGER:
                    modulated(in, out); break;
                case JumboCore.EFFECT_TREMOLO: {
                    tremoloPhase += 2 * Math.PI * e.rateHz / rate;
                    double depth = e.depthPercent / 100.0;
                    double gain = 1 - depth / 2
                        + depth / 2 * Math.sin(tremoloPhase);
                    for (int c = 0; c < channels; c++) {
                        out[c] = in[c] * gain;
                    }
                    break;
                }
                case JumboCore.EFFECT_DISTORTION: {
                    double drive = 1 + e.drivePercent / 100.0 * 24;
                    double norm = Math.tanh(drive);
                    for (int c = 0; c < channels; c++) {
                        out[c] = Math.tanh(in[c] / 32768.0 * drive)
                            / norm * 32768.0 * 0.9;
                    }
                    break;
                }
                case JumboCore.EFFECT_TELEPHONE:
                case JumboCore.EFFECT_BASS_TREBLE:
                case JumboCore.EFFECT_HUM:
                    for (int c = 0; c < channels; c++) {
                        double v = in[c];
                        for (int f = 0; f < biquadCoeffs.length; f++) {
                            v = biquad(c, f, v);
                        }
                        out[c] = v;
                    }
                    break;
                case JumboCore.EFFECT_COMPRESSOR:
                case JumboCore.EFFECT_LIMITER:
                case JumboCore.EFFECT_GATE:
                    dynamics(in, out);
                    break;
                case JumboCore.EFFECT_BITCRUSH: {
                    int hold = Math.max(1, 17 - e.bits);
                    if (holdCounter++ % hold == 0) {
                        double levels = Math.pow(2, e.bits - 1);
                        for (int c = 0; c < channels; c++) {
                            heldSample[c] = Math.round(
                                in[c] / 32768.0 * levels)
                                / levels * 32768.0;
                        }
                    }
                    System.arraycopy(heldSample, 0, out, 0, channels);
                    break;
                }
                case JumboCore.EFFECT_STEREO_WIDTH: {
                    if (channels < 2) {
                        System.arraycopy(in, 0, out, 0, channels);
                    } else {
                        double mid = (in[0] + in[1]) / 2;
                        double side = (in[0] - in[1]) / 2
                            * e.widthPercent / 100.0;
                        out[0] = mid + side;
                        out[1] = mid - side;
                        for (int c = 2; c < channels; c++) out[c] = in[c];
                    }
                    break;
                }
                case JumboCore.EFFECT_PAN: {
                    if (channels < 2) {
                        System.arraycopy(in, 0, out, 0, channels);
                    } else {
                        double pan = e.panPercent / 100.0;
                        double left = Math.cos(
                            (pan + 1) * Math.PI / 4);
                        double right = Math.sin(
                            (pan + 1) * Math.PI / 4);
                        double mono = (in[0] + in[1]) / 2;
                        // Keep some original stereo image.
                        out[0] = in[0] * 0.35 + mono * left * 1.2;
                        out[1] = in[1] * 0.35 + mono * right * 1.2;
                        for (int c = 2; c < channels; c++) out[c] = in[c];
                    }
                    break;
                }
                case JumboCore.EFFECT_DEESSER:
                    deesser(in, out);
                    break;
                default:
                    System.arraycopy(in, 0, out, 0, channels);
                    break;
            }
        }

        private void echo(double[] in, double[] out) {
            double delayFrames = Math.max(1,
                e.delayMs * rate / 1000.0);
            double repeatCap = Math.pow(0.08,
                1.0 / Math.max(1, e.repeats));
            double feedback = Math.min(
                e.feedbackPercent / 100.0, repeatCap);
            double damping = e.dampingPercent / 100.0;
            for (int c = 0; c < channels; c++) {
                double delayed = delayRead(c, delayFrames);
                delayLowpass[c] += (delayed - delayLowpass[c])
                    * (1 - damping * 0.85);
                double wet = delayLowpass[c];
                delay[c][delayPos] = in[c] + wet * feedback;
                out[c] = wet;
            }
            delayPos = (delayPos + 1) % delay[0].length;
        }

        private void reverb(double[] in, double[] out) {
            double preDelay = Math.max(0,
                e.preDelayMs * rate / 1000.0);
            double feedback = Math.min(0.92,
                0.55 + e.feedbackPercent / 100.0 * 0.42);
            double damping = e.dampingPercent / 100.0;
            for (int c = 0; c < channels; c++) {
                double input = preDelay > 0
                    ? delayRead(c, preDelay) : in[c];
                delay[c][delayPos] = in[c];
                double sum = 0;
                for (int i = 0; i < comb[c].length; i++) {
                    double[] line = comb[c][i];
                    int pos = combPos[c][i];
                    double delayed = line[pos];
                    combLowpass[c][i] += (delayed
                        - combLowpass[c][i])
                        * (1 - damping * 0.8);
                    line[pos] = input + combLowpass[c][i]
                        * feedback;
                    combPos[c][i] = (pos + 1) % line.length;
                    sum += delayed;
                }
                double v = sum / comb[c].length;
                for (int i = 0; i < allpass[c].length; i++) {
                    double[] line = allpass[c][i];
                    int pos = allpassPos[c][i];
                    double delayed = line[pos];
                    double y = -0.5 * v + delayed;
                    line[pos] = v + delayed * 0.5;
                    allpassPos[c][i] = (pos + 1) % line.length;
                    v = y;
                }
                out[c] = v;
            }
            delayPos = (delayPos + 1) % delay[0].length;
        }

        private void modulated(double[] in, double[] out) {
            modPhase += 2 * Math.PI * e.rateHz / rate;
            boolean flanger = e.effect
                == JumboCore.EFFECT_FLANGER;
            double baseMs = flanger ? 3.5 : 16;
            double depthMs = (flanger ? 2.5 : 7)
                * e.depthPercent / 100.0;
            double delayFrames = Math.max(1,
                (baseMs + Math.sin(modPhase) * depthMs)
                    * rate / 1000.0);
            double feedback = flanger
                ? e.feedbackPercent / 100.0 * 0.7 : 0.15;
            for (int c = 0; c < channels; c++) {
                double wet = delayRead(c,
                    delayFrames + (c == 1 ? rate / 1000.0 : 0));
                delay[c][delayPos] = in[c] + wet * feedback;
                out[c] = wet;
            }
            delayPos = (delayPos + 1) % delay[0].length;
        }

        private void dynamics(double[] in, double[] out) {
            double peak = 0;
            for (int c = 0; c < channels; c++) {
                peak = Math.max(peak, Math.abs(in[c]) / 32768.0);
            }
            double attack = Math.exp(-1.0
                / Math.max(1, e.attackMs * rate / 1000.0));
            double release = Math.exp(-1.0
                / Math.max(1, e.releaseMs * rate / 1000.0));
            double coefficient = peak > envelope ? attack : release;
            envelope = coefficient * envelope
                + (1 - coefficient) * peak;
            double envDb = 20 * Math.log10(
                Math.max(0.000001, envelope));
            double gainDb = 0;
            if (e.effect == JumboCore.EFFECT_GATE) {
                double target = envDb >= e.thresholdDb ? 1.0
                    : Math.pow(10, -48 / 20.0);
                double smoothing = target > gateGain
                    ? 1 - attack : 1 - release;
                gateGain += (target - gateGain)
                    * Math.max(0.0005, smoothing);
                for (int c = 0; c < channels; c++) {
                    out[c] = in[c] * gateGain;
                }
                return;
            }
            if (envDb > e.thresholdDb) {
                double ratio = e.effect
                        == JumboCore.EFFECT_LIMITER
                    ? 50 : Math.max(1, e.ratio);
                gainDb = -(envDb - e.thresholdDb)
                    * (1 - 1 / ratio);
            }
            double gain = Math.pow(10,
                (gainDb + e.makeupDb) / 20.0);
            for (int c = 0; c < channels; c++) {
                out[c] = in[c] * gain;
            }
        }

        private void deesser(double[] in, double[] out) {
            double alpha = 1 - Math.exp(
                -2 * Math.PI * 5200 / rate);
            double highPeak = 0;
            double[] high = new double[channels];
            for (int c = 0; c < channels; c++) {
                crossoverLow[c] += (in[c] - crossoverLow[c])
                    * alpha;
                high[c] = in[c] - crossoverLow[c];
                highPeak = Math.max(highPeak,
                    Math.abs(high[c]) / 32768.0);
            }
            double attack = Math.exp(-1.0
                / Math.max(1, e.attackMs * rate / 1000.0));
            double release = Math.exp(-1.0
                / Math.max(1, e.releaseMs * rate / 1000.0));
            double coefficient = highPeak > deesserEnvelope
                ? attack : release;
            deesserEnvelope = coefficient * deesserEnvelope
                + (1 - coefficient) * highPeak;
            double envDb = 20 * Math.log10(
                Math.max(0.000001, deesserEnvelope));
            double reductionDb = envDb > e.thresholdDb
                ? Math.min(18, (envDb - e.thresholdDb) * 0.8)
                : 0;
            double highGain = Math.pow(10,
                -reductionDb * e.strengthPercent / 100.0 / 20.0);
            for (int c = 0; c < channels; c++) {
                out[c] = crossoverLow[c] + high[c] * highGain;
            }
        }
    }

    // ================= spectral noise reduction =================

    private static Pcm spectralNoise(Pcm in, File outFile,
            JumboCore.EffectRegion effect, File tempDir,
            Progress progress) throws Exception {
        long startFrame = Math.max(0, effect.startMs)
            * in.rate / 1000L;
        long endFrame = effect.endMs > effect.startMs
            ? Math.min(in.frames, effect.endMs * in.rate / 1000L)
            : in.frames;
        // Process each channel to a mono temp, then interleave.
        File[] monoFiles = new File[in.channels];
        try {
            for (int c = 0; c < in.channels; c++) {
                monoFiles[c] = File.createTempFile(
                    "bcw-jumbo-noise-", ".pcm", tempDir);
                spectralNoiseChannel(in, c, monoFiles[c],
                    startFrame, endFrame, effect,
                    subProgress(progress,
                        c * 90 / in.channels,
                        (c + 1) * 90 / in.channels));
            }
            Reader[] readers = new Reader[in.channels];
            Writer writer = new Writer(outFile, in.channels);
            try {
                for (int c = 0; c < in.channels; c++) {
                    readers[c] = new Reader(new Pcm(monoFiles[c],
                        in.rate, 1, in.frames));
                }
                double[] frame = new double[in.channels];
                for (long f = 0; f < in.frames; f++) {
                    if ((f & 0xffff) == 0) {
                        check(progress);
                        report(progress, 90 + (int) (f * 10
                            / Math.max(1, in.frames)), 100);
                    }
                    for (int c = 0; c < in.channels; c++) {
                        frame[c] = readers[c].sample(f, 0);
                    }
                    writer.frame(frame);
                }
                writer.close();
                return new Pcm(outFile, in.rate, in.channels,
                    writer.frames);
            } finally {
                for (Reader reader : readers) {
                    if (reader != null) reader.close();
                }
                try { writer.out.close(); }
                catch (Exception ignored) {}
            }
        } finally {
            for (File file : monoFiles) {
                if (file != null) file.delete();
            }
        }
    }

    private static void spectralNoiseChannel(Pcm in, int channel,
            File outFile, long startFrame, long endFrame,
            JumboCore.EffectRegion effect, Progress progress)
            throws Exception {
        int fftSize = in.rate <= 24000 ? 1024 : 2048;
        int hop = fftSize / 2;
        double[] window = new double[fftSize];
        for (int i = 0; i < fftSize; i++) {
            window[i] = 0.5 - 0.5 * Math.cos(
                2 * Math.PI * i / (fftSize - 1));
        }
        Reader reader = new Reader(in);
        try {
            // Pass 1: frame energies inside the region.
            int frameCount = (int) Math.max(1,
                (endFrame - startFrame + hop - 1) / hop);
            float[] energies = new float[frameCount];
            double[] re = new double[fftSize];
            double[] im = new double[fftSize];
            for (int i = 0; i < frameCount; i++) {
                if ((i & 0x3ff) == 0) {
                    check(progress);
                    report(progress, i, frameCount * 3L);
                }
                long at = startFrame + (long) i * hop;
                double sum = 0;
                for (int n = 0; n < fftSize; n++) {
                    double v = reader.sample(at + n, channel)
                        / 32768.0;
                    sum += v * v;
                }
                energies[i] = (float) Math.sqrt(sum / fftSize);
            }
            float[] sorted = energies.clone();
            Arrays.sort(sorted);
            float quietThreshold = sorted[Math.max(0,
                Math.min(sorted.length - 1,
                    (int) (sorted.length * 0.2)))];
            // Pass 2: average magnitude spectrum of quiet frames.
            double[] noiseMag = new double[fftSize / 2 + 1];
            int quietFrames = 0;
            for (int i = 0; i < frameCount; i++) {
                if (energies[i] > quietThreshold) continue;
                if ((i & 0x3ff) == 0) {
                    check(progress);
                    report(progress, frameCount + i,
                        frameCount * 3L);
                }
                long at = startFrame + (long) i * hop;
                loadWindow(reader, channel, at, window, re, im);
                fft(re, im, false);
                for (int bin = 0; bin < noiseMag.length; bin++) {
                    noiseMag[bin] += Math.hypot(re[bin], im[bin]);
                }
                quietFrames++;
            }
            if (quietFrames > 0) {
                for (int bin = 0; bin < noiseMag.length; bin++) {
                    noiseMag[bin] /= quietFrames;
                }
            }
            // Pass 3: overlap-add with per-bin Wiener gain.
            double[] ola = new double[fftSize];
            double[] olaWindow = new double[fftSize];
            double[] previousGain = new double[fftSize / 2 + 1];
            Arrays.fill(previousGain, 1.0);
            Writer writer = new Writer(outFile, 1);
            double[] one = new double[1];
            long written = 0;
            try {
                long totalFrames = in.frames;
                long nextFrameStart = startFrame;
                // Copy before the region unchanged.
                for (long f = 0; f < startFrame; f++) {
                    one[0] = reader.sample(f, channel);
                    writer.frame(one);
                    written++;
                }
                double strength = effect.strengthPercent / 100.0;
                double floor = effect.floorPercent / 100.0;
                for (int i = 0; i < frameCount; i++) {
                    if ((i & 0x3ff) == 0) {
                        check(progress);
                        report(progress, frameCount * 2L + i,
                            frameCount * 3L);
                    }
                    long at = startFrame + (long) i * hop;
                    loadWindow(reader, channel, at, window, re, im);
                    fft(re, im, false);
                    for (int bin = 0; bin < fftSize; bin++) {
                        int mirror = bin <= fftSize / 2
                            ? bin : fftSize - bin;
                        double mag = Math.hypot(re[bin], im[bin]);
                        double noise = noiseMag[mirror];
                        double gain;
                        if (mag <= 0.0000001) {
                            gain = floor;
                        } else {
                            double wiener = Math.max(0,
                                (mag * mag
                                    - strength * noise * noise)
                                    / (mag * mag));
                            gain = Math.max(floor,
                                Math.sqrt(wiener));
                        }
                        // Temporal smoothing avoids musical noise.
                        gain = previousGain[mirror] * 0.55
                            + gain * 0.45;
                        if (bin <= fftSize / 2) {
                            previousGain[bin] = gain;
                        }
                        re[bin] *= gain;
                        im[bin] *= gain;
                    }
                    fft(re, im, true);
                    for (int n = 0; n < fftSize; n++) {
                        ola[n] += re[n] * window[n];
                        olaWindow[n] += window[n] * window[n];
                    }
                    // Emit one hop, crossfading at region edges.
                    for (int n = 0; n < hop; n++) {
                        long atFrame = at + n;
                        if (atFrame >= endFrame
                                || atFrame >= totalFrames) {
                            break;
                        }
                        double processed = olaWindow[n] > 0.0001
                            ? ola[n] / olaWindow[n] * 32768.0 : 0;
                        double dry = reader.sample(atFrame, channel);
                        double edge = Math.max(1,
                            effect.edgeFadeMs * in.rate / 1000L);
                        double blend = 1.0;
                        if (atFrame - startFrame < edge) {
                            blend = Math.min(blend,
                                (atFrame - startFrame + 1) / edge);
                        }
                        if (endFrame - atFrame <= edge) {
                            blend = Math.min(blend, Math.max(0,
                                (endFrame - atFrame) / edge));
                        }
                        one[0] = dry * (1 - blend)
                            + processed * blend;
                        writer.frame(one);
                        written++;
                    }
                    System.arraycopy(ola, hop, ola, 0,
                        fftSize - hop);
                    System.arraycopy(olaWindow, hop, olaWindow, 0,
                        fftSize - hop);
                    Arrays.fill(ola, fftSize - hop, fftSize, 0);
                    Arrays.fill(olaWindow, fftSize - hop,
                        fftSize, 0);
                    nextFrameStart = at + hop;
                }
                // Any region remainder plus the rest unchanged.
                for (long f = written; f < totalFrames; f++) {
                    one[0] = reader.sample(f, channel);
                    writer.frame(one);
                }
                writer.close();
            } finally {
                try { writer.out.close(); }
                catch (Exception ignored) {}
            }
        } finally {
            reader.close();
        }
    }

    private static void loadWindow(Reader reader, int channel,
            long at, double[] window, double[] re, double[] im)
            throws Exception {
        for (int n = 0; n < window.length; n++) {
            re[n] = reader.sample(at + n, channel) / 32768.0
                * window[n];
            im[n] = 0;
        }
    }

    /** Iterative radix-2 FFT. Inverse includes 1/N scaling. */
    static void fft(double[] re, double[] im, boolean inverse) {
        int n = re.length;
        for (int i = 1, j = 0; i < n; i++) {
            int bit = n >> 1;
            for (; (j & bit) != 0; bit >>= 1) j ^= bit;
            j ^= bit;
            if (i < j) {
                double tr = re[i]; re[i] = re[j]; re[j] = tr;
                double ti = im[i]; im[i] = im[j]; im[j] = ti;
            }
        }
        for (int len = 2; len <= n; len <<= 1) {
            double angle = 2 * Math.PI / len
                * (inverse ? 1 : -1);
            double wr = Math.cos(angle);
            double wi = Math.sin(angle);
            for (int i = 0; i < n; i += len) {
                double cwr = 1;
                double cwi = 0;
                for (int j = 0; j < len / 2; j++) {
                    int u = i + j;
                    int v = u + len / 2;
                    double vr = re[v] * cwr - im[v] * cwi;
                    double vi = re[v] * cwi + im[v] * cwr;
                    re[v] = re[u] - vr;
                    im[v] = im[u] - vi;
                    re[u] += vr;
                    im[u] += vi;
                    double nextWr = cwr * wr - cwi * wi;
                    cwi = cwr * wi + cwi * wr;
                    cwr = nextWr;
                }
            }
        }
        if (inverse) {
            for (int i = 0; i < n; i++) {
                re[i] /= n;
                im[i] /= n;
            }
        }
    }
}
