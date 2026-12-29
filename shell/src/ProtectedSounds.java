package __PACKAGE__;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.MediaDataSource;
import android.media.MediaPlayer;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * BCW's protected sounds (owner security order 2026-12-21).
 *
 * The final poll sounds (create door+bell, vote, end shutter),
 * the final dialpad tones (owner approved 2026-12-24, fixed
 * always, no Off setting) and the final Hold-to-talk sounds
 * (owner approved 2026-12-26, permanent, never to change)
 * ship only inside the encrypted packs in assets, AES-256-GCM
 * sealed per sound by shell/pack-poll-sounds.mjs,
 * shell/pack-dialpad-tones.mjs and shell/pack-hold-sounds.mjs. There is no plain
 * audio file in the APK, nothing is downloaded, and playback
 * works fully offline: the sound is opened in memory only,
 * its SHA-256 is checked against the value below, and it is
 * handed to MediaPlayer from memory. No plain copy is ever
 * written to storage, so clearing app data or reinstalling
 * changes nothing - the pack is part of the app itself.
 *
 * Honest limit: the app must be able to play these sounds, so
 * a determined expert with the APK can still recover them
 * (or simply record them). This stops casual extraction from
 * the APK and makes any tampering fail the integrity check,
 * in which case the sound simply does not play.
 */
public final class ProtectedSounds {
    private ProtectedSounds() {}

    private static final String[] ASSETS = {
        "bcw_sounds.pack", "bcw_dialpad.pack", "bcw_hold.pack",
        "bcw_voice_autoplay.pack"};
    private static final int MASK = 0x5a;
    // Key material, split and XOR-masked (same parts as the
    // pack script). SHA-256 of the joined parts is the key.
    private static final int[][] PARTS = {
        {56, 57, 45, 119, 42, 53, 54, 54},
        {119, 41, 53, 47, 52, 62, 41, 119},
        {42, 40, 53, 46, 63, 57, 46, 63, 62},
        {119, 42, 59, 57, 49, 119, 44, 107},
    };
    // SHA-256 of each final sound, split in two halves.
    private static final String[][] HASHES = {
        {"bcw_poll_create",
            "a67871f0cb73c6b0793ba6d7cde636f5",
            "4e339cc8ad6ad87fc93f85d73f8df46a"},
        {"bcw_poll_vote",
            "645adea39d1b2889dfd5196db40a9b74",
            "fe51b7c3efea02894386aee3ab4d9290"},
        {"bcw_poll_end",
            "813919b45bf090ae258766556fe064ac",
            "9ac84d416a9b27c49bd2bfd65faa2b4b"},
        {"bcw_dialpad_1",
            "100d56b2e2c1e3889f15ed162e7009c3",
            "716b6d4351d2024dc7e073317b9308cf"},
        {"bcw_dialpad_2",
            "08932e7f3cdebb59dd1f05cc1a02735a",
            "015d71fcb27c1eed7454a6fb3af0d39f"},
        {"bcw_dialpad_3",
            "1c1c14cc46d878c8e8dfee9fc09ff366",
            "701ad71d3612edd5887794b3cfb2e33a"},
        {"bcw_dialpad_4",
            "feaa030395e8cd25755efd42eb99028c",
            "3ec02fec4984a012395afa9ee77438a1"},
        {"bcw_dialpad_5",
            "f6c7b6b7567070b9a7aec90e56f906bc",
            "a8a58b2f69c1d2992dc8e3a74cb663a0"},
        {"bcw_dialpad_6",
            "16e8044baffa3d28970fe53d74cccc81",
            "358e223713dcacac838ac46ed081ac16"},
        {"bcw_dialpad_7",
            "849031cea09cda289687116e028aac48",
            "54efe52e61f6369d55adf30346b112aa"},
        {"bcw_dialpad_8",
            "9e43873377f51d1b9c6c00ffd432b419",
            "86bb6100b929bb96f249c6e0f0d903e8"},
        {"bcw_dialpad_9",
            "e5f753ebc65d6722044a16c71c15b305",
            "c5d77f2fdd18ca7ad5825d6d2786d767"},
        {"bcw_dialpad_star",
            "d52e0c4f3f1a2a6b9d1d1b7616d18193",
            "75e256bdbab38beb2bb98b75c3f547f7"},
        {"bcw_dialpad_0",
            "44f61502bb3703c0777ccc9a12781a3c",
            "cba45cd8371106091ae3924cc36105e0"},
        {"bcw_dialpad_hash",
            "897b42b118ce721edf6b7905c7cfcc1f",
            "aee4864c506dde688e7598d081078939"},
        {"bcw_hold_mic_open",
            "b88b3f5ddfef9c74fba636b0055b560c",
            "c75278eebc7d6efa4fa86604b16bf5f3"},
        {"bcw_hold_mic_close",
            "d72d5da7d7ebab18ce86f6411e57d23e",
            "b91c385344ce4d244c535e19d470a3ae"},
        // Owner approved 2026-12-29 evening, permanent:
        // between consecutive voice messages, and autoplay
        // ending (text/file interrupt or no next voice).
        {"bcw_voice_next",
            "e50af396212973695e67cd70725d8e40",
            "73844d044f8ede6fd2dc74e6d62fbe7d"},
        {"bcw_voice_autoplay_end",
            "01925e3e61563b2481ce0942517e8806",
            "eeba2aace21db5c522b8fa66eac641f7"},
    };

    private static MediaPlayer player;
    private static Map<String, byte[]> cache;

    private static byte[] key() throws Exception {
        StringBuilder joined = new StringBuilder();
        for (int[] part : PARTS) {
            for (int c : part) joined.append((char) (c ^ MASK));
        }
        return MessageDigest.getInstance("SHA-256").digest(
            joined.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static String expectedHash(String name) {
        for (String[] row : HASHES) {
            if (row[0].equals(name)) return row[1] + row[2];
        }
        return "";
    }

    private static String hex(byte[] bytes) {
        StringBuilder out = new StringBuilder();
        for (byte b : bytes) out.append(String.format("%02x", b));
        return out.toString();
    }

    /** Open and verify every sound in the pack, once. */
    private static synchronized Map<String, byte[]> load(
            Context ctx) {
        if (cache != null) return cache;
        Map<String, byte[]> out = new HashMap<String, byte[]>();
        SecretKeySpec key;
        try {
            key = new SecretKeySpec(key(), "AES");
        } catch (Exception e) {
            cache = out;
            return out;
        }
        for (String asset : ASSETS) {
        try {
            InputStream in = ctx.getAssets().open(asset);
            ByteArrayOutputStream all = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) all.write(buf, 0, n);
            in.close();
            byte[] pack = all.toByteArray();
            if (pack.length < 6
                    || !"BCWP1".equals(new String(pack, 0, 5,
                        StandardCharsets.UTF_8))) {
                continue;
            }
            int count = pack[5] & 0xff;
            int pos = 6;
            for (int i = 0; i < count; i++) {
                int nameLen = pack[pos++] & 0xff;
                String name = new String(pack, pos, nameLen,
                    StandardCharsets.UTF_8);
                pos += nameLen;
                byte[] iv = Arrays.copyOfRange(pack, pos, pos + 12);
                pos += 12;
                int len = ((pack[pos] & 0xff) << 24)
                    | ((pack[pos + 1] & 0xff) << 16)
                    | ((pack[pos + 2] & 0xff) << 8)
                    | (pack[pos + 3] & 0xff);
                pos += 4;
                byte[] sealed = Arrays.copyOfRange(
                    pack, pos, pos + len);
                pos += len;
                Cipher cipher =
                    Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.DECRYPT_MODE, key,
                    new GCMParameterSpec(128, iv));
                cipher.updateAAD(
                    name.getBytes(StandardCharsets.UTF_8));
                byte[] plain = cipher.doFinal(sealed);
                // Integrity: only the exact final sound plays.
                String digest = hex(MessageDigest
                    .getInstance("SHA-256").digest(plain));
                if (digest.equals(expectedHash(name))) {
                    out.put(name, plain);
                }
            }
        } catch (Exception ignored) {
            // A damaged pack means silence for its sounds, never
            // a crash and never a substitute sound.
        }
        }
        cache = out;
        return out;
    }

    /** True when this sound is present and verified. */
    public static boolean available(Context ctx, String name) {
        return ctx != null && load(ctx).containsKey(name);
    }

    /**
     * Play one protected sound at notification volume, from
     * memory. False when missing or integrity failed.
     */
    public static synchronized boolean play(Context ctx,
            String name) {
        if (ctx == null) return false;
        final byte[] data = load(ctx).get(name);
        if (data == null) return false;
        try {
            if (player != null) {
                player.release();
                player = null;
            }
            MediaPlayer mp = new MediaPlayer();
            mp.setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                .setContentType(
                    AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build());
            mp.setDataSource(new MediaDataSource() {
                public int readAt(long position, byte[] buffer,
                        int offset, int size) {
                    if (position >= data.length) return -1;
                    int count = (int) Math.min(size,
                        data.length - position);
                    System.arraycopy(data, (int) position,
                        buffer, offset, count);
                    return count;
                }
                public long getSize() { return data.length; }
                public void close() {}
            });
            mp.setOnCompletionListener(
                new MediaPlayer.OnCompletionListener() {
                    public void onCompletion(MediaPlayer done) {
                        synchronized (ProtectedSounds.class) {
                            if (player == done) player = null;
                        }
                        done.release();
                    }
                });
            mp.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                public boolean onError(MediaPlayer bad,
                        int what, int extra) {
                    synchronized (ProtectedSounds.class) {
                        if (player == bad) player = null;
                    }
                    bad.release();
                    return true;
                }
            });
            mp.prepare();
            player = mp;
            mp.start();
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
