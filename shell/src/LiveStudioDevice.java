package __PACKAGE__;

import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.media.MediaFormat;
import android.os.BatteryManager;
import android.os.Build;
import android.os.PowerManager;

/**
 * Device capability probe + output profiles for BCW Live Studio.
 *
 * Read once when the studio opens (cheap, no polling): Android
 * version, RAM, hardware H.264 encoder limits, cameras, battery
 * and thermal state. Profiles (Auto/Light/Balanced/High) pick
 * resolution/FPS/bitrate the phone can really sustain; anything
 * unsupported is reported in plain words, never faked.
 *
 * Battery balance while live is a first-class rule: the engine
 * steps preview rate, then effects, then encoder bitrate/FPS
 * down as thermal status rises or battery falls, and tells the
 * member. Nothing here runs when the studio is closed.
 */
public final class LiveStudioDevice {

    private LiveStudioDevice() {}

    public static final class Caps {
        public int sdk;
        public long totalRamMb;
        public boolean hasHardwareAvc;
        public String avcEncoderName = "";
        public int maxWidth, maxHeight, maxFps;
        public int maxBitrateKbps;
        public boolean hasFrontCamera, hasBackCamera;
        public int batteryPct = -1;
        public boolean charging;
        public int thermalStatus = -1; // PowerManager.THERMAL_STATUS_*

        public String summary() {
            StringBuilder sb = new StringBuilder();
            sb.append("Android ").append(Build.VERSION.RELEASE)
              .append(", RAM about ").append(totalRamMb)
              .append(" MB. ");
            if (hasHardwareAvc) {
                sb.append("Hardware video encoder up to ")
                  .append(maxWidth).append(" by ").append(maxHeight)
                  .append(" at ").append(maxFps)
                  .append(" frames per second. ");
            } else {
                sb.append("No hardware H.264 encoder found; "
                    + "streaming may not work on this phone. ");
            }
            sb.append("Cameras: ");
            sb.append(hasFrontCamera ? "front " : "");
            sb.append(hasBackCamera ? "back" : "");
            if (!hasFrontCamera && !hasBackCamera) sb.append("none");
            sb.append(". ");
            if (batteryPct >= 0) {
                sb.append("Battery ").append(batteryPct)
                  .append(" percent")
                  .append(charging ? ", charging" : "")
                  .append(". ");
            }
            sb.append(thermalWords(thermalStatus));
            return sb.toString();
        }
    }

    public static Caps probe(Context ctx) {
        Caps c = new Caps();
        c.sdk = Build.VERSION.SDK_INT;
        try {
            ActivityManager am = (ActivityManager)
                ctx.getSystemService(Context.ACTIVITY_SERVICE);
            ActivityManager.MemoryInfo mi =
                new ActivityManager.MemoryInfo();
            if (am != null) {
                am.getMemoryInfo(mi);
                c.totalRamMb = mi.totalMem / (1024 * 1024);
            }
        } catch (Throwable ignored) {}
        try {
            MediaCodecList list = new MediaCodecList(
                MediaCodecList.REGULAR_CODECS);
            for (MediaCodecInfo info : list.getCodecInfos()) {
                if (!info.isEncoder()) continue;
                for (String type : info.getSupportedTypes()) {
                    if (!MediaFormat.MIMETYPE_VIDEO_AVC
                            .equalsIgnoreCase(type)) continue;
                    MediaCodecInfo.CodecCapabilities caps =
                        info.getCapabilitiesForType(type);
                    MediaCodecInfo.VideoCapabilities vc =
                        caps.getVideoCapabilities();
                    boolean hardware = Build.VERSION.SDK_INT >= 29
                        ? info.isHardwareAccelerated()
                        : !info.getName().startsWith("OMX.google");
                    if (vc == null) continue;
                    int w = vc.getSupportedWidths().getUpper();
                    int h = vc.getSupportedHeights().getUpper();
                    if (hardware && (!c.hasHardwareAvc
                            || w * h > c.maxWidth * c.maxHeight)) {
                        c.hasHardwareAvc = true;
                        c.avcEncoderName = info.getName();
                        c.maxWidth = w;
                        c.maxHeight = h;
                        c.maxFps = vc.getSupportedFrameRates()
                            .getUpper();
                        c.maxBitrateKbps =
                            vc.getBitrateRange().getUpper() / 1000;
                    }
                }
            }
        } catch (Throwable ignored) {}
        try {
            CameraManager cm = (CameraManager)
                ctx.getSystemService(Context.CAMERA_SERVICE);
            if (cm != null) {
                for (String id : cm.getCameraIdList()) {
                    Integer facing = cm.getCameraCharacteristics(id)
                        .get(CameraCharacteristics.LENS_FACING);
                    if (facing != null && facing
                            == CameraCharacteristics.LENS_FACING_FRONT) {
                        c.hasFrontCamera = true;
                    }
                    if (facing != null && facing
                            == CameraCharacteristics.LENS_FACING_BACK) {
                        c.hasBackCamera = true;
                    }
                }
            }
        } catch (Throwable ignored) {}
        int[] batt = battery(ctx);
        c.batteryPct = batt[0];
        c.charging = batt[1] == 1;
        c.thermalStatus = thermalStatus(ctx);
        return c;
    }

    /** @return {percent or -1, charging 1/0} */
    public static int[] battery(Context ctx) {
        try {
            Intent i = ctx.registerReceiver(null,
                new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (i != null) {
                int level = i.getIntExtra(
                    BatteryManager.EXTRA_LEVEL, -1);
                int scale = i.getIntExtra(
                    BatteryManager.EXTRA_SCALE, -1);
                int status = i.getIntExtra(
                    BatteryManager.EXTRA_STATUS, -1);
                int pct = (level >= 0 && scale > 0)
                    ? (int) (100f * level / scale) : -1;
                boolean charging = status
                        == BatteryManager.BATTERY_STATUS_CHARGING
                    || status == BatteryManager.BATTERY_STATUS_FULL;
                return new int[]{pct, charging ? 1 : 0};
            }
        } catch (Throwable ignored) {}
        return new int[]{-1, 0};
    }

    /** PowerManager thermal status, -1 when the phone does not
     *  report it (below Android 10). */
    public static int thermalStatus(Context ctx) {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                PowerManager pm = (PowerManager)
                    ctx.getSystemService(Context.POWER_SERVICE);
                if (pm != null) return pm.getCurrentThermalStatus();
            }
        } catch (Throwable ignored) {}
        return -1;
    }

    public static String thermalWords(int status) {
        switch (status) {
            case 0: return "Phone temperature normal.";
            case 1: return "Phone slightly warm.";
            case 2: return "Phone warm; quality may step down "
                + "to protect the battery.";
            case 3: return "Phone hot; streaming quality is "
                + "reduced and the phone may slow down.";
            case 4: case 5: case 6:
                return "Phone very hot; consider stopping to let "
                    + "it cool.";
            default: return "Phone temperature not reported.";
        }
    }

    /**
     * Apply a named profile to settings, clamped to what the
     * encoder supports. Custom leaves the member's numbers.
     * Canvas shape is kept; only the long side changes.
     */
    public static void applyProfile(
            LiveStudioStore.Settings s, Caps caps) {
        String p = s.profile;
        if ("custom".equals(p)) return;
        int longSide, fps, vKbps, aKbps;
        if ("light".equals(p)) {
            longSide = 854; fps = 24; vKbps = 1200; aKbps = 96;
        } else if ("high".equals(p)) {
            longSide = 1920; fps = 30; vKbps = 4500; aKbps = 160;
        } else if ("balanced".equals(p)) {
            longSide = 1280; fps = 30; vKbps = 2500; aKbps = 128;
        } else { // auto: from RAM + encoder ceiling
            if (caps.totalRamMb > 0 && caps.totalRamMb < 3000) {
                longSide = 854; fps = 24; vKbps = 1200; aKbps = 96;
            } else if (caps.totalRamMb >= 6000
                    && caps.maxWidth >= 1920) {
                longSide = 1920; fps = 30; vKbps = 4500;
                aKbps = 160;
            } else {
                longSide = 1280; fps = 30; vKbps = 2500;
                aKbps = 128;
            }
        }
        if (caps.maxWidth > 0) {
            longSide = Math.min(longSide,
                Math.max(caps.maxWidth, caps.maxHeight));
        }
        if (caps.maxFps > 0) fps = Math.min(fps, caps.maxFps);
        if (caps.maxBitrateKbps > 0) {
            vKbps = Math.min(vKbps, caps.maxBitrateKbps);
        }
        int shortSide = longSide * 9 / 16;
        shortSide -= shortSide % 2;
        longSide -= longSide % 2;
        if ("portrait".equals(s.canvas)) {
            s.width = shortSide; s.height = longSide;
        } else if ("square".equals(s.canvas)) {
            s.width = longSide; s.height = longSide;
        } else {
            s.width = longSide; s.height = shortSide;
        }
        s.fps = fps;
        s.videoBitrateKbps = vKbps;
        s.audioBitrateKbps = aKbps;
    }

    /**
     * Plain-words load check before going live. Returns null
     * when the setup looks sustainable, else the warning.
     * Budget: each playing video, the camera, screen capture
     * and each destination cost load; the same encode is reused
     * for all destinations, so destinations mainly cost network.
     */
    public static String loadWarning(LiveStudioStore.State state,
                                     Caps caps) {
        LiveStudioStore.Scene scene = state.activeScene();
        int videos = 0, cameras = 0, screens = 0;
        if (scene != null) {
            for (LiveStudioStore.Source src : scene.sources) {
                if (!src.visible) continue;
                if (LiveStudioStore.SRC_VIDEO.equals(src.type)
                        && src.playing) videos++;
                if (LiveStudioStore.SRC_CAMERA_FRONT.equals(src.type)
                        || LiveStudioStore.SRC_CAMERA_BACK
                            .equals(src.type)) cameras++;
                if (LiveStudioStore.SRC_SCREEN.equals(src.type)) {
                    screens++;
                }
            }
        }
        int destinations = 0;
        for (LiveStudioStore.Destination d : state.destinations) {
            if (d.enabled && d.ready()) destinations++;
        }
        int load = videos * 3 + cameras * 2 + screens * 3
            + destinations;
        LiveStudioStore.Settings s = state.settings;
        if (s.width * s.height >= 1920 * 1080) load += 3;
        else if (s.width * s.height >= 1280 * 720) load += 1;
        if (caps.totalRamMb > 0 && caps.totalRamMb < 3000) load += 2;
        if (videos > 1) {
            return "Warning: " + videos + " videos playing at once "
                + "is heavy for a phone. The stream may stutter "
                + "and the battery will drain fast.";
        }
        if (load >= 9) {
            return "Warning: this scene is heavy ("
                + (cameras > 0 ? "camera, " : "")
                + (screens > 0 ? "screen capture, " : "")
                + videos + " video, " + destinations
                + " destinations, " + s.width + " by " + s.height
                + "). If the phone gets hot, BCW will lower "
                + "preview and quality step by step.";
        }
        if (caps.batteryPct >= 0 && caps.batteryPct < 20
                && !caps.charging) {
            return "Warning: battery is " + caps.batteryPct
                + " percent and not charging. Live streaming "
                + "uses battery quickly.";
        }
        return null;
    }

    /** Upload speed the chosen output needs, in plain words. */
    public static String uploadWords(
            LiveStudioStore.Settings s, int destinations) {
        int perDest = s.videoBitrateKbps + s.audioBitrateKbps;
        int total = perDest * Math.max(1, destinations);
        return "Needs about " + (total / 1000.0)
            + " megabits per second upload"
            + (destinations > 1
                ? " in total for " + destinations
                    + " destinations (the same stream is sent to "
                    + "each, so upload adds up)"
                : "")
            + ". 720p needs roughly 4 to 6 megabits upload to be "
            + "safe, 1080p roughly 8 to 12.";
    }
}
