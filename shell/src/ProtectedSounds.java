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
 * The final poll sounds (create door+bell, vote, end shutter)
 * ship only inside assets/bcw_sounds.pack, AES-256-GCM sealed
 * per sound by shell/pack-poll-sounds.mjs. There is no plain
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

    private static final String ASSET = "bcw_sounds.pack";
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
        try {
            InputStream in = ctx.getAssets().open(ASSET);
            ByteArrayOutputStream all = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) all.write(buf, 0, n);
            in.close();
            byte[] pack = all.toByteArray();
            if (pack.length < 6
                    || !"BCWP1".equals(new String(pack, 0, 5,
                        StandardCharsets.UTF_8))) {
                cache = out;
                return out;
            }
            int count = pack[5] & 0xff;
            int pos = 6;
            SecretKeySpec key = new SecretKeySpec(key(), "AES");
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
            // A damaged pack means silence, never a crash and
            // never a substitute sound.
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
