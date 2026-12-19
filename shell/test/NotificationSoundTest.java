package __PACKAGE__;

import java.util.HashSet;
import java.util.Set;

/**
 * BCW notification-sound regression test: default choice,
 * versioned channel ids (Android channel sounds are fixed at
 * creation, so BCW / silent must not reuse the pre-existing
 * phone-sound ids), category mapping (admin messages and admin
 * alerts share one choice), and the one BCW Signature Rise
 * sound file shared by every kind.
 *
 * No test framework in this shell: plain main, exit 1 on
 * failure. Compile like build-apk.py does (substitute
 * __PACKAGE__, javac against android.jar + vendor jars), then
 * run this class on the JVM; it only calls pure static helpers.
 */
public final class NotificationSoundTest {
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

    public static void main(String[] args) {
        // BCW Signature Rise is the default if unknown / empty.
        check("default mode empty",
            BcwNotifications.normalizeMode(""), "bcw");
        check("default mode null",
            BcwNotifications.normalizeMode(null), "bcw");
        check("default mode unknown",
            BcwNotifications.normalizeMode("tiktok"), "bcw");
        check("phone mode",
            BcwNotifications.normalizeMode(" Phone "), "phone");
        check("silent mode",
            BcwNotifications.normalizeMode("silent"), "silent");

        // Phone default keeps the pre-existing channel ids, so
        // Settings choices made before this feature survive.
        check("phone keeps public id",
            BcwNotifications.channelIdFor(
                BcwNotifications.CHANNEL_PUBLIC_CHAT, "phone"),
            "bcw_public_chat");
        check("phone keeps admin alerts id",
            BcwNotifications.channelIdFor(
                BcwNotifications.CHANNEL_ADMIN_ALERTS, "phone"),
            "bcw_admin_alerts");
        check("phone keeps updates id",
            BcwNotifications.channelIdFor(
                BcwNotifications.CHANNEL_UPDATES, "phone"),
            "bcw_updates");

        // BCW and silent get their own versioned ids, all
        // distinct from each other and from the phone ids.
        Set<String> ids = new HashSet<String>();
        String[] logical = {
            BcwNotifications.CHANNEL_PUBLIC_CHAT,
            BcwNotifications.CHANNEL_ADMIN_MESSAGES,
            BcwNotifications.CHANNEL_ADMIN_ALERTS,
            BcwNotifications.CHANNEL_UPDATES,
            BcwNotifications.CHANNEL_GENERAL,
        };
        for (String channel : logical) {
            for (String mode : BcwNotifications.MODES) {
                ids.add(BcwNotifications.channelIdFor(channel,
                    mode));
            }
        }
        check("15 distinct channel ids",
            Integer.valueOf(ids.size()), Integer.valueOf(15));
        check("bcw public id versioned",
            BcwNotifications.channelIdFor(
                BcwNotifications.CHANNEL_PUBLIC_CHAT, "bcw"),
            "bcw_public_chat_bcw1");
        check("silent update id versioned",
            BcwNotifications.channelIdFor(
                BcwNotifications.CHANNEL_UPDATES, "silent"),
            "bcw_updates_silent1");

        // Admin messages + alerts share one kind; the rest map
        // to their own kinds.
        check("public category",
            BcwNotifications.categoryOf(
                BcwNotifications.CHANNEL_PUBLIC_CHAT), "public");
        check("admin messages category",
            BcwNotifications.categoryOf(
                BcwNotifications.CHANNEL_ADMIN_MESSAGES), "admin");
        check("admin alerts category",
            BcwNotifications.categoryOf(
                BcwNotifications.CHANNEL_ADMIN_ALERTS), "admin");
        check("updates category",
            BcwNotifications.categoryOf(
                BcwNotifications.CHANNEL_UPDATES), "update");
        check("general category",
            BcwNotifications.categoryOf(
                BcwNotifications.CHANNEL_GENERAL), "general");

        // One BCW sound for every kind: Signature Rise.
        Set<String> sounds = new HashSet<String>();
        for (String category : BcwNotifications.CATEGORIES) {
            sounds.add(BcwNotifications.soundRawName(category));
        }
        check("1 sound file for all kinds",
            Integer.valueOf(sounds.size()), Integer.valueOf(1));
        check("public sound file",
            BcwNotifications.soundRawName("public"),
            "bcw_sound_signature_rise");
        check("admin sound file",
            BcwNotifications.soundRawName("admin"),
            "bcw_sound_signature_rise");
        check("update sound file",
            BcwNotifications.soundRawName("update"),
            "bcw_sound_signature_rise");
        check("general sound file",
            BcwNotifications.soundRawName("general"),
            "bcw_sound_signature_rise");

        // Labels the settings screen speaks.
        check("bcw label", BcwNotifications.modeLabel("bcw"),
            "BCW Signature Rise");
        check("phone label", BcwNotifications.modeLabel("phone"),
            "Phone default sound");
        check("silent label",
            BcwNotifications.modeLabel("silent"),
            "Silent, no sound");
        check("admin label public app",
            BcwNotifications.categoryLabel("admin", false),
            "Admin team messages");
        check("admin label admin app",
            BcwNotifications.categoryLabel("admin", true),
            "Admin messages and alerts");

        if (failures > 0) {
            System.out.println(failures + " FAILURES");
            System.exit(1);
        }
        System.out.println("ALL OK");
    }
}
