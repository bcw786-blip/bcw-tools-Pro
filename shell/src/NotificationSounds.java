package __PACKAGE__;

import android.widget.Button;

/**
 * Notification sounds settings, shared by both apps (owner
 * request 2026-12-19): for each kind of notification the member
 * chooses BCW Signature Rise, BCW's one own sound for every
 * kind for now (the default), the phone's default
 * sound, or silent, and can preview the chosen sound. One swipe
 * per choice, the selected choice says "selected" in its label,
 * and every tap is announced in words - the same pattern as the
 * online/last-seen choices in My profile.
 *
 * This is an important screen, so the explanation is English and
 * Urdu together. The choice is this phone only and applies at
 * once: no profile approval, nothing to send or save. Reached
 * from My profile (public app) and from the dashboard
 * Notifications section (BCW Admin).
 */
public final class NotificationSounds {
    private NotificationSounds() {}

    /**
     * What the one BCW sound sounds like, English + Urdu. The
     * same Signature Rise plays for every kind for now, so the
     * description does not change per kind.
     */
    private static String soundShape(String category) {
        return "BCW Signature Rise: four warm rising notes, "
            + "the same BCW sound for every kind of "
            + "notification. "
            + "BCW Signature Rise: \u0686\u0627\u0631 \u0646\u0631\u0645 \u0627\u0648\u067e\u0631 \u062c\u0627\u062a\u06d2 \u06c1\u0648\u0626\u06d2 \u0633\u064f\u0631\u060c \u06c1\u0631 \u0642\u0633\u0645 \u06a9\u06cc notification \u06a9\u06d2 \u0644\u06cc\u06d2 \u06cc\u06c1\u06cc \u0627\u06cc\u06a9 \u0622\u0648\u0627\u0632\u06d4";
    }

    private static void paintChoices(Button[] btns, Button preview,
                                     String categoryLabel,
                                     String selected) {
        for (int i = 0; i < BcwNotifications.MODES.length
                && i < btns.length; i++) {
            if (btns[i] == null) continue;
            String mode = BcwNotifications.MODES[i];
            btns[i].setText(categoryLabel + ": "
                + BcwNotifications.modeLabel(mode)
                + (mode.equals(selected) ? ", selected" : ""));
        }
        if (preview != null) {
            preview.setText("Preview " + categoryLabel
                + " sound: "
                + BcwNotifications.modeLabel(selected));
        }
    }

    public static Ui.Screen screen(final MainActivity act) {
        final Ui.Screen screen =
            new Ui.Screen(act, "Notification sounds");
        screen.hint("BCW has its own notification sound, BCW "
            + "Signature Rise, so you can tell BCW messages "
            + "from other apps. It is the same sound for every "
            + "kind below. For each kind, choose BCW Signature "
            + "Rise, your phone's "
            + "default sound, or silent. Silent notifications "
            + "still appear, they just make no sound. Your "
            + "choice applies at once on this phone only. You "
            + "do not need to send or save anything, and it "
            + "does not change your profile. Tap Preview to "
            + "hear the sound you have chosen for that kind. "
            + "If you hear nothing, check your phone's "
            + "notification volume. "
            + "BCW \u06a9\u06cc \u0627\u067e\u0646\u06cc \u0646\u0648\u0679\u06cc\u0641\u06a9\u06cc\u0634\u0646 \u0622\u0648\u0627\u0632 BCW Signature Rise \u06c1\u06d2\u060c \u06c1\u0631 \u0642\u0633\u0645 \u06a9\u06d2 \u0644\u06cc\u06d2 \u06cc\u06c1\u06cc \u0627\u06cc\u06a9 \u0622\u0648\u0627\u0632\u060c \u062a\u0627\u06a9\u06c1 \u0622\u067e BCW \u06a9\u06d2 "
            + "\u067e\u06cc\u063a\u0627\u0645 \u062f\u0648\u0633\u0631\u06cc \u0627\u06cc\u067e\u0633 \u0633\u06d2 \u0627\u0644\u06af \u067e\u06c1\u0686\u0627\u0646 \u0633\u06a9\u06cc\u06ba\u06d4 \u0646\u06cc\u0686\u06d2 \u06c1\u0631 \u0642\u0633\u0645 "
            + "\u06a9\u06d2 \u0644\u06cc\u06d2 BCW Signature Rise\u060c \u0627\u067e\u0646\u06d2 \u0641\u0648\u0646 \u06a9\u06cc default \u0622\u0648\u0627\u0632\u060c \u06cc\u0627 "
            + "silent \u0645\u0646\u062a\u062e\u0628 \u06a9\u0631\u06cc\u06ba\u06d4 Silent \u0646\u0648\u0679\u06cc\u0641\u06a9\u06cc\u0634\u0646 \u067e\u06be\u0631 \u0628\u06be\u06cc "
            + "\u0622\u0626\u06d2 \u06af\u06cc\u060c \u0635\u0631\u0641 \u0622\u0648\u0627\u0632 \u0646\u06c1\u06cc\u06ba \u06c1\u0648\u06af\u06cc\u06d4 \u0622\u067e \u06a9\u0627 \u0627\u0646\u062a\u062e\u0627\u0628 \u0627\u0633\u06cc "
            + "\u0641\u0648\u0646 \u067e\u0631 \u0641\u0648\u0631\u0627\u064b \u0644\u0627\u06af\u0648 \u06c1\u0648 \u062c\u0627\u062a\u0627 \u06c1\u06d2\u06d4 \u06a9\u0686\u06be \u0628\u06be\u06cc\u062c\u0646\u06d2 \u06cc\u0627 save "
            + "\u06a9\u0631\u0646\u06d2 \u06a9\u06cc \u0636\u0631\u0648\u0631\u062a \u0646\u06c1\u06cc\u06ba\u060c \u0627\u0648\u0631 \u0627\u0633 \u0633\u06d2 \u0622\u067e \u06a9\u06cc profile "
            + "\u0646\u06c1\u06cc\u06ba \u0628\u062f\u0644\u062a\u06cc\u06d4 \u0645\u0646\u062a\u062e\u0628 \u0622\u0648\u0627\u0632 \u0633\u0646\u0646\u06d2 \u06a9\u06d2 \u0644\u06cc\u06d2 Preview \u067e\u0631 "
            + "\u0679\u06cc\u067e \u06a9\u0631\u06cc\u06ba\u06d4 \u0627\u06af\u0631 \u0622\u0648\u0627\u0632 \u0646\u06c1 \u0622\u0626\u06d2 \u062a\u0648 \u0641\u0648\u0646 \u06a9\u06cc notification "
            + "\u0622\u0648\u0627\u0632 \u0686\u06cc\u06a9 \u06a9\u0631\u06cc\u06ba\u06d4");
        for (String category : BcwNotifications.CATEGORIES) {
            final String kind = category;
            final String label = BcwNotifications.categoryLabel(
                kind, ApiClient.isAdmin());
            screen.subheading(label);
            screen.hint(soundShape(kind));
            final Button[] btns =
                new Button[BcwNotifications.MODES.length];
            final Button[] previewBtn = new Button[1];
            for (int i = 0; i < BcwNotifications.MODES.length;
                    i++) {
                final String mode = BcwNotifications.MODES[i];
                btns[i] = screen.button(label + ": "
                        + BcwNotifications.modeLabel(mode),
                    new Ui.Action() {
                        public void run() {
                            String chosen =
                                BcwNotifications.setMode(act, kind,
                                    mode);
                            paintChoices(btns, previewBtn[0],
                                label, chosen);
                            screen.announce(label + ": "
                                + BcwNotifications.modeLabel(
                                    chosen)
                                + ", selected. This applies at "
                                + "once on this phone."
                                + (BcwNotifications.MODE_SILENT
                                        .equals(chosen)
                                    ? " Notifications will still "
                                        + "appear, with no sound."
                                    : ""));
                        }
                    });
            }
            previewBtn[0] = screen.button("Preview " + label
                    + " sound", new Ui.Action() {
                public void run() {
                    String chosen =
                        BcwNotifications.mode(act, kind);
                    if (BcwNotifications.MODE_SILENT
                            .equals(chosen)) {
                        screen.announce(label
                            + ": silent, no sound to preview. "
                            + "The notification will still "
                            + "appear, with no sound.");
                        return;
                    }
                    boolean played =
                        BcwNotifications.preview(act, kind);
                    screen.announce(played
                        ? "Playing preview: " + label + ", "
                            + BcwNotifications.modeLabel(chosen)
                            + "."
                        : "Preview could not play. Check your "
                            + "phone's notification volume, then "
                            + "tap Preview again.");
                }
            });
            paintChoices(btns, previewBtn[0], label,
                BcwNotifications.mode(act, kind));
        }
        screen.placeStatus();
        screen.button("Back", new Ui.Action() {
            public void run() { act.navBack(); }
        });
        screen.onHide = new Runnable() {
            public void run() { BcwNotifications.stopPreview(); }
        };
        return screen;
    }
}
