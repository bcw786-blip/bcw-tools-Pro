package __PACKAGE__;

import android.net.Uri;

import java.io.File;

/**
 * Bridges between MediaEditors' entry hooks and the real
 * recording/camera, picture and online-library screens.
 * Kept in one small file so the editor never needs to know
 * those screens' internal names.
 */
final class JumboCapture {
    private JumboCapture() {}

    public static Ui.Screen screen(MainActivity act, String mode) {
        if ("audio-record".equals(mode)) {
            return MediaCapture.audioRecordingScreen(act);
        }
        if ("video-record".equals(mode)) {
            return MediaCapture.videoRecordingScreen(act);
        }
        if ("camera-photo".equals(mode)) {
            return MediaCapture.selfiePhotoScreen(act);
        }
        return MediaCapture.audioRecordingScreen(act);
    }
}

final class JumboPicture {
    private JumboPicture() {}

    public static Ui.Screen screen(MainActivity act, String mode) {
        return PictureEditor.pictureEditorScreen(act);
    }
}

final class JumboLibrary {
    private JumboLibrary() {}

    public static Ui.Screen screen(MainActivity act, String mode) {
        return OnlineSoundLibrary.onlineSoundLibraryScreen(act);
    }

    /** Picker for a music/effect track inside the editor:
     *  downloaded private-library items only, so placement
     *  never depends on the network. */
    public static void pick(final MainActivity act,
            final MediaEditors.JumboPickCallback callback) {
        act.navShow(new Ui.Factory() {
            public Ui.Screen create() {
                return OnlineSoundLibrary.downloadedSoundsScreen(act,
                    new OnlineSoundLibrary.PickCallback() {
                        public void onPicked(
                                OnlineSoundLibrary.LibraryItem item) {
                            File f = item == null ? null
                                : item.localFile;
                            if (f == null || !f.isFile()) return;
                            callback.run(Uri.fromFile(f),
                                item.title, item.creditText());
                        }
                    });
            }
        });
    }
}
