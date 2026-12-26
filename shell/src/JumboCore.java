package __PACKAGE__;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Pure, unit-testable logic for BCW Jumbo Media Editor.
 *
 * This file deliberately has no Android or Media3 types.  The
 * screen code in MediaEditors.java owns Android playback/export;
 * JumboDsp.java owns streaming PCM files; this class owns the
 * rules that must never drift between audio and video:
 * typed H/M/S/ms times, locked markers that cannot cross,
 * timeline ordering, volume automation/ducking maths, effect
 * presets, picture timing, silence ranges and honest format
 * names.  Keeping these rules pure lets the host tests prove
 * them without a phone.
 */
public final class JumboCore {
    private JumboCore() {}

    // ================= typed time =================

    /** Which typed boxes a duration needs. Milliseconds are
     *  always offered for editing precision; hours/minutes are
     *  only added when the file is long enough to need them. */
    public static final class TimeShape {
        public final boolean hours;
        public final boolean minutes;
        public final boolean seconds = true;
        public final boolean millis = true;
        TimeShape(boolean hours, boolean minutes) {
            this.hours = hours;
            this.minutes = minutes;
        }
        public String words() {
            if (hours) return "hours, minutes, seconds and milliseconds";
            if (minutes) return "minutes, seconds and milliseconds";
            return "seconds and milliseconds";
        }
    }

    public static TimeShape timeShape(long durationMs) {
        return new TimeShape(durationMs >= 3600000L,
            durationMs >= 60000L);
    }

    public static long clampMs(long value, long durationMs) {
        if (value < 0) return 0;
        if (durationMs > 0 && value > durationMs) return durationMs;
        return value;
    }

    /** Compose typed boxes. Minutes/seconds must be 0..59 when
     *  a larger unit is present; when minutes are the largest
     *  unit they may exceed 59 only if the caller allows it by
     *  passing hours=-1. The editor always passes real boxes,
     *  so invalid typed order is rejected before it can move a
     *  locked marker. */
    public static long composeMs(long hours, long minutes,
            long seconds, long millis) {
        if (hours < 0 || minutes < 0 || seconds < 0 || millis < 0) {
            throw new IllegalArgumentException(
                "Time cannot be less than 0.");
        }
        if (millis > 999) {
            throw new IllegalArgumentException(
                "Milliseconds must be from 0 to 999.");
        }
        if (seconds > 59) {
            throw new IllegalArgumentException(
                "Seconds must be from 0 to 59. Put whole minutes "
                + "in the minutes box.");
        }
        if (hours > 0 && minutes > 59) {
            throw new IllegalArgumentException(
                "Minutes must be from 0 to 59 when hours are used.");
        }
        if (hours > 100000 || minutes > 6000000) {
            throw new IllegalArgumentException("That time is too large.");
        }
        return ((hours * 60 + minutes) * 60 + seconds) * 1000 + millis;
    }

    public static long[] splitMs(long ms) {
        long v = Math.max(0, ms);
        long h = v / 3600000L;
        v %= 3600000L;
        long m = v / 60000L;
        v %= 60000L;
        long s = v / 1000L;
        long milli = v % 1000L;
        return new long[]{h, m, s, milli};
    }

    /** Spoken exact position, for example
     *  "1 hour, 2 minutes, 3 seconds and 45 milliseconds". */
    public static String timeWords(long ms) {
        long[] p = splitMs(ms);
        StringBuilder out = new StringBuilder();
        if (p[0] > 0) appendUnit(out, p[0], "hour");
        if (p[1] > 0 || p[0] > 0) appendUnit(out, p[1], "minute");
        appendUnit(out, p[2], "second");
        appendUnit(out, p[3], "millisecond");
        return out.toString();
    }

    private static void appendUnit(StringBuilder out, long value,
            String unit) {
        if (out.length() > 0) out.append(", ");
        out.append(value).append(' ').append(unit);
        if (value != 1) out.append('s');
    }

    /** Compact clock for sighted users: 1:02:03.045 / 2:03.045. */
    public static String clock(long ms) {
        long[] p = splitMs(ms);
        if (p[0] > 0) {
            return String.format(Locale.ENGLISH,
                "%d:%02d:%02d.%03d", p[0], p[1], p[2], p[3]);
        }
        return String.format(Locale.ENGLISH,
            "%d:%02d.%03d", p[1], p[2], p[3]);
    }

    /** Owner-ordered marker step choices, milliseconds. */
    public static final long[] STEP_MS = {
        1000, 5000, 10000, 15000, 20000, 25000, 30000, 35000,
        40000, 45000, 50000, 55000,
        60000, 300000, 600000, 900000, 1200000, 1500000,
        1800000, 2100000, 2400000, 2700000, 3000000, 3300000
    };

    public static String[] stepLabels() {
        String[] labels = new String[STEP_MS.length];
        for (int i = 0; i < STEP_MS.length; i++) {
            long sec = STEP_MS[i] / 1000;
            labels[i] = sec < 60
                ? sec + (sec == 1 ? " second" : " seconds")
                : (sec / 60) + (sec == 60 ? " minute" : " minutes");
        }
        return labels;
    }

    // ================= locked markers =================

    /**
     * Playhead, start marker and end marker are three separate
     * positions. Moving/seeking the playhead never moves a
     * marker. A marker only changes through setStart/setEnd/
     * step/reset, and the pair can never cross: an attempted
     * crossing is refused and the old locked value remains.
     * A minimum 1 ms selection is kept so export ranges are
     * never empty by accident.
     */
    public static final class Markers {
        public long durationMs;
        public long playheadMs;
        public long startMs;
        public long endMs;
        public boolean startLocked;
        public boolean endLocked;

        public Markers(long durationMs) {
            resetAll(durationMs);
        }

        public void resetAll(long newDurationMs) {
            durationMs = Math.max(0, newDurationMs);
            playheadMs = 0;
            startMs = 0;
            endMs = durationMs;
            startLocked = false;
            endLocked = false;
        }

        /** New file loaded: keep the same invariant. */
        public void setDuration(long newDurationMs,
                boolean wholeFile) {
            durationMs = Math.max(0, newDurationMs);
            playheadMs = clampMs(playheadMs, durationMs);
            if (wholeFile || endMs <= startMs) {
                startMs = 0;
                endMs = durationMs;
                startLocked = false;
                endLocked = false;
            } else {
                startMs = clampMs(startMs, durationMs);
                endMs = clampMs(endMs, durationMs);
                if (endMs <= startMs) {
                    endMs = Math.min(durationMs, startMs + 1);
                    if (endMs <= startMs) startMs = Math.max(0, endMs - 1);
                }
            }
        }

        public void setPlayhead(long ms) {
            playheadMs = clampMs(ms, durationMs);
        }

        public boolean setStart(long ms) {
            long value = clampMs(ms, durationMs);
            if (durationMs > 0 && value >= endMs) return false;
            if (durationMs == 0) value = 0;
            startMs = value;
            startLocked = true;
            return true;
        }

        public boolean setEnd(long ms) {
            long value = clampMs(ms, durationMs);
            if (value <= startMs) return false;
            endMs = value;
            endLocked = true;
            return true;
        }

        public boolean stepStart(long deltaMs) {
            return setStart(startMs + deltaMs);
        }

        public boolean stepEnd(long deltaMs) {
            return setEnd(endMs + deltaMs);
        }

        public void resetStart() {
            startMs = 0;
            startLocked = false;
            if (durationMs > 0 && endMs <= 0) endMs = durationMs;
        }

        public void resetEnd() {
            endMs = durationMs;
            endLocked = false;
            if (endMs <= startMs) {
                startMs = Math.max(0, endMs - 1);
            }
        }

        public long selectionMs() {
            return Math.max(0, endMs - startMs);
        }

        public String words() {
            return "Playhead " + timeWords(playheadMs)
                + ". Start marker " + timeWords(startMs)
                + (startLocked ? ", locked" : ", not locked")
                + ". End marker " + timeWords(endMs)
                + (endLocked ? ", locked" : ", not locked")
                + ". Selected length " + timeWords(selectionMs())
                + ".";
        }
    }

    // ================= timeline parts =================

    /** One timeline part/clip. Times are source-file times;
     *  gapBeforeMs and crossfadeMs describe how it joins the
     *  previous part. The same shape is used for audio parts
     *  and video clips so move/copy/paste/split rules agree. */
    public static final class Part {
        public String uri = "";
        public String name = "";
        public long sourceStartMs;
        public long sourceEndMs;      // 0 = whole file
        public long sourceDurationMs; // 0 = unknown
        public long gapBeforeMs;
        public long crossfadeMs;      // audio only
        public double volumePercent = 100;
        public long fadeInMs;
        public long fadeOutMs;
        public double speedPercent = 100;

        public Part copy() {
            Part p = new Part();
            p.uri = uri;
            p.name = name;
            p.sourceStartMs = sourceStartMs;
            p.sourceEndMs = sourceEndMs;
            p.sourceDurationMs = sourceDurationMs;
            p.gapBeforeMs = gapBeforeMs;
            p.crossfadeMs = crossfadeMs;
            p.volumePercent = volumePercent;
            p.fadeInMs = fadeInMs;
            p.fadeOutMs = fadeOutMs;
            p.speedPercent = speedPercent;
            return p;
        }

        public long lengthMs() {
            long end = sourceEndMs > sourceStartMs
                ? sourceEndMs : sourceDurationMs;
            if (end <= sourceStartMs) return 0;
            double speed = speedPercent <= 0 ? 100 : speedPercent;
            return Math.round((end - sourceStartMs) * 100.0 / speed);
        }

        public String words(int index, int total) {
            String where = sourceEndMs > sourceStartMs
                ? "from " + timeWords(sourceStartMs) + " to "
                    + timeWords(sourceEndMs)
                : "whole file";
            StringBuilder out = new StringBuilder();
            out.append("Part ").append(index + 1)
                .append(" of ").append(total).append(", ")
                .append(name).append(", ").append(where);
            if (lengthMs() > 0) {
                out.append(", length ").append(timeWords(lengthMs()));
            }
            if (gapBeforeMs > 0) {
                out.append(", silence gap before it ")
                    .append(timeWords(gapBeforeMs));
            }
            if (crossfadeMs > 0) {
                out.append(", crossfade with previous part ")
                    .append(timeWords(crossfadeMs));
            }
            if (Math.abs(volumePercent - 100) > 0.01) {
                out.append(", volume ")
                    .append(Math.round(volumePercent)).append(" percent");
            }
            if (Math.abs(speedPercent - 100) > 0.01) {
                out.append(", speed ")
                    .append(Math.round(speedPercent)).append(" percent");
            }
            return out.toString();
        }
    }

    public static long timelineLengthMs(List<Part> parts) {
        long total = 0;
        for (int i = 0; i < parts.size(); i++) {
            Part p = parts.get(i);
            total += Math.max(0, p.gapBeforeMs);
            long len = p.lengthMs();
            if (i > 0 && p.crossfadeMs > 0) {
                len = Math.max(0, len - Math.min(p.crossfadeMs,
                    Math.min(len, parts.get(i - 1).lengthMs())));
            }
            total += len;
        }
        return total;
    }

    /** Insert at a 1-based position; position size+1 appends. */
    public static int insertPart(List<Part> parts, Part part,
            int oneBasedPosition) {
        int at = Math.max(0, Math.min(parts.size(),
            oneBasedPosition - 1));
        parts.add(at, part);
        return at;
    }

    public static boolean movePart(List<Part> parts, int from,
            int toOneBased) {
        if (from < 0 || from >= parts.size()) return false;
        int to = Math.max(0, Math.min(parts.size() - 1,
            toOneBased - 1));
        if (to == from) return true;
        Part p = parts.remove(from);
        parts.add(to, p);
        return true;
    }

    /** Split a part at an offset inside it. Returns the new
     *  second part index, or -1 when the offset is not inside. */
    public static int splitPart(List<Part> parts, int index,
            long offsetMs) {
        if (index < 0 || index >= parts.size() || offsetMs <= 0) {
            return -1;
        }
        Part first = parts.get(index);
        long end = first.sourceEndMs > first.sourceStartMs
            ? first.sourceEndMs : first.sourceDurationMs;
        if (end <= first.sourceStartMs) return -1;
        long sourceOffset = Math.round(offsetMs
            * (first.speedPercent <= 0 ? 100 : first.speedPercent)
            / 100.0);
        long cut = first.sourceStartMs + sourceOffset;
        if (cut <= first.sourceStartMs || cut >= end) return -1;
        Part second = first.copy();
        second.sourceStartMs = cut;
        second.sourceEndMs = end;
        second.gapBeforeMs = 0;
        second.crossfadeMs = 0;
        second.fadeInMs = 0;
        first.sourceEndMs = cut;
        first.fadeOutMs = 0;
        parts.add(index + 1, second);
        return index + 1;
    }

    /** Merge two neighbouring parts only when they are the
     *  same file and truly contiguous; otherwise merging would
     *  silently change the sound/picture. */
    public static boolean mergeParts(List<Part> parts, int index) {
        if (index < 0 || index + 1 >= parts.size()) return false;
        Part a = parts.get(index);
        Part b = parts.get(index + 1);
        if (!a.uri.equals(b.uri) || b.gapBeforeMs > 0
                || b.crossfadeMs > 0) {
            return false;
        }
        long aEnd = a.sourceEndMs > a.sourceStartMs
            ? a.sourceEndMs : a.sourceDurationMs;
        if (aEnd <= 0 || Math.abs(aEnd - b.sourceStartMs) > 50) {
            return false;
        }
        if (Math.abs(a.volumePercent - b.volumePercent) > 0.01
                || Math.abs(a.speedPercent - b.speedPercent) > 0.01) {
            return false;
        }
        a.sourceEndMs = b.sourceEndMs > b.sourceStartMs
            ? b.sourceEndMs : b.sourceDurationMs;
        a.fadeOutMs = b.fadeOutMs;
        parts.remove(index + 1);
        return true;
    }

    // ================= automation and ducking =================

    public static final class AutomationPoint {
        public long atMs;
        public double volumePercent = 100;
        public AutomationPoint(long atMs, double volumePercent) {
            this.atMs = Math.max(0, atMs);
            this.volumePercent = clampPercent(volumePercent);
        }
        public AutomationPoint copy() {
            return new AutomationPoint(atMs, volumePercent);
        }
    }

    public static double clampPercent(double value) {
        if (Double.isNaN(value) || Double.isInfinite(value)) return 100;
        return Math.max(0, Math.min(400, value));
    }

    public static void sortAutomation(List<AutomationPoint> points) {
        Collections.sort(points, new Comparator<AutomationPoint>() {
            public int compare(AutomationPoint a, AutomationPoint b) {
                return a.atMs < b.atMs ? -1 : a.atMs == b.atMs ? 0 : 1;
            }
        });
        // One point per millisecond: the last one typed wins.
        for (int i = points.size() - 2; i >= 0; i--) {
            if (points.get(i).atMs == points.get(i + 1).atMs) {
                points.remove(i);
            }
        }
    }

    /** Linear volume automation in absolute percent. Before
     *  the first point the track base volume holds; after the
     *  last point its value holds, so a region never jumps
     *  back by surprise. */
    public static double automationGain(List<AutomationPoint> points,
            long atMs, double basePercent) {
        double base = clampPercent(basePercent) / 100.0;
        if (points == null || points.isEmpty()) return base;
        if (atMs <= points.get(0).atMs) {
            return base;
        }
        for (int i = 1; i < points.size(); i++) {
            AutomationPoint b = points.get(i);
            if (atMs <= b.atMs) {
                AutomationPoint a = points.get(i - 1);
                long span = Math.max(1, b.atMs - a.atMs);
                double f = (atMs - a.atMs) / (double) span;
                double percent = a.volumePercent
                    + (b.volumePercent - a.volumePercent) * f;
                return percent / 100.0;
            }
        }
        return points.get(points.size() - 1).volumePercent / 100.0;
    }

    /** Sidechain ducking gain for one analysis block. The
     *  caller smooths with attack/release; this is the target. */
    public static double duckTargetGain(double mainRms,
            double thresholdDb, double duckPercent) {
        double threshold = Math.pow(10, thresholdDb / 20.0);
        if (mainRms <= threshold || duckPercent <= 0) return 1.0;
        double amount = Math.max(0, Math.min(95, duckPercent));
        return 1.0 - amount / 100.0;
    }

    public static double smoothGain(double current, double target,
            double attackMs, double releaseMs, double blockMs) {
        double ms = target < current ? attackMs : releaseMs;
        if (ms <= 0) return target;
        double coefficient = 1.0 - Math.exp(-blockMs / ms);
        return current + (target - current) * coefficient;
    }

    // ================= effects =================

    public static final int EFFECT_NONE = 0;
    public static final int EFFECT_ECHO = 1;
    public static final int EFFECT_REVERB = 2;
    public static final int EFFECT_CHORUS = 3;
    public static final int EFFECT_FLANGER = 4;
    public static final int EFFECT_TREMOLO = 5;
    public static final int EFFECT_DISTORTION = 6;
    public static final int EFFECT_TELEPHONE = 7;
    public static final int EFFECT_BASS_TREBLE = 8;
    public static final int EFFECT_COMPRESSOR = 9;
    public static final int EFFECT_LIMITER = 10;
    public static final int EFFECT_GATE = 11;
    public static final int EFFECT_NOISE = 12;
    public static final int EFFECT_BITCRUSH = 13;
    public static final int EFFECT_STEREO_WIDTH = 14;
    public static final int EFFECT_PAN = 15;
    public static final int EFFECT_HUM = 16;
    public static final int EFFECT_DEESSER = 17;

    public static final String[] EFFECT_NAMES = {
        "No effect", "Echo", "Reverb", "Chorus", "Flanger",
        "Tremolo", "Distortion", "Telephone voice",
        "Bass and treble", "Compressor", "Limiter",
        "Noise gate", "Noise reduction", "Bit crush",
        "Stereo width", "Pan left or right", "Hum removal",
        "De-esser, soften harsh S sounds"
    };

    /**
     * One selected-region effect. Every field is a real DSP
     * parameter in JumboDsp; fields that do not apply to the
     * chosen effect are not shown as fake controls for it.
     * Region times are on the output timeline. Tail spill lets
     * echo/reverb continue naturally after the region ends.
     */
    public static final class EffectRegion {
        public int effect = EFFECT_ECHO;
        public long startMs;
        public long endMs;          // 0 = whole file
        public double wetPercent = 35;
        public double dryPercent = 100;
        public long delayMs = 280;
        public double feedbackPercent = 45;
        public int repeats = 4;
        public double dampingPercent = 35;
        public double roomSizePercent = 55;
        public double preDelayMs = 20;
        public double rateHz = 0.8;
        public double depthPercent = 50;
        public double drivePercent = 40;
        public double bassDb;
        public double trebleDb;
        public double thresholdDb = -18;
        public double ratio = 3;
        public double attackMs = 10;
        public double releaseMs = 180;
        public double makeupDb;
        public double strengthPercent = 65;
        public double floorPercent = 12;
        public int bits = 8;
        public double widthPercent = 120;
        public double panPercent;   // -100 left .. 100 right
        public int humHz = 50;
        public boolean tailSpill = true;
        public long edgeFadeMs = 12;

        public EffectRegion copy() {
            EffectRegion e = new EffectRegion();
            e.effect = effect; e.startMs = startMs; e.endMs = endMs;
            e.wetPercent = wetPercent; e.dryPercent = dryPercent;
            e.delayMs = delayMs; e.feedbackPercent = feedbackPercent;
            e.repeats = repeats; e.dampingPercent = dampingPercent;
            e.roomSizePercent = roomSizePercent;
            e.preDelayMs = preDelayMs; e.rateHz = rateHz;
            e.depthPercent = depthPercent; e.drivePercent = drivePercent;
            e.bassDb = bassDb; e.trebleDb = trebleDb;
            e.thresholdDb = thresholdDb; e.ratio = ratio;
            e.attackMs = attackMs; e.releaseMs = releaseMs;
            e.makeupDb = makeupDb; e.strengthPercent = strengthPercent;
            e.floorPercent = floorPercent; e.bits = bits;
            e.widthPercent = widthPercent; e.panPercent = panPercent;
            e.humHz = humHz; e.tailSpill = tailSpill;
            e.edgeFadeMs = edgeFadeMs;
            return e;
        }

        public void validate(long durationMs) {
            if (effect < 0 || effect >= EFFECT_NAMES.length) {
                throw new IllegalArgumentException("Choose an effect.");
            }
            if (startMs < 0 || (endMs > 0 && endMs <= startMs)) {
                throw new IllegalArgumentException(
                    "Effect end must be after effect start.");
            }
            if (durationMs > 0 && startMs >= durationMs) {
                throw new IllegalArgumentException(
                    "Effect start is after the end of the file.");
            }
            range("Wet amount", wetPercent, 0, 100);
            range("Dry amount", dryPercent, 0, 200);
            if (delayMs < 1 || delayMs > 5000) {
                throw new IllegalArgumentException(
                    "Echo delay must be from 1 to 5000 milliseconds.");
            }
            range("Feedback", feedbackPercent, 0, 92);
            if (repeats < 1 || repeats > 32) {
                throw new IllegalArgumentException(
                    "Echo repeats must be from 1 to 32.");
            }
            range("Damping", dampingPercent, 0, 95);
            range("Room size", roomSizePercent, 0, 100);
            range("Pre-delay", preDelayMs, 0, 500);
            range("Rate", rateHz, 0.01, 30);
            range("Depth", depthPercent, 0, 100);
            range("Drive", drivePercent, 0, 100);
            range("Bass", bassDb, -24, 24);
            range("Treble", trebleDb, -24, 24);
            range("Threshold", thresholdDb, -80, 0);
            range("Ratio", ratio, 1, 50);
            range("Attack", attackMs, 0, 2000);
            range("Release", releaseMs, 1, 5000);
            range("Make-up gain", makeupDb, -24, 36);
            range("Strength", strengthPercent, 0, 100);
            range("Noise floor kept", floorPercent, 0, 100);
            if (bits < 2 || bits > 16) {
                throw new IllegalArgumentException(
                    "Bit crush bits must be from 2 to 16.");
            }
            range("Stereo width", widthPercent, 0, 300);
            range("Pan", panPercent, -100, 100);
            if (humHz != 50 && humHz != 60) {
                throw new IllegalArgumentException(
                    "Hum frequency must be 50 or 60 hertz.");
            }
            if (edgeFadeMs < 0 || edgeFadeMs > 2000) {
                throw new IllegalArgumentException(
                    "Effect edge fade must be from 0 to 2000 milliseconds.");
            }
        }

        private static void range(String label, double value,
                double min, double max) {
            if (Double.isNaN(value) || value < min || value > max) {
                throw new IllegalArgumentException(label
                    + " must be from " + trimNum(min) + " to "
                    + trimNum(max) + ".");
            }
        }

        public String words(int index, int total) {
            String where = endMs > startMs
                ? "from " + timeWords(startMs) + " to "
                    + timeWords(endMs)
                : "whole file";
            StringBuilder out = new StringBuilder();
            out.append("Effect ").append(index + 1).append(" of ")
                .append(total).append(", ")
                .append(EFFECT_NAMES[effect]).append(", ")
                .append(where).append(", wet ")
                .append(Math.round(wetPercent)).append(" percent");
            if (effect == EFFECT_ECHO) {
                out.append(", delay ").append(delayMs)
                    .append(" milliseconds, repeats ").append(repeats)
                    .append(", feedback ")
                    .append(Math.round(feedbackPercent))
                    .append(" percent");
            } else if (effect == EFFECT_REVERB) {
                out.append(", room size ")
                    .append(Math.round(roomSizePercent))
                    .append(" percent, decay feedback ")
                    .append(Math.round(feedbackPercent))
                    .append(" percent, damping ")
                    .append(Math.round(dampingPercent))
                    .append(" percent");
            }
            if (tailSpill && (effect == EFFECT_ECHO
                    || effect == EFFECT_REVERB)) {
                out.append(", tail continues after the region");
            }
            return out.toString();
        }
    }

    private static String trimNum(double value) {
        if (value == Math.floor(value)) {
            return String.valueOf((long) value);
        }
        return String.format(Locale.ENGLISH, "%.2f", value);
    }

    /** Presets only set real parameters; the user can then
     *  change every parameter before preview/export. */
    public static EffectRegion preset(String name) {
        EffectRegion e = new EffectRegion();
        if ("Small room reverb".equals(name)) {
            e.effect = EFFECT_REVERB; e.wetPercent = 22;
            e.roomSizePercent = 30; e.feedbackPercent = 42;
            e.dampingPercent = 45; e.preDelayMs = 8;
        } else if ("Hall reverb".equals(name)) {
            e.effect = EFFECT_REVERB; e.wetPercent = 38;
            e.roomSizePercent = 78; e.feedbackPercent = 68;
            e.dampingPercent = 30; e.preDelayMs = 35;
        } else if ("Mosque or large hall reverb".equals(name)) {
            e.effect = EFFECT_REVERB; e.wetPercent = 48;
            e.roomSizePercent = 95; e.feedbackPercent = 80;
            e.dampingPercent = 22; e.preDelayMs = 55;
        } else if ("Naat echo, gentle".equals(name)) {
            e.effect = EFFECT_ECHO; e.wetPercent = 28;
            e.delayMs = 320; e.feedbackPercent = 38;
            e.repeats = 4; e.dampingPercent = 35;
        } else if ("Naat echo, deep".equals(name)) {
            e.effect = EFFECT_ECHO; e.wetPercent = 42;
            e.delayMs = 460; e.feedbackPercent = 58;
            e.repeats = 7; e.dampingPercent = 28;
        } else if ("Slapback echo".equals(name)) {
            e.effect = EFFECT_ECHO; e.wetPercent = 30;
            e.delayMs = 110; e.feedbackPercent = 18;
            e.repeats = 2; e.dampingPercent = 20;
        } else if ("Mountain echo".equals(name)) {
            e.effect = EFFECT_ECHO; e.wetPercent = 45;
            e.delayMs = 750; e.feedbackPercent = 62;
            e.repeats = 8; e.dampingPercent = 45;
        } else if ("Speech clarity".equals(name)) {
            e.effect = EFFECT_BASS_TREBLE; e.wetPercent = 100;
            e.bassDb = -3; e.trebleDb = 4;
        } else if ("Warm voice".equals(name)) {
            e.effect = EFFECT_BASS_TREBLE; e.wetPercent = 100;
            e.bassDb = 4; e.trebleDb = -2;
        } else if ("Podcast compressor".equals(name)) {
            e.effect = EFFECT_COMPRESSOR; e.wetPercent = 100;
            e.thresholdDb = -18; e.ratio = 3; e.attackMs = 8;
            e.releaseMs = 160; e.makeupDb = 4;
        } else if ("Strong noise reduction".equals(name)) {
            e.effect = EFFECT_NOISE; e.wetPercent = 100;
            e.strengthPercent = 82; e.floorPercent = 8;
        } else if ("Gentle noise reduction".equals(name)) {
            e.effect = EFFECT_NOISE; e.wetPercent = 100;
            e.strengthPercent = 48; e.floorPercent = 22;
        }
        return e;
    }

    public static final String[] PRESET_NAMES = {
        "Custom settings below", "Small room reverb", "Hall reverb",
        "Mosque or large hall reverb", "Naat echo, gentle",
        "Naat echo, deep", "Slapback echo", "Mountain echo",
        "Speech clarity", "Warm voice", "Podcast compressor",
        "Gentle noise reduction", "Strong noise reduction"
    };

    // ================= music regions =================

    /** One added music/effect track on the output timeline. */
    public static final class MusicTrack {
        public String uri = "";
        public String name = "";
        public String credit = "";
        public long sourceStartMs;
        public long sourceEndMs;       // 0 = whole source
        public long sourceDurationMs;
        public long timelineStartMs;
        public long timelineEndMs;     // 0 = until main ends
        public double volumePercent = 30;
        public long fadeInMs;
        public long fadeOutMs;
        public boolean repeat = true;
        public boolean duckEnabled = true;
        public double duckPercent = 55;
        public double duckThresholdDb = -32;
        public double duckAttackMs = 80;
        public double duckReleaseMs = 450;
        public final List<AutomationPoint> automation =
            new ArrayList<AutomationPoint>();

        public MusicTrack copy() {
            MusicTrack t = new MusicTrack();
            t.uri = uri; t.name = name; t.credit = credit;
            t.sourceStartMs = sourceStartMs;
            t.sourceEndMs = sourceEndMs;
            t.sourceDurationMs = sourceDurationMs;
            t.timelineStartMs = timelineStartMs;
            t.timelineEndMs = timelineEndMs;
            t.volumePercent = volumePercent;
            t.fadeInMs = fadeInMs; t.fadeOutMs = fadeOutMs;
            t.repeat = repeat; t.duckEnabled = duckEnabled;
            t.duckPercent = duckPercent;
            t.duckThresholdDb = duckThresholdDb;
            t.duckAttackMs = duckAttackMs;
            t.duckReleaseMs = duckReleaseMs;
            for (AutomationPoint p : automation) {
                t.automation.add(p.copy());
            }
            return t;
        }

        public void validate(long mainDurationMs) {
            if (uri == null || uri.isEmpty()) {
                throw new IllegalArgumentException(
                    "Pick a music or sound file first.");
            }
            if (sourceStartMs < 0
                    || (sourceEndMs > 0
                        && sourceEndMs <= sourceStartMs)) {
                throw new IllegalArgumentException(
                    "Music source end must be after its start.");
            }
            if (timelineStartMs < 0
                    || (timelineEndMs > 0
                        && timelineEndMs <= timelineStartMs)) {
                throw new IllegalArgumentException(
                    "Music region end must be after its start.");
            }
            if (mainDurationMs > 0
                    && timelineStartMs >= mainDurationMs) {
                throw new IllegalArgumentException(
                    "Music starts after the end of the main file.");
            }
            if (volumePercent < 0 || volumePercent > 200) {
                throw new IllegalArgumentException(
                    "Music volume must be from 0 to 200 percent.");
            }
            if (fadeInMs < 0 || fadeOutMs < 0
                    || fadeInMs > 600000 || fadeOutMs > 600000) {
                throw new IllegalArgumentException(
                    "Music fades must be from 0 to 600 seconds.");
            }
            if (duckPercent < 0 || duckPercent > 95
                    || duckThresholdDb < -80 || duckThresholdDb > 0
                    || duckAttackMs < 0 || duckAttackMs > 5000
                    || duckReleaseMs < 1 || duckReleaseMs > 10000) {
                throw new IllegalArgumentException(
                    "Check ducking amount, threshold, attack and release.");
            }
        }

        public String words(int index, int total) {
            String region = timelineEndMs > timelineStartMs
                ? "from " + timeWords(timelineStartMs) + " to "
                    + timeWords(timelineEndMs)
                : timelineStartMs > 0
                    ? "from " + timeWords(timelineStartMs)
                        + " to the end"
                    : "whole file";
            return "Music track " + (index + 1) + " of " + total
                + ", " + name + ", " + region + ", volume "
                + Math.round(volumePercent) + " percent, "
                + (repeat ? "repeats to fill" : "plays once")
                + ", ducking " + (duckEnabled
                    ? "on, lowers by " + Math.round(duckPercent)
                        + " percent under loud main sound"
                    : "off")
                + (automation.isEmpty() ? ""
                    : ", total " + automation.size()
                        + " volume automation points");
        }
    }

    public static boolean trackWholeFile(MusicTrack track) {
        return track.timelineStartMs <= 0
            && track.timelineEndMs <= 0;
    }

    public static boolean effectWholeFile(EffectRegion effect) {
        return effect.startMs <= 0 && effect.endMs <= 0;
    }

    public static String[] presetNames() { return PRESET_NAMES; }
    public static String[] effectNames() { return EFFECT_NAMES; }
    public static String[] movementNames() { return MOVE_NAMES; }

    public static boolean mergeWithNext(List<Part> parts,
            int index) {
        return mergeParts(parts, index);
    }

    // ================= silence =================

    /**
     * Keep-ranges from 10 ms peak blocks. Threshold is dBFS,
     * gaps shorter than minGapMs stay, padMs of quiet is kept
     * at each edge so words are not clipped. This is the same
     * rule for audio export and video silence skipping.
     */
    public static List<long[]> silenceKeepRanges(int[] blockPeaks,
            long blockMs, double thresholdDb, long minGapMs,
            long padMs, boolean edgesOnly) {
        List<long[]> out = new ArrayList<long[]>();
        if (blockPeaks == null || blockPeaks.length == 0) return out;
        double threshold = 32768.0 * Math.pow(10, thresholdDb / 20.0);
        int first = -1;
        int last = -1;
        for (int i = 0; i < blockPeaks.length; i++) {
            if (blockPeaks[i] > threshold) {
                if (first < 0) first = i;
                last = i;
            }
        }
        if (first < 0) return out;
        long padBlocks = Math.max(0, padMs / Math.max(1, blockMs));
        if (edgesOnly) {
            out.add(new long[]{
                Math.max(0, first - padBlocks) * blockMs,
                Math.min(blockPeaks.length,
                    last + 1 + padBlocks) * blockMs});
            return out;
        }
        long minGapBlocks = Math.max(1,
            minGapMs / Math.max(1, blockMs));
        long start = Math.max(0, first - padBlocks);
        int prevLoud = first;
        for (int i = first + 1; i <= last; i++) {
            if (blockPeaks[i] <= threshold) continue;
            if (i - prevLoud - 1 >= minGapBlocks) {
                out.add(new long[]{start * blockMs,
                    Math.min(blockPeaks.length,
                        prevLoud + 1 + padBlocks) * blockMs});
                start = Math.max(0, i - padBlocks);
            }
            prevLoud = i;
        }
        out.add(new long[]{start * blockMs,
            Math.min(blockPeaks.length,
                last + 1 + padBlocks) * blockMs});
        return out;
    }

    // ================= pictures for audio-to-video =================

    public static final int MOVE_NONE = 0;
    public static final int MOVE_ZOOM_IN = 1;
    public static final int MOVE_ZOOM_OUT = 2;
    public static final int MOVE_PAN_LEFT = 3;
    public static final int MOVE_PAN_RIGHT = 4;
    public static final int MOVE_PAN_UP = 5;
    public static final int MOVE_PAN_DOWN = 6;
    public static final int MOVE_SLOW_TURN = 7;
    public static final int MOVE_STILL = MOVE_NONE;
    public static final int MOVE_TURN = MOVE_SLOW_TURN;

    public static final String[] MOVE_NAMES = {
        "Still picture", "Slow zoom in", "Slow zoom out",
        "Slow pan left", "Slow pan right", "Slow pan up",
        "Slow pan down", "Very slow turn"
    };

    public static final class PicturePart {
        public String uri = "";
        public String name = "";
        public long startMs;
        public long endMs;
        public int movement = MOVE_ZOOM_IN;
        public double movementPercent = 12;
        public int fit; // 0 whole picture/black,1 blur,2 fill crop,3 stretch

        public PicturePart copy() {
            PicturePart p = new PicturePart();
            p.uri = uri; p.name = name; p.startMs = startMs;
            p.endMs = endMs; p.movement = movement;
            p.movementPercent = movementPercent; p.fit = fit;
            return p;
        }

        public String words(int index, int total) {
            return "Picture " + (index + 1) + " of " + total
                + ", " + name + ", from " + timeWords(startMs)
                + " to " + timeWords(endMs) + ", "
                + MOVE_NAMES[Math.max(0, Math.min(
                    MOVE_NAMES.length - 1, movement))];
        }
    }

    /** Sort and validate picture timing. Overlaps are refused
     *  rather than silently changing the user's timing. */
    public static List<PicturePart> validatePictures(
            List<PicturePart> input, long audioDurationMs) {
        List<PicturePart> pictures = new ArrayList<PicturePart>();
        for (PicturePart p : input) pictures.add(p.copy());
        Collections.sort(pictures, new Comparator<PicturePart>() {
            public int compare(PicturePart a, PicturePart b) {
                return a.startMs < b.startMs ? -1
                    : a.startMs == b.startMs ? 0 : 1;
            }
        });
        if (pictures.isEmpty()) {
            throw new IllegalArgumentException(
                "Add at least one picture first.");
        }
        for (int i = 0; i < pictures.size(); i++) {
            PicturePart p = pictures.get(i);
            if (p.uri == null || p.uri.isEmpty()) {
                throw new IllegalArgumentException(
                    "Picture " + (i + 1) + " has no file.");
            }
            if (p.startMs < 0 || p.endMs <= p.startMs) {
                throw new IllegalArgumentException(
                    "Picture " + (i + 1)
                    + " end must be after its start.");
            }
            if (audioDurationMs > 0 && p.startMs >= audioDurationMs) {
                throw new IllegalArgumentException(
                    "Picture " + (i + 1)
                    + " starts after the audio ends.");
            }
            if (p.movement < 0 || p.movement >= MOVE_NAMES.length
                    || p.movementPercent < 0
                    || p.movementPercent > 60
                    || p.fit < 0 || p.fit > 3) {
                throw new IllegalArgumentException(
                    "Check picture " + (i + 1)
                    + " movement and fit settings.");
            }
            if (i > 0 && p.startMs < pictures.get(i - 1).endMs) {
                throw new IllegalArgumentException(
                    "Picture " + (i + 1) + " overlaps picture "
                    + i + ". Change its start or the previous end.");
            }
        }
        return pictures;
    }

    // ================= converter honesty =================

    public static final String AUDIO_INPUT_WORDS =
        "Audio input that this phone can decode: MP3, M4A or AAC, "
        + "WAV, OGG Vorbis, OGG Opus, FLAC, AMR-NB and AMR-WB. "
        + "The sound track of MP4, MOV, MKV, WebM and 3GP video "
        + "can also be edited when the phone has its decoder.";
    public static final String AUDIO_OUTPUT_WORDS =
        "Audio output: M4A with AAC, WAV, OGG Opus on Android 10 "
        + "and newer, AAC in an .aac file, AMR-NB and AMR-WB. "
        + "MP3 output is not offered because Android has no MP3 "
        + "encoder and no free MP3 encoder is bundled.";
    public static final String VIDEO_INPUT_WORDS =
        "Video input for re-encoding: MP4, MOV, MKV, WebM and 3GP "
        + "when this phone can decode the picture and sound inside, "
        + "commonly H.264, H.265, VP8 or VP9. Fast copy is only "
        + "for H.264, H.265 or MPEG-4 picture with AAC or AMR sound.";
    public static final String VIDEO_OUTPUT_WORDS =
        "Video output: MP4 with H.264 picture and AAC sound, GIF, "
        + "and a JPG frame picture. WebM, MKV, MOV and AVI output "
        + "are not offered with the free Media3 1.8 tools in this "
        + "app, so no fake button is shown for them.";

    /** Plain quality warning, or empty when no known loss. */
    public static String qualityWarning(int inWidth, int inHeight,
            int outWidth, int outHeight, int inVideoKbps,
            int outVideoKbps, int inAudioKbps, int outAudioKbps,
            boolean reencode) {
        StringBuilder out = new StringBuilder();
        if (reencode) {
            out.append("This export re-encodes, so quality can "
                + "fall a little even at the same size. Fast copy "
                + "keeps the original picture and sound exactly, "
                + "but it cannot apply effects and may start at "
                + "the nearest keyframe before the exact start.");
        }
        if (inWidth > 0 && outWidth > 0
                && (outWidth < inWidth || outHeight < inHeight)) {
            if (out.length() > 0) out.append(' ');
            out.append("Output size ").append(outWidth)
                .append(" by ").append(outHeight)
                .append(" is smaller than input ").append(inWidth)
                .append(" by ").append(inHeight)
                .append(", so picture detail will be lost.");
        }
        if (inVideoKbps > 0 && outVideoKbps > 0
                && outVideoKbps < inVideoKbps) {
            if (out.length() > 0) out.append(' ');
            out.append("Video bitrate ").append(outVideoKbps)
                .append(" kbps is lower than input about ")
                .append(inVideoKbps)
                .append(" kbps, so picture quality will fall.");
        }
        if (inAudioKbps > 0 && outAudioKbps > 0
                && outAudioKbps < inAudioKbps) {
            if (out.length() > 0) out.append(' ');
            out.append("Sound bitrate ").append(outAudioKbps)
                .append(" kbps is lower than input about ")
                .append(inAudioKbps)
                .append(" kbps, so sound quality will fall.");
        }
        return out.toString();
    }

    /** ADTS header for one raw AAC frame from MediaCodec.
     *  profile: 1 = AAC LC in ADTS terms (object type 2 minus 1). */
    public static byte[] adtsHeader(int frameLength,
            int sampleRate, int channels) {
        int[] rates = {96000, 88200, 64000, 48000, 44100, 32000,
            24000, 22050, 16000, 12000, 11025, 8000, 7350};
        int rateIndex = 4;
        for (int i = 0; i < rates.length; i++) {
            if (rates[i] == sampleRate) rateIndex = i;
        }
        int fullLength = frameLength + 7;
        byte[] h = new byte[7];
        h[0] = (byte) 0xff;
        h[1] = (byte) 0xf1;
        h[2] = (byte) ((1 << 6) | (rateIndex << 2)
            | ((channels >> 2) & 1));
        h[3] = (byte) (((channels & 3) << 6)
            | ((fullLength >> 11) & 3));
        h[4] = (byte) ((fullLength >> 3) & 0xff);
        h[5] = (byte) (((fullLength & 7) << 5) | 0x1f);
        h[6] = (byte) 0xfc;
        return h;
    }
}
