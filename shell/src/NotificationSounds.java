package __PACKAGE__;

/**
 * Notification sound screen, shared by both apps. Owner
 * decision 2026-12-23: BCW has its own fixed notification
 * tune (bell), default for every kind, not changeable by
 * users in the app. This screen only explains it (English +
 * Urdu, important screen) and previews it.
 */
public final class NotificationSounds {
    private NotificationSounds() {}

    public static Ui.Screen screen(final MainActivity act) {
        final Ui.Screen screen =
            new Ui.Screen(act, "Notification sounds");
        screen.hint("BCW has its own notification tune, a "
            + "clear bell sound, the same for every kind of "
            + "notification, so you can tell BCW messages "
            + "from other apps. This tune is fixed in the "
            + "app and cannot be changed. Tap Preview to "
            + "hear it. If you hear nothing, check your "
            + "phone's notification volume. "
            + "BCW \u06a9\u06cc \u0627\u067e\u0646\u06cc \u0646\u0648\u0679\u06cc\u0641\u06a9\u06cc\u0634\u0646 \u062f\u06be\u0646 \u06c1\u06d2\u060c \u06af\u06be\u0646\u0679\u06cc \u062c\u06cc\u0633\u06cc \u0635\u0627\u0641 \u0622\u0648\u0627\u0632\u060c "
            + "\u06c1\u0631 \u0642\u0633\u0645 \u06a9\u06cc \u0646\u0648\u0679\u06cc\u0641\u06a9\u06cc\u0634\u0646 \u06a9\u06d2 \u0644\u06cc\u06d2 \u06cc\u06c1\u06cc \u062f\u06be\u0646\u060c \u062a\u0627\u06a9\u06c1 \u0622\u067e BCW \u06a9\u06d2 "
            + "\u067e\u06cc\u063a\u0627\u0645 \u062f\u0648\u0633\u0631\u06cc \u0627\u06cc\u067e\u0633 \u0633\u06d2 \u0627\u0644\u06af \u067e\u06c1\u0686\u0627\u0646 \u0633\u06a9\u06cc\u06ba\u06d4 \u06cc\u06c1 \u062f\u06be\u0646 \u0627\u06cc\u067e \u0645\u06cc\u06ba "
            + "\u0645\u0642\u0631\u0631 \u06c1\u06d2 \u0627\u0648\u0631 \u0628\u062f\u0644\u06cc \u0646\u06c1\u06cc\u06ba \u062c\u0627 \u0633\u06a9\u062a\u06cc\u06d4 \u0633\u0646\u0646\u06d2 \u06a9\u06d2 \u0644\u06cc\u06d2 Preview \u067e\u0631 "
            + "\u0679\u06cc\u067e \u06a9\u0631\u06cc\u06ba\u06d4 \u0627\u06af\u0631 \u0622\u0648\u0627\u0632 \u0646\u06c1 \u0622\u0626\u06d2 \u062a\u0648 \u0641\u0648\u0646 \u06a9\u06cc notification "
            + "\u0622\u0648\u0627\u0632 \u0686\u06cc\u06a9 \u06a9\u0631\u06cc\u06ba\u06d4");
        screen.button("Preview BCW notification tune",
            new Ui.Action() {
                public void run() {
                    boolean played = BcwNotifications.preview(
                        act, BcwNotifications.CATEGORY_GENERAL);
                    screen.announce(played
                        ? "Playing preview: BCW notification "
                            + "tune."
                        : "Preview could not play. Check your "
                            + "phone's notification volume, then "
                            + "tap Preview again.");
                }
            });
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
