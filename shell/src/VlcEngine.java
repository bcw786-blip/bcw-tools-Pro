package __PACKAGE__;

import android.content.Context;
import android.net.Uri;
import android.view.SurfaceView;
import java.util.ArrayList;

/** BCW Player second engine: libVLC 3.6.4 (VideoLAN, LGPL),
 *  pinned + SHA-256 verified in build-apk.py from Maven
 *  Central. Plays the containers/codecs the first engine
 *  (Media3 + phone decoders) cannot: AVI, WMV/ASF, RM,
 *  VOB, DivX, WMA, AC3/DTS audio and more, decoding in
 *  software on the phone, fully offline. Used first for
 *  those file types and as automatic fallback when the
 *  first engine reports an error. */
final class VlcEngine {
    interface Listener {
        void onReady(long durationMs);
        void onEnded();
        void onError();
    }

    private org.videolan.libvlc.LibVLC lib;
    private org.videolan.libvlc.MediaPlayer player;
    private org.videolan.libvlc.Media media;
    private boolean ready;
    private boolean released;

    VlcEngine(Context ctx, Uri uri, final Listener listener) {
        ArrayList<String> options = new ArrayList<String>();
        options.add("--no-lua");
        options.add("--no-video-title-show");
        options.add("--audio-time-stretch");
        options.add("--quiet");
        lib = new org.videolan.libvlc.LibVLC(ctx, options);
        player = new org.videolan.libvlc.MediaPlayer(lib);
        player.setEventListener(
            new org.videolan.libvlc.MediaPlayer.EventListener() {
                public void onEvent(
                        org.videolan.libvlc.MediaPlayer.Event e) {
                    if (released) return;
                    int type = e.type;
                    if (type == org.videolan.libvlc.MediaPlayer
                            .Event.Playing
                            || type == org.videolan.libvlc
                                .MediaPlayer.Event.LengthChanged) {
                        long dur = player.getLength();
                        if (!ready && dur > 0) {
                            ready = true;
                            listener.onReady(dur);
                        } else if (!ready
                                && type == org.videolan.libvlc
                                    .MediaPlayer.Event.Playing) {
                            ready = true;
                            listener.onReady(Math.max(0, dur));
                        }
                    } else if (type == org.videolan.libvlc
                            .MediaPlayer.Event.EndReached) {
                        listener.onEnded();
                    } else if (type == org.videolan.libvlc
                            .MediaPlayer.Event.EncounteredError) {
                        listener.onError();
                    }
                }
            });
        media = new org.videolan.libvlc.Media(lib, uri);
        media.setHWDecoderEnabled(true, false);
        player.setMedia(media);
    }

    void attach(SurfaceView view) {
        if (view == null || player == null) return;
        try {
            org.videolan.libvlc.interfaces.IVLCVout vout =
                player.getVLCVout();
            if (!vout.areViewsAttached()) {
                vout.setVideoView(view);
                vout.attachViews();
            }
        } catch (Exception ignored) {}
    }

    void detach() {
        if (player == null) return;
        try {
            org.videolan.libvlc.interfaces.IVLCVout vout =
                player.getVLCVout();
            if (vout.areViewsAttached()) vout.detachViews();
        } catch (Exception ignored) {}
    }

    void play() { if (player != null) player.play(); }
    void pause() { if (player != null) player.pause(); }
    boolean isPlaying() {
        return player != null && player.isPlaying();
    }
    long positionMs() {
        return player == null ? 0
            : Math.max(0, player.getTime());
    }
    long durationMs() {
        return player == null ? 0
            : Math.max(0, player.getLength());
    }
    void seekTo(long ms) {
        if (player != null) player.setTime(ms);
    }
    void setRate(float rate) {
        if (player != null) player.setRate(rate);
    }
    void setVolumePercent(int percent) {
        if (player != null) player.setVolume(percent);
    }
    int volumePercent() {
        return player == null ? 100 : player.getVolume();
    }
    void setAudioDelay(long ms) {
        if (player != null) player.setAudioDelay(ms);
    }
    long audioDelay() {
        return player == null ? 0 : player.getAudioDelay();
    }
    void setSpuDelay(long ms) {
        if (player != null) player.setSpuDelay(ms);
    }
    long spuDelay() {
        return player == null ? 0 : player.getSpuDelay();
    }
    org.videolan.libvlc.MediaPlayer.TrackDescription[]
            audioTracks() {
        return player == null ? null : player.getAudioTracks();
    }
    org.videolan.libvlc.MediaPlayer.TrackDescription[]
            spuTracks() {
        return player == null ? null : player.getSpuTracks();
    }
    int audioTrack() {
        return player == null ? -1 : player.getAudioTrack();
    }
    int spuTrack() {
        return player == null ? -1 : player.getSpuTrack();
    }
    void setAudioTrack(int id) {
        if (player != null) player.setAudioTrack(id);
    }
    void setSpuTrack(int id) {
        if (player != null) player.setSpuTrack(id);
    }
    int chapterCount() {
        if (player == null) return 0;
        try {
            org.videolan.libvlc.MediaPlayer.Chapter[] ch =
                player.getChapters(-1);
            return ch == null ? 0 : ch.length;
        } catch (Exception e) { return 0; }
    }
    void setChapter(int index) {
        if (player != null) player.setChapter(index);
    }
    void setAspectRatio(String ratio) {
        if (player != null) player.setAspectRatio(ratio);
    }
    boolean setEqualizerPreset(int preset) {
        if (player == null) return false;
        try {
            if (preset < 0) return player.setEqualizer(null);
            return player.setEqualizer(
                org.videolan.libvlc.MediaPlayer.Equalizer
                    .createFromPreset(preset));
        } catch (Exception e) { return false; }
    }
    static int equalizerPresetCount() {
        try {
            return org.videolan.libvlc.MediaPlayer.Equalizer
                .getPresetCount();
        } catch (Exception e) { return 0; }
    }
    static String equalizerPresetName(int preset) {
        try {
            return org.videolan.libvlc.MediaPlayer.Equalizer
                .getPresetName(preset);
        } catch (Exception e) { return "Preset " + preset; }
    }
    boolean addSubtitle(Uri uri) {
        if (player == null) return false;
        try {
            // Slave type 0 = subtitle in libVLC.
            return player.addSlave(0, uri, true);
        } catch (Exception e) { return false; }
    }

    void release() {
        released = true;
        detach();
        try { if (player != null) player.stop(); }
        catch (Exception ignored) {}
        try { if (media != null) media.release(); }
        catch (Exception ignored) {}
        try { if (player != null) player.release(); }
        catch (Exception ignored) {}
        try { if (lib != null) lib.release(); }
        catch (Exception ignored) {}
        player = null; media = null; lib = null;
    }
}
