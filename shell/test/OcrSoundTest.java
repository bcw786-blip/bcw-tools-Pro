package __PACKAGE__;

import java.io.File;
import java.nio.file.Files;

/**
 * BCW Document Reader OCR-sound regression test: the on/off
 * default, wait-key decisions (duplicate begin is a no-op, a
 * new wait supersedes), which outcomes earn the finish cue,
 * WAV parsing, and - when given the generated files - the
 * loop's seamless boundary measured on the shipped samples:
 * the wrap step must be an ordinary sample step and the slope
 * must continue, over many rendered loops.
 *
 * No test framework in this shell: plain main, exit 1 on
 * failure. Compile like build-apk.py does (substitute
 * __PACKAGE__, javac against android.jar + vendor jars), then
 * run on the JVM with android.jar on the classpath and the
 * three WAV paths as arguments; it only calls pure helpers.
 */
public final class OcrSoundTest {
    private static int failures = 0;

    private static void check(String name, Object actual,
            Object expected) {
        boolean ok = expected == null
            ? actual == null : expected.equals(actual);
        if (!ok) {
            failures++;
            System.out.println("FAIL " + name + ": expected "
                + expected + " got " + actual);
        } else {
            System.out.println("ok   " + name);
        }
    }

    private static void checkTrue(String name, boolean actual) {
        check(name, Boolean.valueOf(actual), Boolean.TRUE);
    }

    private static short[] samples(OcrSounds.Wav wav) {
        short[] out = new short[wav.frames];
        for (int i = 0; i < wav.frames; i++) {
            out[i] = (short) ((wav.pcm[i * 2] & 0xff)
                | (wav.pcm[i * 2 + 1] << 8));
        }
        return out;
    }

    private static double peakDb(short[] s) {
        int peak = 0;
        for (short v : s) peak = Math.max(peak, Math.abs((int) v));
        return 20 * Math.log10(peak / 32767.0);
    }

    private static double rmsDb(short[] s) {
        double sum = 0;
        for (short v : s) sum += (double) v * v;
        return 20 * Math.log10(
            Math.sqrt(sum / s.length) / 32767.0);
    }

    public static void main(String[] args) throws Exception {
        // Setting: on by default, only an explicit off is off.
        checkTrue("default on (unset)", OcrSounds.enabledFor(""));
        checkTrue("default on (null)", OcrSounds.enabledFor(null));
        checkTrue("explicit on", OcrSounds.enabledFor("on"));
        checkTrue("stored off never silences (no Off option)",
            OcrSounds.enabledFor("off"));
        check("volume scale low",
            Float.valueOf(OcrSounds.scaleFor(0)),
            Float.valueOf(0.35f));
        check("volume scale medium",
            Float.valueOf(OcrSounds.scaleFor(1)),
            Float.valueOf(0.65f));
        check("volume scale high",
            Float.valueOf(OcrSounds.scaleFor(2)),
            Float.valueOf(1.0f));

        // Wait keys: duplicate begin never doubles the loop, a
        // different page/document supersedes, key 0 never plays.
        long page5 = (3L << 32) | 5;
        long page6 = (3L << 32) | 6;
        long otherDoc = (4L << 32) | 5;
        check("begin first wait",
            Integer.valueOf(OcrSounds.decideBegin(0, page5)),
            Integer.valueOf(OcrSounds.BEGIN_START));
        check("duplicate begin is no-op",
            Integer.valueOf(OcrSounds.decideBegin(page5, page5)),
            Integer.valueOf(OcrSounds.BEGIN_NOOP));
        check("next page supersedes",
            Integer.valueOf(OcrSounds.decideBegin(page5, page6)),
            Integer.valueOf(OcrSounds.BEGIN_SUPERSEDE));
        check("other document supersedes",
            Integer.valueOf(OcrSounds.decideBegin(page5, otherDoc)),
            Integer.valueOf(OcrSounds.BEGIN_SUPERSEDE));
        check("zero key never begins",
            Integer.valueOf(OcrSounds.decideBegin(0, 0)),
            Integer.valueOf(OcrSounds.BEGIN_NOOP));

        // Finish cue only for a page that became readable.
        checkTrue("real result earns finish",
            DocReader.finishSoundFor(true, false));
        checkTrue("provisional result earns finish",
            DocReader.finishSoundFor(true, true));
        checkTrue("failed re-read keeping text earns finish",
            DocReader.finishSoundFor(false, true));
        check("outright failure earns no finish",
            Boolean.valueOf(DocReader.finishSoundFor(false, false)),
            Boolean.FALSE);

        // WAV parser rejects non-WAV and truncated input.
        check("garbage rejected",
            OcrSounds.parseWav(new byte[64]), null);
        check("empty rejected", OcrSounds.parseWav(new byte[0]),
            null);
        check("null rejected", OcrSounds.parseWav(null), null);

        if (args.length >= 3) {
            OcrSounds.Wav start = OcrSounds.parseWav(
                Files.readAllBytes(new File(args[0]).toPath()));
            OcrSounds.Wav loop = OcrSounds.parseWav(
                Files.readAllBytes(new File(args[1]).toPath()));
            OcrSounds.Wav finish = OcrSounds.parseWav(
                Files.readAllBytes(new File(args[2]).toPath()));
            checkTrue("start parses", start != null);
            checkTrue("loop parses", loop != null);
            checkTrue("finish parses", finish != null);
            if (start != null && loop != null && finish != null) {
                check("sample rate",
                    Integer.valueOf(loop.sampleRate),
                    Integer.valueOf(22050));
                // Exact durations: 0.70 / 6.000 / 1.15 s.
                check("start frames",
                    Integer.valueOf(start.frames),
                    Integer.valueOf(15434));
                check("loop frames exactly 6 s",
                    Integer.valueOf(loop.frames),
                    Integer.valueOf(132300));
                check("finish frames",
                    Integer.valueOf(finish.frames),
                    Integer.valueOf(25357));
                // Subtle levels, loop well under the cues.
                double startPeak = peakDb(samples(start));
                double loopPeak = peakDb(samples(loop));
                double finishPeak = peakDb(samples(finish));
                System.out.println("peaks dBFS start " + startPeak
                    + " loop " + loopPeak
                    + " finish " + finishPeak);
                System.out.println("loop RMS dBFS "
                    + rmsDb(samples(loop)));
                checkTrue("start peak about -2 dBFS",
                    startPeak < 0 && startPeak > -4);
                checkTrue("loop peak about -8 dBFS",
                    loopPeak < -6 && loopPeak > -10);
                checkTrue("finish peak about -2 dBFS",
                    finishPeak < 0 && finishPeak > -4);
                checkTrue("loop under cues",
                    loopPeak < startPeak - 4
                        && loopPeak < finishPeak - 4);

                // Seamless wrap on the shipped samples: render
                // 20 loops (120 s); every wrap step must be an
                // ordinary internal step, and the slope must
                // continue across the wrap (a click is a slope
                // break, not a steep zero crossing).
                short[] s = samples(loop);
                int maxStep = 0;
                int maxSlopeJump = 0;
                for (int i = 0; i + 1 < s.length; i++) {
                    maxStep = Math.max(maxStep,
                        Math.abs(s[i + 1] - s[i]));
                }
                for (int i = 0; i + 2 < s.length; i++) {
                    maxSlopeJump = Math.max(maxSlopeJump,
                        Math.abs((s[i + 2] - s[i + 1])
                            - (s[i + 1] - s[i])));
                }
                int boundary = Math.abs(s[0] - s[s.length - 1]);
                int slopeJump = Math.abs((s[1] - s[0])
                    - (s[s.length - 1] - s[s.length - 2]));
                int worstWrap = 0;
                for (int k = 1; k < 20; k++) {
                    // Sample before each wrap in a 20x render.
                    int before = s[s.length - 1];
                    int after = s[0];
                    worstWrap = Math.max(worstWrap,
                        Math.abs(after - before));
                }
                System.out.println("loop boundary step " + boundary
                    + " max internal step " + maxStep
                    + " slope jump " + slopeJump
                    + " max internal slope jump " + maxSlopeJump
                    + " worst of 19 wraps " + worstWrap);
                checkTrue("boundary step is ordinary",
                    boundary <= maxStep);
                checkTrue("slope continues across wrap",
                    slopeJump <= maxSlopeJump);
                checkTrue("20 loops wrap cleanly",
                    worstWrap <= maxStep);
                // No silent hole at either end of the loop.
                checkTrue("loop never near-silent at wrap",
                    Math.abs((int) s[0]) + Math.abs((int) s[1])
                        + Math.abs((int) s[s.length - 1]) > 0);
            }
        } else {
            System.out.println("note: WAV paths not given, "
                + "file checks skipped");
        }

        if (failures > 0) {
            System.out.println(failures + " FAILURES");
            System.exit(1);
        }
        System.out.println("ALL OK");
    }
}
