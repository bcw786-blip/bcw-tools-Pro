package __PACKAGE__;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * BCW Live Studio data model + encrypted persistence.
 *
 * Everything the member sets up (scenes, sources, destinations,
 * stream keys, titles, mixer and output settings) is stored ONLY
 * as one AES-256-GCM encrypted file in the app's private storage.
 * The key lives in the Android Keystore and never leaves the
 * phone, so copying the file off the phone gives nothing readable
 * and stream keys are never in plain text on disk.
 *
 * Scene-collection backup export/import uses a member-chosen
 * password (PBKDF2-HMAC-SHA256, 120k rounds) + AES-256-GCM, so a
 * backup file is safe to keep or send to another of his phones.
 *
 * No secret of BCW's is in here and nothing is sent anywhere:
 * destinations are contacted directly by LiveStudioRtmp.
 */
public final class LiveStudioStore {

    private LiveStudioStore() {}

    // ------------------------------------------------ source types
    public static final String SRC_CAMERA_FRONT = "camera_front";
    public static final String SRC_CAMERA_BACK = "camera_back";
    public static final String SRC_SCREEN = "screen";
    public static final String SRC_IMAGE = "image";
    public static final String SRC_VIDEO = "video";
    public static final String SRC_AUDIO = "audio";
    public static final String SRC_TEXT = "text";
    public static final String SRC_TICKER = "ticker";
    public static final String SRC_CLOCK = "clock";
    public static final String SRC_COUNTDOWN = "countdown";
    public static final String SRC_COLOR = "color";
    public static final String SRC_GUEST = "guest";

    public static String sourceTypeWords(String type) {
        if (SRC_CAMERA_FRONT.equals(type)) return "Front camera";
        if (SRC_CAMERA_BACK.equals(type)) return "Back camera";
        if (SRC_SCREEN.equals(type)) return "Phone screen";
        if (SRC_IMAGE.equals(type)) return "Picture or logo";
        if (SRC_VIDEO.equals(type)) return "Video file";
        if (SRC_AUDIO.equals(type)) return "Audio or music file";
        if (SRC_TEXT.equals(type)) return "Text";
        if (SRC_TICKER.equals(type)) return "Scrolling ticker text";
        if (SRC_CLOCK.equals(type)) return "Clock and date";
        if (SRC_COUNTDOWN.equals(type)) return "Countdown timer";
        if (SRC_COLOR.equals(type)) return "Colour background";
        if (SRC_GUEST.equals(type)) return "Guest camera";
        return type;
    }

    public static boolean sourceHasPicture(String type) {
        return !SRC_AUDIO.equals(type);
    }
    public static boolean sourceHasSound(String type) {
        return SRC_VIDEO.equals(type) || SRC_AUDIO.equals(type)
            || SRC_GUEST.equals(type);
    }

    /** One source inside a scene. All geometry is numeric percent
     *  of the canvas so a screen reader can set exact values:
     *  x/y = top-left corner, w/h = size, crop = percent cut off
     *  each edge of the source picture itself. */
    public static final class Source {
        public String id = UUID.randomUUID().toString();
        public String name = "Source";
        public String type = SRC_TEXT;
        public String uri = "";          // image/video/audio file
        public String text = "";         // text/ticker/countdown label
        public boolean visible = true;
        public boolean locked = false;
        public int x = 0, y = 0, w = 100, h = 100;
        public int cropLeft = 0, cropTop = 0;
        public int cropRight = 0, cropBottom = 0;
        public int opacity = 100;        // percent
        public int rotation = 0;         // degrees
        public boolean flipHorizontal = false;
        public int volume = 80;          // percent, sound sources
        public boolean muted = false;
        public boolean loop = false;
        public int trimStartSec = 0;
        public int trimEndSec = 0;       // 0 = to the end
        public int textColor = 0xFFFFFFFF;
        public int backColor = 0xB0000000;
        public int fontSizePct = 6;      // percent of canvas height
        public int countdownSec = 300;
        public int tickerSpeed = 5;      // 1..10
        public boolean playing = true;   // video/audio transport
        public String guestId = "";      // guest source link
        /** Audio/video source uses the Background ducking
         *  channel instead of Music/Video. */
        public boolean backgroundAudio = false;

        public Source copy() {
            Source s = new Source();
            s.id = UUID.randomUUID().toString();
            s.name = name + " copy";
            s.type = type; s.uri = uri; s.text = text;
            s.visible = visible; s.locked = locked;
            s.x = x; s.y = y; s.w = w; s.h = h;
            s.cropLeft = cropLeft; s.cropTop = cropTop;
            s.cropRight = cropRight; s.cropBottom = cropBottom;
            s.opacity = opacity; s.rotation = rotation;
            s.flipHorizontal = flipHorizontal;
            s.volume = volume; s.muted = muted; s.loop = loop;
            s.trimStartSec = trimStartSec; s.trimEndSec = trimEndSec;
            s.textColor = textColor; s.backColor = backColor;
            s.fontSizePct = fontSizePct;
            s.countdownSec = countdownSec;
            s.tickerSpeed = tickerSpeed; s.playing = playing;
            s.guestId = guestId;
            s.backgroundAudio = backgroundAudio;
            return s;
        }

        JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("id", id); o.put("name", name); o.put("type", type);
            o.put("uri", uri); o.put("text", text);
            o.put("visible", visible); o.put("locked", locked);
            o.put("x", x); o.put("y", y); o.put("w", w); o.put("h", h);
            o.put("cl", cropLeft); o.put("ct", cropTop);
            o.put("cr", cropRight); o.put("cb", cropBottom);
            o.put("opacity", opacity); o.put("rotation", rotation);
            o.put("flip", flipHorizontal);
            o.put("volume", volume); o.put("muted", muted);
            o.put("loop", loop);
            o.put("trimStart", trimStartSec);
            o.put("trimEnd", trimEndSec);
            o.put("textColor", textColor);
            o.put("backColor", backColor);
            o.put("fontSizePct", fontSizePct);
            o.put("countdownSec", countdownSec);
            o.put("tickerSpeed", tickerSpeed);
            o.put("playing", playing);
            o.put("guestId", guestId);
            o.put("backgroundAudio", backgroundAudio);
            return o;
        }

        static Source fromJson(JSONObject o) {
            Source s = new Source();
            s.id = o.optString("id", s.id);
            s.name = o.optString("name", "Source");
            s.type = o.optString("type", SRC_TEXT);
            s.uri = o.optString("uri", "");
            s.text = o.optString("text", "");
            s.visible = o.optBoolean("visible", true);
            s.locked = o.optBoolean("locked", false);
            s.x = o.optInt("x", 0); s.y = o.optInt("y", 0);
            s.w = o.optInt("w", 100); s.h = o.optInt("h", 100);
            s.cropLeft = o.optInt("cl", 0);
            s.cropTop = o.optInt("ct", 0);
            s.cropRight = o.optInt("cr", 0);
            s.cropBottom = o.optInt("cb", 0);
            s.opacity = o.optInt("opacity", 100);
            s.rotation = o.optInt("rotation", 0);
            s.flipHorizontal = o.optBoolean("flip", false);
            s.volume = o.optInt("volume", 80);
            s.muted = o.optBoolean("muted", false);
            s.loop = o.optBoolean("loop", false);
            s.trimStartSec = o.optInt("trimStart", 0);
            s.trimEndSec = o.optInt("trimEnd", 0);
            s.textColor = o.optInt("textColor", 0xFFFFFFFF);
            s.backColor = o.optInt("backColor", 0xB0000000);
            s.fontSizePct = o.optInt("fontSizePct", 6);
            s.countdownSec = o.optInt("countdownSec", 300);
            s.tickerSpeed = o.optInt("tickerSpeed", 5);
            s.playing = o.optBoolean("playing", true);
            s.guestId = o.optString("guestId", "");
            s.backgroundAudio = o.optBoolean(
                "backgroundAudio", false);
            return s;
        }
    }

    public static final class Scene {
        public String id = UUID.randomUUID().toString();
        public String name = "Scene";
        public String transition = "cut";   // cut | fade
        public int transitionMs = 500;
        /** Optional per-scene audio behaviour, only when the
         *  user enables it in scene settings. Default "keep":
         *  scene switch changes picture/layout only and never
         *  auto-mutes host or guests. Values: keep |
         *  mute_host_mic | duck_media | mute_host_and_duck. */
        public String audioBehaviour = "keep";
        public final List<Source> sources = new ArrayList<Source>();

        public Scene copy() {
            Scene sc = new Scene();
            sc.id = UUID.randomUUID().toString();
            sc.name = name + " copy";
            sc.transition = transition;
            sc.transitionMs = transitionMs;
            sc.audioBehaviour = audioBehaviour;
            for (Source s : sources) {
                Source c = s.copy();
                c.name = s.name;
                sc.sources.add(c);
            }
            return sc;
        }

        public Source sourceById(String sourceId) {
            for (Source s : sources) {
                if (s.id.equals(sourceId)) return s;
            }
            return null;
        }

        JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("id", id); o.put("name", name);
            o.put("transition", transition);
            o.put("transitionMs", transitionMs);
            o.put("audioBehaviour", audioBehaviour);
            JSONArray arr = new JSONArray();
            for (Source s : sources) arr.put(s.toJson());
            o.put("sources", arr);
            return o;
        }

        static Scene fromJson(JSONObject o) {
            Scene sc = new Scene();
            sc.id = o.optString("id", sc.id);
            sc.name = o.optString("name", "Scene");
            sc.transition = o.optString("transition", "cut");
            sc.transitionMs = o.optInt("transitionMs", 500);
            sc.audioBehaviour = o.optString("audioBehaviour",
                "keep");
            JSONArray arr = o.optJSONArray("sources");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject so = arr.optJSONObject(i);
                    if (so != null) sc.sources.add(Source.fromJson(so));
                }
            }
            return sc;
        }
    }

    /** One place to stream to. Two honest kinds:
     *  - stream_key: serverUrl + the member's own key from that
     *    platform's dashboard, encrypted in this store.
     *  - youtube_connect: the member's Google/YouTube account is
     *    connected through BCW's server; only non-secret channel
     *    identity and broadcast settings live here. The refresh
     *    token stays encrypted on the server and each broadcast's
     *    ingestion address/stream name stay in memory only. */
    public static final class Destination {
        public String id = UUID.randomUUID().toString();
        public String name = "Destination";
        public String platform = "custom";
        public String kind = "stream_key"; // stream_key|youtube_connect
        public String channelId = "";
        public String channelTitle = "";
        public String channelHandle = "";
        public String categoryId = "";
        public String serverUrl = "";
        public String streamKey = "";
        public String title = "";
        public String description = "";
        public String privacy = "public";
        public String category = "";
        public boolean enabled = true;

        public boolean isYouTubeConnect() {
            return "youtube_connect".equals(kind);
        }

        public boolean ready() {
            if (isYouTubeConnect()) {
                return channelId != null
                    && !channelId.trim().isEmpty()
                    && title != null && !title.trim().isEmpty();
            }
            return serverUrl != null
                && (serverUrl.startsWith("rtmp://")
                    || serverUrl.startsWith("rtmps://"))
                && streamKey != null && !streamKey.trim().isEmpty();
        }

        JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("id", id); o.put("name", name);
            o.put("platform", platform);
            o.put("kind", kind);
            o.put("channelId", channelId);
            o.put("channelTitle", channelTitle);
            o.put("channelHandle", channelHandle);
            o.put("categoryId", categoryId);
            // A connected YouTube destination never persists an
            // ingestion address or stream name, even if an older
            // backup or a bug put values in these fields.
            o.put("serverUrl", isYouTubeConnect() ? "" : serverUrl);
            o.put("streamKey", isYouTubeConnect() ? "" : streamKey);
            o.put("title", title);
            o.put("description", description);
            o.put("privacy", privacy);
            o.put("category", category);
            o.put("enabled", enabled);
            return o;
        }

        static Destination fromJson(JSONObject o) {
            Destination d = new Destination();
            d.id = o.optString("id", d.id);
            d.name = o.optString("name", "Destination");
            d.platform = o.optString("platform", "custom");
            d.kind = o.optString("kind", "stream_key");
            if (!"youtube_connect".equals(d.kind)) {
                d.kind = "stream_key";
            }
            d.channelId = o.optString("channelId", "");
            d.channelTitle = o.optString("channelTitle", "");
            d.channelHandle = o.optString("channelHandle", "");
            d.categoryId = o.optString("categoryId", "");
            d.serverUrl = d.isYouTubeConnect() ? ""
                : o.optString("serverUrl", "");
            d.streamKey = d.isYouTubeConnect() ? ""
                : o.optString("streamKey", "");
            d.title = o.optString("title", "");
            d.description = o.optString("description", "");
            d.privacy = o.optString("privacy", "public");
            d.category = o.optString("category", "");
            d.enabled = o.optBoolean("enabled", true);
            return d;
        }
    }

    /** Platform presets: the public ingest address each platform
     *  itself publishes for encoder software, plus plain words on
     *  where the member gets his own key. The address stays
     *  editable because platforms move servers. */
    public static final String[][] PLATFORMS = {
        {"youtube", "YouTube",
         "rtmp://a.rtmp.youtube.com/live2",
         "Stream-key fallback: in YouTube Studio open Go Live, "
         + "then Stream, and copy your stream key. Title, "
         + "description and privacy are set on that same YouTube "
         + "page before you go live; BCW sends the picture and "
         + "sound to your key. Or use Add YouTube connected "
         + "channel to connect your Google account and set the "
         + "title, description, privacy and category in BCW."},
        {"facebook", "Facebook",
         "rtmps://live-api-s.facebook.com:443/rtmp/",
         "On Facebook open Live video, choose Use stream key, "
         + "and copy the key for your profile or Page. Title and "
         + "privacy are set on that Facebook page. Signing in "
         + "inside BCW needs Meta app review which BCW does not "
         + "have yet."},
        {"twitch", "Twitch",
         "rtmp://live.twitch.tv/app/",
         "In your Twitch Creator Dashboard open Settings, then "
         + "Stream, and copy your primary stream key. Title and "
         + "category are set in Twitch Stream Manager."},
        {"kick", "Kick",
         "rtmps://fa723fc1b171.global-contribute.live-video.net/app/",
         "In your Kick Creator Dashboard open Settings, then "
         + "Stream, and copy your stream key and stream URL. If "
         + "Kick shows a different URL, paste that one here "
         + "instead of the filled-in address."},
        {"tiktok", "TikTok",
         "",
         "TikTok only gives a server address and key to some "
         + "accounts. If your TikTok LIVE Center shows Go live "
         + "with third-party software, copy its server URL and "
         + "key here. If it does not show that, TikTok has not "
         + "enabled it for your account and no app can stream "
         + "there for you yet."},
        {"x", "X (Twitter)",
         "rtmp://va.pscp.tv:80/x/",
         "In X Media Studio Producer create a live source and "
         + "copy its RTMP URL and stream key. If X shows a "
         + "different URL, paste that one here. X live access "
         + "depends on your account."},
        {"custom", "Custom RTMP or RTMPS server",
         "",
         "Any server that accepts RTMP or RTMPS: paste its "
         + "server address and your stream key."},
    };

    public static String platformWords(String platform) {
        for (String[] p : PLATFORMS) {
            if (p[0].equals(platform)) return p[1];
        }
        return "Custom server";
    }

    /** Ducking for one target channel (Music, Video or
     *  Background). Default on, triggered by host speech,
     *  guest speech and Hold to talk, level 25 percent,
     *  fade down 150 ms, fade up 600 ms. */
    public static final class Duck {
        public boolean on = true;
        public boolean triggerHost = true;
        public boolean triggerGuest = true;
        public boolean triggerHold = true;
        public int levelPct = 25;
        public int fadeDownMs = 150;
        public int fadeUpMs = 600;
        JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("on", on);
            o.put("triggerHost", triggerHost);
            o.put("triggerGuest", triggerGuest);
            o.put("triggerHold", triggerHold);
            o.put("levelPct", levelPct);
            o.put("fadeDownMs", fadeDownMs);
            o.put("fadeUpMs", fadeUpMs);
            return o;
        }
        static Duck fromJson(JSONObject o, boolean defOn,
                int defLevel) {
            Duck d = new Duck();
            d.on = defOn;
            d.levelPct = defLevel;
            if (o == null) return d;
            d.on = o.optBoolean("on", defOn);
            d.triggerHost = o.optBoolean("triggerHost", true);
            d.triggerGuest = o.optBoolean("triggerGuest", true);
            d.triggerHold = o.optBoolean("triggerHold", true);
            d.levelPct = Math.max(0, Math.min(100,
                o.optInt("levelPct", defLevel)));
            d.fadeDownMs = Math.max(0, Math.min(5000,
                o.optInt("fadeDownMs", 150)));
            d.fadeUpMs = Math.max(0, Math.min(5000,
                o.optInt("fadeUpMs", 600)));
            return d;
        }
    }

    public static final class Settings {
        public String profile = "auto"; // auto|light|balanced|high|custom
        public String canvas = "landscape"; // landscape|portrait|square
        public int width = 1280, height = 720;
        public int fps = 30;
        public int videoBitrateKbps = 2500;
        public int audioBitrateKbps = 128;
        public int keyframeSec = 2;
        public boolean readerMute = false;  // owner order: default Off
        public boolean readerMuteHeadphonesExempt = true;
        public int duckLevelPct = 25;       // media level under voice
        public int holdDuckPct = 15;        // media level in hold-to-talk
        public boolean duckingOn = true;
        public Duck musicDuck = new Duck();
        public Duck videoDuck = new Duck();
        public Duck backgroundDuck = new Duck();
        public int masterVolume = 100;
        public int micVolume = 100;
        public boolean micMuted = false;
        // Global mixer channels, same in every scene. Per-source
        // volume in Sources is a trim on top of these.
        public int videoVolume = 100;
        public boolean videoMuted = false;
        public int musicVolume = 100;
        public boolean musicMuted = false;
        // Internal (other-app) audio via AudioPlaybackCapture:
        // off by default, Android consent every session, only
        // apps that allow capture are heard (owner note).
        public boolean internalAudioOn = false;
        public int internalVolume = 80;
        public boolean internalMuted = false;
        // Hear background music on this phone (monitor). Off by
        // default so existing behaviour/sound never changes.
        public boolean bgMusicMonitorOn = false;
        public boolean confirmBeforeLive = true;
        public boolean previewOn = true;
        /** Auto step-down of preview/effects/bitrate when the
         *  phone gets hot or battery runs low while live. */
        public boolean batterySaver = true;
        public String activeSceneId = "";
        /** One-time removal of the exact untouched old starter
         *  scenes (owner, 2026-12-29 evening). Set on the new
         *  simple starter and after that one migration, so
         *  ready-made scenes added later from Templates are
         *  never removed. */
        public boolean starterMigrationDone = false;
        // Guests (separate feature control, Hidden/Off ordinary,
        // Owner+Admin testing, For testers Off initially).
        public int maxGuests = 3;          // hard cap 4
        public boolean guestVideoAllowed = false; // audio-first
        public int guestVideoHeight = 360; // 360|480|720 cap
        public int guestMonitorVolume = 60; // host hears guests
        public boolean guestsHearHost = true;
        public int usageGuardGb = 800;     // monthly SFU guard

        JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("profile", profile); o.put("canvas", canvas);
            o.put("width", width); o.put("height", height);
            o.put("fps", fps);
            o.put("videoBitrateKbps", videoBitrateKbps);
            o.put("audioBitrateKbps", audioBitrateKbps);
            o.put("keyframeSec", keyframeSec);
            o.put("readerMute", readerMute);
            o.put("readerMuteHeadphonesExempt",
                  readerMuteHeadphonesExempt);
            o.put("duckLevelPct", duckLevelPct);
            o.put("holdDuckPct", holdDuckPct);
            o.put("duckingOn", duckingOn);
            o.put("musicDuck", musicDuck.toJson());
            o.put("videoDuck", videoDuck.toJson());
            o.put("backgroundDuck", backgroundDuck.toJson());
            o.put("masterVolume", masterVolume);
            o.put("micVolume", micVolume);
            o.put("micMuted", micMuted);
            o.put("videoVolume", videoVolume);
            o.put("videoMuted", videoMuted);
            o.put("musicVolume", musicVolume);
            o.put("musicMuted", musicMuted);
            o.put("internalAudioOn", internalAudioOn);
            o.put("internalVolume", internalVolume);
            o.put("internalMuted", internalMuted);
            o.put("bgMusicMonitorOn", bgMusicMonitorOn);
            o.put("confirmBeforeLive", confirmBeforeLive);
            o.put("previewOn", previewOn);
            o.put("batterySaver", batterySaver);
            o.put("activeSceneId", activeSceneId);
            o.put("starterMigrationDone", starterMigrationDone);
            o.put("maxGuests", maxGuests);
            o.put("guestVideoAllowed", guestVideoAllowed);
            o.put("guestVideoHeight", guestVideoHeight);
            o.put("guestMonitorVolume", guestMonitorVolume);
            o.put("guestsHearHost", guestsHearHost);
            o.put("usageGuardGb", usageGuardGb);
            return o;
        }

        static Settings fromJson(JSONObject o) {
            Settings s = new Settings();
            if (o == null) return s;
            s.profile = o.optString("profile", "auto");
            s.canvas = o.optString("canvas", "landscape");
            s.width = o.optInt("width", 1280);
            s.height = o.optInt("height", 720);
            s.fps = o.optInt("fps", 30);
            s.videoBitrateKbps = o.optInt("videoBitrateKbps", 2500);
            s.audioBitrateKbps = o.optInt("audioBitrateKbps", 128);
            s.keyframeSec = o.optInt("keyframeSec", 2);
            s.readerMute = o.optBoolean("readerMute", false);
            s.readerMuteHeadphonesExempt =
                o.optBoolean("readerMuteHeadphonesExempt", true);
            s.duckLevelPct = o.optInt("duckLevelPct", 25);
            s.holdDuckPct = o.optInt("holdDuckPct", 15);
            s.duckingOn = o.optBoolean("duckingOn", true);
            s.musicDuck = Duck.fromJson(
                o.optJSONObject("musicDuck"), s.duckingOn,
                s.duckLevelPct);
            s.videoDuck = Duck.fromJson(
                o.optJSONObject("videoDuck"), s.duckingOn,
                s.duckLevelPct);
            s.backgroundDuck = Duck.fromJson(
                o.optJSONObject("backgroundDuck"), s.duckingOn,
                s.duckLevelPct);
            s.masterVolume = o.optInt("masterVolume", 100);
            s.micVolume = o.optInt("micVolume", 100);
            s.micMuted = o.optBoolean("micMuted", false);
            s.videoVolume = o.optInt("videoVolume", 100);
            s.videoMuted = o.optBoolean("videoMuted", false);
            s.musicVolume = o.optInt("musicVolume", 100);
            s.musicMuted = o.optBoolean("musicMuted", false);
            s.internalAudioOn =
                o.optBoolean("internalAudioOn", false);
            s.internalVolume = o.optInt("internalVolume", 80);
            s.internalMuted =
                o.optBoolean("internalMuted", false);
            s.bgMusicMonitorOn =
                o.optBoolean("bgMusicMonitorOn", false);
            s.confirmBeforeLive =
                o.optBoolean("confirmBeforeLive", true);
            s.previewOn = o.optBoolean("previewOn", true);
            s.batterySaver = o.optBoolean("batterySaver", true);
            s.activeSceneId = o.optString("activeSceneId", "");
            s.starterMigrationDone =
                o.optBoolean("starterMigrationDone", false);
            s.maxGuests = Math.max(1, Math.min(4,
                o.optInt("maxGuests", 3)));
            s.guestVideoAllowed =
                o.optBoolean("guestVideoAllowed", false);
            s.guestVideoHeight = o.optInt("guestVideoHeight", 360);
            s.guestMonitorVolume =
                o.optInt("guestMonitorVolume", 60);
            s.guestsHearHost = o.optBoolean("guestsHearHost", true);
            s.usageGuardGb = Math.max(100, Math.min(950,
                o.optInt("usageGuardGb", 800)));
            return s;
        }
    }

    public static final class State {
        public final List<Scene> scenes = new ArrayList<Scene>();
        public final List<Destination> destinations =
            new ArrayList<Destination>();
        public Settings settings = new Settings();

        public Scene sceneById(String id) {
            for (Scene sc : scenes) if (sc.id.equals(id)) return sc;
            return scenes.isEmpty() ? null : scenes.get(0);
        }
        public Scene activeScene() {
            return sceneById(settings.activeSceneId);
        }
        public Destination destinationById(String id) {
            for (Destination d : destinations) {
                if (d.id.equals(id)) return d;
            }
            return null;
        }

        public JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("version", 1);
            JSONArray sc = new JSONArray();
            for (Scene s : scenes) sc.put(s.toJson());
            o.put("scenes", sc);
            JSONArray ds = new JSONArray();
            for (Destination d : destinations) ds.put(d.toJson());
            o.put("destinations", ds);
            o.put("settings", settings.toJson());
            return o;
        }

        public static State fromJson(JSONObject o) {
            State st = new State();
            JSONArray sc = o.optJSONArray("scenes");
            if (sc != null) {
                for (int i = 0; i < sc.length(); i++) {
                    JSONObject so = sc.optJSONObject(i);
                    if (so != null) st.scenes.add(Scene.fromJson(so));
                }
            }
            JSONArray ds = o.optJSONArray("destinations");
            if (ds != null) {
                for (int i = 0; i < ds.length(); i++) {
                    JSONObject dobj = ds.optJSONObject(i);
                    if (dobj != null) {
                        st.destinations.add(Destination.fromJson(dobj));
                    }
                }
            }
            st.settings = Settings.fromJson(o.optJSONObject("settings"));
            return st;
        }
    }

    /** First-open starter (owner, 2026-12-29 evening): ONE
     *  simple scene only, a background colour plus an optional
     *  hidden logo picture. No camera is forced and no
     *  ready-made scenes confuse the start; those live only
     *  under Templates. */
    public static State starterState() {
        State st = new State();
        Scene scene = new Scene();
        scene.name = "My scene";
        Source bg = new Source();
        bg.name = "Background colour";
        bg.type = SRC_COLOR;
        bg.backColor = 0xFF10243E;
        scene.sources.add(bg);
        Source logo = new Source();
        logo.name = "Logo picture";
        logo.type = SRC_IMAGE;
        logo.x = 25; logo.y = 20; logo.w = 50; logo.h = 50;
        logo.visible = false;
        scene.sources.add(logo);
        st.scenes.add(scene);
        st.settings.activeSceneId = scene.id;
        st.settings.starterMigrationDone = true;
        return st;
    }

    /** The old three ready-made scenes, now only added when
     *  the member asks for them in Templates. Also the exact
     *  reference for the one-time untouched-starter removal:
     *  a scene counts as untouched only when every field
     *  except ids still matches one of these. */
    public static State templateStandardState() {
        State st = new State();
        Scene talk = new Scene();
        talk.name = "Camera talk";
        Source cam = new Source();
        cam.name = "Front camera";
        cam.type = SRC_CAMERA_FRONT;
        talk.sources.add(cam);
        Source logo = new Source();
        logo.name = "Logo picture";
        logo.type = SRC_IMAGE;
        logo.x = 82; logo.y = 3; logo.w = 15; logo.h = 15;
        logo.visible = false;
        talk.sources.add(logo);
        Source banner = new Source();
        banner.name = "Name banner";
        banner.type = SRC_TEXT;
        banner.text = "Blind Communication World";
        banner.x = 3; banner.y = 86; banner.w = 60; banner.h = 11;
        talk.sources.add(banner);
        Source ticker = new Source();
        ticker.name = "Ticker";
        ticker.type = SRC_TICKER;
        ticker.text = "Welcome to Blind Communication World";
        ticker.x = 0; ticker.y = 94; ticker.w = 100; ticker.h = 6;
        ticker.visible = false;
        talk.sources.add(ticker);
        st.scenes.add(talk);

        Scene soon = new Scene();
        soon.name = "Starting soon";
        Source bg = new Source();
        bg.name = "Background colour";
        bg.type = SRC_COLOR;
        bg.backColor = 0xFF10243E;
        soon.sources.add(bg);
        Source soonText = new Source();
        soonText.name = "Starting soon text";
        soonText.type = SRC_TEXT;
        soonText.text = "Starting soon";
        soonText.x = 10; soonText.y = 38; soonText.w = 80;
        soonText.h = 16; soonText.fontSizePct = 10;
        soon.sources.add(soonText);
        Source count = new Source();
        count.name = "Countdown";
        count.type = SRC_COUNTDOWN;
        count.text = "Live in";
        count.countdownSec = 300;
        count.x = 25; count.y = 58; count.w = 50; count.h = 12;
        soon.sources.add(count);
        st.scenes.add(soon);

        Scene brb = new Scene();
        brb.name = "Be right back";
        Source bg2 = new Source();
        bg2.name = "Background colour";
        bg2.type = SRC_COLOR;
        bg2.backColor = 0xFF1E3A2A;
        brb.sources.add(bg2);
        Source brbText = new Source();
        brbText.name = "Break text";
        brbText.type = SRC_TEXT;
        brbText.text = "Be right back";
        brbText.x = 10; brbText.y = 42; brbText.w = 80;
        brbText.h = 16; brbText.fontSizePct = 10;
        brb.sources.add(brbText);
        st.scenes.add(brb);

        st.settings.activeSceneId = talk.id;
        st.settings.starterMigrationDone = true;
        return st;
    }

    private static boolean sameSource(Source a, Source b) {
        return a.name.equals(b.name) && a.type.equals(b.type)
            && a.uri.equals(b.uri) && a.text.equals(b.text)
            && a.visible == b.visible && a.locked == b.locked
            && a.x == b.x && a.y == b.y && a.w == b.w
            && a.h == b.h && a.cropLeft == b.cropLeft
            && a.cropTop == b.cropTop
            && a.cropRight == b.cropRight
            && a.cropBottom == b.cropBottom
            && a.opacity == b.opacity
            && a.rotation == b.rotation
            && a.flipHorizontal == b.flipHorizontal
            && a.volume == b.volume && a.muted == b.muted
            && a.loop == b.loop
            && a.trimStartSec == b.trimStartSec
            && a.trimEndSec == b.trimEndSec
            && a.textColor == b.textColor
            && a.backColor == b.backColor
            && a.fontSizePct == b.fontSizePct
            && a.countdownSec == b.countdownSec
            && a.tickerSpeed == b.tickerSpeed
            && a.playing == b.playing
            && a.guestId.equals(b.guestId)
            && a.backgroundAudio == b.backgroundAudio;
    }

    private static boolean isUntouchedOldStarter(Scene scene) {
        for (Scene ref : templateStandardState().scenes) {
            if (!scene.name.equals(ref.name)
                    || !scene.transition.equals(ref.transition)
                    || scene.transitionMs != ref.transitionMs
                    || !scene.audioBehaviour.equals(
                        ref.audioBehaviour)
                    || scene.sources.size()
                        != ref.sources.size()) {
                continue;
            }
            boolean same = true;
            for (int i = 0; i < ref.sources.size(); i++) {
                if (!sameSource(scene.sources.get(i),
                        ref.sources.get(i))) {
                    same = false;
                    break;
                }
            }
            if (same) return true;
        }
        return false;
    }

    /** One-time migration for existing installs: remove only
     *  the exact untouched old starter scenes. Any scene the
     *  member created or changed in any way (for example his
     *  own BCW logo and music scene) never matches and always
     *  survives. If nothing else remains, the new simple
     *  starter replaces them; if the removed scene was the
     *  current one, the first remaining scene becomes
     *  current. Returns true when anything changed. */
    static boolean migrateOldStarters(State st) {
        if (st.settings.starterMigrationDone) return false;
        st.settings.starterMigrationDone = true;
        String wasActive = st.settings.activeSceneId;
        java.util.List<Scene> kept = new ArrayList<Scene>();
        boolean removedAny = false;
        boolean removedActive = false;
        for (Scene scene : st.scenes) {
            if (isUntouchedOldStarter(scene)) {
                removedAny = true;
                if (scene.id.equals(wasActive)) {
                    removedActive = true;
                }
            } else {
                kept.add(scene);
            }
        }
        if (!removedAny) return true; // flag itself is new
        if (kept.isEmpty()) {
            State fresh = starterState();
            st.scenes.clear();
            st.scenes.addAll(fresh.scenes);
            st.settings.activeSceneId =
                fresh.settings.activeSceneId;
            return true;
        }
        st.scenes.clear();
        st.scenes.addAll(kept);
        boolean activeKept = false;
        for (Scene scene : kept) {
            if (scene.id.equals(wasActive)) activeKept = true;
        }
        if (removedActive || !activeKept) {
            st.settings.activeSceneId = kept.get(0).id;
        }
        return true;
    }

    // ------------------------------------------ encrypted storage
    private static final String KEY_ALIAS = "bcw_live_studio_v1";
    private static State cached;

    private static File stateFile(Context ctx) {
        File dir = new File(ctx.getFilesDir(), "live-studio");
        if (!dir.exists()) dir.mkdirs();
        return new File(dir, "state.enc");
    }

    private static SecretKey keystoreKey() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (ks.containsAlias(KEY_ALIAS)) {
            return (SecretKey) ks.getKey(KEY_ALIAS, null);
        }
        KeyGenerator gen = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        gen.init(new KeyGenParameterSpec.Builder(KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT
                    | KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build());
        return gen.generateKey();
    }

    public static synchronized State load(Context ctx) {
        if (cached != null) return cached;
        try {
            File f = stateFile(ctx);
            if (f.exists() && f.length() > 12) {
                byte[] all = readAll(f);
                byte[] iv = new byte[12];
                System.arraycopy(all, 0, iv, 0, 12);
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.DECRYPT_MODE, keystoreKey(),
                    new GCMParameterSpec(128, iv));
                byte[] plain = cipher.doFinal(all, 12, all.length - 12);
                cached = State.fromJson(new JSONObject(
                    new String(plain, StandardCharsets.UTF_8)));
                if (cached.scenes.isEmpty()) {
                    cached = starterState();
                    save(ctx, cached);
                } else if (migrateOldStarters(cached)) {
                    save(ctx, cached);
                }
                return cached;
            }
        } catch (Exception ignored) {
            // Unreadable state (key invalidated etc.): start fresh
            // rather than crash; the old file is replaced on save.
        }
        cached = starterState();
        save(ctx, cached);
        return cached;
    }

    public static synchronized void save(Context ctx, State state) {
        cached = state;
        try {
            byte[] plain = state.toJson().toString()
                .getBytes(StandardCharsets.UTF_8);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, keystoreKey());
            byte[] iv = cipher.getIV();
            byte[] ct = cipher.doFinal(plain);
            File tmp = new File(stateFile(ctx).getParentFile(),
                "state.enc.tmp");
            FileOutputStream out = new FileOutputStream(tmp);
            out.write(iv);
            out.write(ct);
            out.close();
            tmp.renameTo(stateFile(ctx));
        } catch (Exception ignored) {
            // Save failure must never crash a live stream; the
            // in-memory state keeps working for this session.
        }
    }

    private static byte[] readAll(File f) throws Exception {
        FileInputStream in = new FileInputStream(f);
        byte[] buf = new byte[(int) f.length()];
        int off = 0;
        while (off < buf.length) {
            int n = in.read(buf, off, buf.length - off);
            if (n < 0) break;
            off += n;
        }
        in.close();
        return buf;
    }

    // ------------------------- password backup export / import
    /** Returns base64 text safe to save as a .bcwls file. Stream
     *  keys are inside, so the password is required and the file
     *  is useless without it. */
    public static String exportBackup(State state, String password)
            throws Exception {
        byte[] salt = new byte[16];
        new SecureRandom().nextBytes(salt);
        SecretKey key = passwordKey(password, salt);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key);
        byte[] iv = cipher.getIV();
        byte[] ct = cipher.doFinal(state.toJson().toString()
            .getBytes(StandardCharsets.UTF_8));
        byte[] all = new byte[salt.length + iv.length + ct.length];
        System.arraycopy(salt, 0, all, 0, salt.length);
        System.arraycopy(iv, 0, all, salt.length, iv.length);
        System.arraycopy(ct, 0, all, salt.length + iv.length,
            ct.length);
        return "BCW-LIVE-STUDIO-BACKUP-1\n"
            + Base64.encodeToString(all, Base64.DEFAULT);
    }

    public static State importBackup(String text, String password)
            throws Exception {
        String body = text.replace("BCW-LIVE-STUDIO-BACKUP-1", "")
            .trim();
        byte[] all = Base64.decode(body, Base64.DEFAULT);
        byte[] salt = new byte[16];
        byte[] iv = new byte[12];
        System.arraycopy(all, 0, salt, 0, 16);
        System.arraycopy(all, 16, iv, 0, 12);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, passwordKey(password, salt),
            new GCMParameterSpec(128, iv));
        byte[] plain = cipher.doFinal(all, 28, all.length - 28);
        State imported = State.fromJson(new JSONObject(
            new String(plain, StandardCharsets.UTF_8)));
        // An imported backup is kept exactly as imported; the
        // untouched-starter removal is only for the scenes an
        // old install created by itself.
        imported.settings.starterMigrationDone = true;
        return imported;
    }

    private static SecretKey passwordKey(String password, byte[] salt)
            throws Exception {
        PBEKeySpec spec = new PBEKeySpec(password.toCharArray(),
            salt, 120000, 256);
        byte[] raw = SecretKeyFactory
            .getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(spec).getEncoded();
        return new SecretKeySpec(raw, "AES");
    }
}
