package __PACKAGE__;

import android.content.ContentValues;
import android.content.Intent;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.Charset;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/**
 * BCW Archive tools: ZIP create / extract, fully offline, no
 * libraries. java.util.zip has no encryption, so the traditional
 * ZIP password protection (ZipCrypto, the format every ZIP app
 * can open) is implemented here from the published algorithm:
 * three keys seeded from the password, a 12-byte encryption
 * header whose last byte is the high byte of the file CRC, and
 * the compressed bytes XORed with the key stream. Passwords are
 * taken as UTF-8 and the UTF-8 name flag is set, matching 7-Zip
 * and modern WinRAR. Honest limit, also said on screen: this is
 * the old ZIP password, it keeps ordinary people out; it is not
 * strong against an expert with time. AES-encrypted ZIP entries
 * (method 99, WinRAR/7-Zip "AES-256" option) cannot be opened
 * here and say so plainly instead of failing silently.
 *
 * Archive abilities live INSIDE File Manager only (owner
 * 2026-12-22), no separate archive tool. RAR, 7z, tar and
 * compressed tar extract through free libraries pinned in
 * shell/vendor/archive (Commons Compress, XZ, junrar).
 * ZIP (plain or password) is
 * complete: folders, ZIP64 sizes, data-descriptor archives made
 * by other apps, wrong-password detection, and zip-slip paths
 * (entries trying to write outside the extract folder) refused.
 *
 * The engine section below uses only java.* so it can be tested
 * on a desktop JVM; the screens after it are the Android part.
 * Entry points for the parent / File Manager:
 *   ArchiveTools.openZipScreen(act, sources, suggestedName)
 *   ArchiveTools.openUnzipScreen(act, file, displayName)
 *   ArchiveTools.openUnzipScreen(act, uri, displayName)
 */
public final class ArchiveTools {
    private ArchiveTools() {}

    // ================= engine (java.* only) =================

    public static class ArchiveException extends Exception {
        public ArchiveException(String message) { super(message); }
    }
    /** Password missing or wrong (check byte / CRC mismatch). */
    public static final class WrongPasswordException
            extends ArchiveException {
        public WrongPasswordException(String message) { super(message); }
    }
    /** A real archive this app honestly cannot open (RAR, 7z, AES). */
    public static final class UnsupportedArchiveException
            extends ArchiveException {
        public UnsupportedArchiveException(String message) {
            super(message);
        }
    }

    public interface Progress {
        void onProgress(int percent, String entryName);
    }

    public static final class EntryInfo {
        public String name = "";
        public long size = 0;            // uncompressed bytes
        public long compressedSize = 0;  // stored bytes (incl. header)
        public int method = 0;           // 0 stored, 8 deflate, 99 AES
        public boolean encrypted = false;
        public boolean directory = false;
        public long modified = 0;
        long crc = 0;
        long localOffset = 0;
        int flags = 0;
    }

    public static String extensionOf(String name) {
        if (name == null) return "";
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) return "";
        return name.substring(dot + 1).toLowerCase(Locale.ENGLISH);
    }

    public static boolean isZipName(String name) {
        return "zip".equals(extensionOf(name));
    }

    /** Archive names File Manager offers Zip/Unzip actions for. */
    public static boolean isArchiveName(String name) {
        String ext = extensionOf(name);
        return ext.equals("zip") || ext.equals("rar")
            || ext.equals("7z") || ext.equals("tar")
            || ext.equals("gz") || ext.equals("tgz")
            || ext.equals("bz2") || ext.equals("xz");
    }

    public static boolean isRarOr7zName(String name) {
        String ext = extensionOf(name);
        return ext.equals("rar") || ext.equals("7z");
    }

    /** Plain spoken message for a format that truly cannot
     *  be opened (damaged, or a newer RAR5/password variant
     *  the free reader refuses). */
    public static String unsupportedMessage(String name) {
        return name + " could not be opened. It may be damaged, "
            + "or made with a newer archive method BCW cannot "
            + "read yet. Please ask the sender for a ZIP file.";
    }

    public static boolean isZipFamilyName(String name) {
        String ext = extensionOf(name);
        return ext.equals("zip") || ext.equals("jar")
            || ext.equals("apk") || ext.equals("xapk")
            || ext.equals("apks") || ext.equals("apkm")
            || ext.equals("aab") || ext.equals("epub");
    }

    // ---------- ZipCrypto ----------
    private static final int[] CRC_TABLE = buildCrcTable();
    private static int[] buildCrcTable() {
        int[] table = new int[256];
        for (int i = 0; i < 256; i++) {
            int c = i;
            for (int k = 0; k < 8; k++) {
                c = (c & 1) != 0 ? 0xEDB88320 ^ (c >>> 1) : c >>> 1;
            }
            table[i] = c;
        }
        return table;
    }
    private static int crc32Update(int crc, int b) {
        return CRC_TABLE[(crc ^ b) & 0xff] ^ (crc >>> 8);
    }

    /** Traditional ZIP cipher state; keys evolve with plaintext. */
    private static final class ZipCrypto {
        private int key0 = 0x12345678;
        private int key1 = 0x23456789;
        private int key2 = 0x34567890;
        ZipCrypto(char[] password) {
            byte[] bytes = utf8(password);
            for (byte b : bytes) updateKeys(b & 0xff);
        }
        private void updateKeys(int plainByte) {
            key0 = crc32Update(key0, plainByte);
            key1 = (key1 + (key0 & 0xff)) * 134775813 + 1;
            key2 = crc32Update(key2, (key1 >>> 24) & 0xff);
        }
        private int magicByte() {
            int temp = key2 | 2;
            return ((temp * (temp ^ 1)) >>> 8) & 0xff;
        }
        /** Encrypt in place; keys follow the plaintext. */
        void encrypt(byte[] buf, int off, int len) {
            for (int i = off; i < off + len; i++) {
                int plain = buf[i] & 0xff;
                buf[i] = (byte) (plain ^ magicByte());
                updateKeys(plain);
            }
        }
        /** Decrypt in place; keys follow the recovered plaintext. */
        void decrypt(byte[] buf, int off, int len) {
            for (int i = off; i < off + len; i++) {
                int plain = (buf[i] & 0xff) ^ magicByte();
                buf[i] = (byte) plain;
                updateKeys(plain);
            }
        }
    }

    private static byte[] utf8(char[] chars) {
        if (chars == null) return new byte[0];
        try {
            return new String(chars).getBytes("UTF-8");
        } catch (Exception e) {
            return new byte[0];
        }
    }
    private static byte[] utf8(String s) {
        try {
            return s.getBytes("UTF-8");
        } catch (Exception e) {
            return new byte[0];
        }
    }

    // ---------- little-endian helpers ----------
    private static void put16(byte[] b, int off, int v) {
        b[off] = (byte) v; b[off + 1] = (byte) (v >>> 8);
    }
    private static void put32(byte[] b, int off, long v) {
        b[off] = (byte) v; b[off + 1] = (byte) (v >>> 8);
        b[off + 2] = (byte) (v >>> 16); b[off + 3] = (byte) (v >>> 24);
    }
    private static void put64(byte[] b, int off, long v) {
        put32(b, off, v); put32(b, off + 4, v >>> 32);
    }
    private static int get16(byte[] b, int off) {
        return (b[off] & 0xff) | ((b[off + 1] & 0xff) << 8);
    }
    private static long get32(byte[] b, int off) {
        return (b[off] & 0xffL) | ((b[off + 1] & 0xffL) << 8)
            | ((b[off + 2] & 0xffL) << 16)
            | ((b[off + 3] & 0xffL) << 24);
    }
    private static long get64(byte[] b, int off) {
        return get32(b, off) | (get32(b, off + 4) << 32);
    }

    private static int dosTime(long millis) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(millis);
        return (c.get(Calendar.HOUR_OF_DAY) << 11)
            | (c.get(Calendar.MINUTE) << 5)
            | (c.get(Calendar.SECOND) / 2);
    }
    private static int dosDate(long millis) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(millis);
        int year = Math.max(1980, c.get(Calendar.YEAR));
        return ((year - 1980) << 9)
            | ((c.get(Calendar.MONTH) + 1) << 5)
            | c.get(Calendar.DAY_OF_MONTH);
    }
    private static long dosToMillis(int time, int date) {
        try {
            Calendar c = Calendar.getInstance();
            c.set(Calendar.YEAR, ((date >>> 9) & 0x7f) + 1980);
            c.set(Calendar.MONTH, Math.max(0, ((date >>> 5) & 0x0f) - 1));
            c.set(Calendar.DAY_OF_MONTH, Math.max(1, date & 0x1f));
            c.set(Calendar.HOUR_OF_DAY, (time >>> 11) & 0x1f);
            c.set(Calendar.MINUTE, (time >>> 5) & 0x3f);
            c.set(Calendar.SECOND, (time & 0x1f) * 2);
            c.set(Calendar.MILLISECOND, 0);
            return c.getTimeInMillis();
        } catch (Exception e) {
            return 0;
        }
    }

    // ---------- create ZIP ----------
    private static final class Pending {
        File file; String entryName; boolean directory;
    }

    private static void collect(File source, String prefix,
            List<Pending> out) throws ArchiveException {
        if (source == null || !source.exists()) {
            throw new ArchiveException("A file to zip was not found: "
                + (source == null ? "" : source.getName()));
        }
        String name = prefix + source.getName();
        if (source.isDirectory()) {
            Pending dir = new Pending();
            dir.file = source; dir.entryName = name + "/";
            dir.directory = true;
            out.add(dir);
            File[] children = source.listFiles();
            if (children != null) {
                java.util.Arrays.sort(children,
                    new java.util.Comparator<File>() {
                        public int compare(File a, File b) {
                            return a.getName().compareToIgnoreCase(
                                b.getName());
                        }
                    });
                for (File child : children) {
                    collect(child, name + "/", out);
                }
            }
        } else {
            Pending p = new Pending();
            p.file = source; p.entryName = name; p.directory = false;
            out.add(p);
        }
    }

    /**
     * Zip files and/or folders into dest. password null or empty
     * means no password. dest is written directly; on failure the
     * partial file is deleted so a broken archive is never left
     * looking finished.
     */
    public static void zip(List<File> sources, File dest,
            char[] password, Progress progress)
            throws ArchiveException {
        if (sources == null || sources.isEmpty()) {
            throw new ArchiveException("Nothing was chosen to zip.");
        }
        List<Pending> pending = new ArrayList<Pending>();
        for (File source : sources) collect(source, "", pending);
        long totalBytes = 0;
        for (Pending p : pending) {
            if (!p.directory) totalBytes += Math.max(0, p.file.length());
        }
        boolean encrypted = password != null && password.length > 0;
        SecureRandom random = encrypted ? new SecureRandom() : null;
        List<EntryInfo> written = new ArrayList<EntryInfo>();
        RandomAccessFile out = null;
        long doneBytes = 0;
        try {
            File parent = dest.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            out = new RandomAccessFile(dest, "rw");
            out.setLength(0);
            byte[] buf = new byte[65536];
            for (Pending p : pending) {
                EntryInfo e = new EntryInfo();
                e.name = p.entryName;
                e.directory = p.directory;
                e.encrypted = encrypted && !p.directory;
                e.modified = p.file.lastModified();
                if (e.modified <= 0) e.modified = System.currentTimeMillis();
                e.localOffset = out.getFilePointer();
                // First pass: CRC + size (needed in the header and
                // for the encryption check byte).
                CRC32 crc = new CRC32();
                long size = 0;
                if (!p.directory) {
                    InputStream in = new BufferedInputStream(
                        new FileInputStream(p.file));
                    try {
                        int n;
                        while ((n = in.read(buf)) > 0) {
                            crc.update(buf, 0, n);
                            size += n;
                        }
                    } finally { in.close(); }
                }
                e.crc = crc.getValue();
                e.size = size;
                e.method = (!p.directory && size > 0) ? 8 : 0;
                boolean zip64 = size >= 0xFFF00000L
                    || e.localOffset >= 0xFFFFFFFFL;
                int version = zip64 ? 45
                    : (e.method == 8 || e.encrypted) ? 20 : 10;
                e.flags = 0x800 | (e.encrypted ? 0x1 : 0);
                byte[] nameBytes = utf8(e.name);
                byte[] extra = zip64 ? new byte[20] : new byte[0];
                if (zip64) {
                    put16(extra, 0, 0x0001);
                    put16(extra, 2, 16);
                    put64(extra, 4, size);
                    put64(extra, 12, 0); // compressed, patched below
                }
                byte[] header = new byte[30];
                put32(header, 0, 0x04034b50L);
                put16(header, 4, version);
                put16(header, 6, e.flags);
                put16(header, 8, e.method);
                put16(header, 10, dosTime(e.modified));
                put16(header, 12, dosDate(e.modified));
                put32(header, 14, e.crc);
                put32(header, 18, zip64 ? 0xFFFFFFFFL : 0);
                put32(header, 22, zip64 ? 0xFFFFFFFFL : size);
                put16(header, 26, nameBytes.length);
                put16(header, 28, extra.length);
                out.write(header);
                out.write(nameBytes);
                long extraAt = out.getFilePointer();
                out.write(extra);
                long dataStart = out.getFilePointer();
                ZipCrypto cipher = e.encrypted
                    ? new ZipCrypto(password) : null;
                if (cipher != null) {
                    byte[] encHeader = new byte[12];
                    random.nextBytes(encHeader);
                    encHeader[11] = (byte) ((e.crc >>> 24) & 0xff);
                    cipher.encrypt(encHeader, 0, 12);
                    out.write(encHeader);
                }
                if (!p.directory && size > 0) {
                    InputStream in = new BufferedInputStream(
                        new FileInputStream(p.file));
                    try {
                        if (e.method == 8) {
                            Deflater deflater = new Deflater(
                                Deflater.DEFAULT_COMPRESSION, true);
                            try {
                                byte[] inBuf = new byte[65536];
                                byte[] outBuf = new byte[65536];
                                int n;
                                while ((n = in.read(inBuf)) > 0) {
                                    deflater.setInput(inBuf, 0, n);
                                    while (!deflater.needsInput()) {
                                        int produced = deflater.deflate(
                                            outBuf, 0, outBuf.length);
                                        if (produced > 0) {
                                            if (cipher != null) {
                                                cipher.encrypt(outBuf,
                                                    0, produced);
                                            }
                                            out.write(outBuf, 0, produced);
                                        }
                                    }
                                    doneBytes += n;
                                    report(progress, doneBytes,
                                        totalBytes, e.name);
                                }
                                deflater.finish();
                                while (!deflater.finished()) {
                                    int produced = deflater.deflate(
                                        outBuf, 0, outBuf.length);
                                    if (produced > 0) {
                                        if (cipher != null) {
                                            cipher.encrypt(outBuf, 0,
                                                produced);
                                        }
                                        out.write(outBuf, 0, produced);
                                    }
                                }
                            } finally { deflater.end(); }
                        } else {
                            int n;
                            while ((n = in.read(buf)) > 0) {
                                if (cipher != null) {
                                    cipher.encrypt(buf, 0, n);
                                }
                                out.write(buf, 0, n);
                                doneBytes += n;
                                report(progress, doneBytes, totalBytes,
                                    e.name);
                            }
                        }
                    } finally { in.close(); }
                }
                e.compressedSize = out.getFilePointer() - dataStart;
                // Patch compressed size into the local header.
                long end = out.getFilePointer();
                if (zip64) {
                    byte[] patch = new byte[8];
                    put64(patch, 0, e.compressedSize);
                    out.seek(extraAt + 12);
                    out.write(patch);
                } else {
                    byte[] patch = new byte[4];
                    put32(patch, 0, e.compressedSize);
                    out.seek(e.localOffset + 18);
                    out.write(patch);
                }
                out.seek(end);
                written.add(e);
            }
            long centralStart = out.getFilePointer();
            for (EntryInfo e : written) {
                boolean zip64 = e.size >= 0xFFFFFFFFL
                    || e.compressedSize >= 0xFFFFFFFFL
                    || e.localOffset >= 0xFFFFFFFFL;
                int version = zip64 ? 45
                    : (e.method == 8 || e.encrypted) ? 20 : 10;
                byte[] nameBytes = utf8(e.name);
                int extraLen = 0;
                if (zip64) {
                    extraLen = 4;
                    if (e.size >= 0xFFFFFFFFL) extraLen += 8;
                    if (e.compressedSize >= 0xFFFFFFFFL) extraLen += 8;
                    if (e.localOffset >= 0xFFFFFFFFL) extraLen += 8;
                }
                byte[] extra = new byte[extraLen];
                if (zip64) {
                    put16(extra, 0, 0x0001);
                    put16(extra, 2, extraLen - 4);
                    int at = 4;
                    if (e.size >= 0xFFFFFFFFL) {
                        put64(extra, at, e.size); at += 8;
                    }
                    if (e.compressedSize >= 0xFFFFFFFFL) {
                        put64(extra, at, e.compressedSize); at += 8;
                    }
                    if (e.localOffset >= 0xFFFFFFFFL) {
                        put64(extra, at, e.localOffset);
                    }
                }
                byte[] central = new byte[46];
                put32(central, 0, 0x02014b50L);
                put16(central, 4, version);       // made by
                put16(central, 6, version);       // needed
                put16(central, 8, e.flags);
                put16(central, 10, e.method);
                put16(central, 12, dosTime(e.modified));
                put16(central, 14, dosDate(e.modified));
                put32(central, 16, e.crc);
                put32(central, 20, e.compressedSize >= 0xFFFFFFFFL
                    ? 0xFFFFFFFFL : e.compressedSize);
                put32(central, 24, e.size >= 0xFFFFFFFFL
                    ? 0xFFFFFFFFL : e.size);
                put16(central, 28, nameBytes.length);
                put16(central, 30, extra.length);
                put16(central, 32, 0);            // comment
                put16(central, 34, 0);            // disk start
                put16(central, 36, 0);            // internal attrs
                long external = e.directory
                    ? ((040755L << 16) | 0x10)
                    : (0100644L << 16);
                put32(central, 38, external);
                put32(central, 42, e.localOffset >= 0xFFFFFFFFL
                    ? 0xFFFFFFFFL : e.localOffset);
                out.write(central);
                out.write(nameBytes);
                out.write(extra);
            }
            long centralSize = out.getFilePointer() - centralStart;
            boolean zip64End = written.size() >= 0xFFFF
                || centralStart >= 0xFFFFFFFFL
                || centralSize >= 0xFFFFFFFFL;
            if (zip64End) {
                long zip64At = out.getFilePointer();
                byte[] z64 = new byte[56];
                put32(z64, 0, 0x06064b50L);
                put64(z64, 4, 44);                // record size - 12
                put16(z64, 12, 45);
                put16(z64, 14, 45);
                put32(z64, 16, 0);
                put32(z64, 20, 0);
                put64(z64, 24, written.size());
                put64(z64, 32, written.size());
                put64(z64, 40, centralSize);
                put64(z64, 48, centralStart);
                out.write(z64);
                byte[] locator = new byte[20];
                put32(locator, 0, 0x07064b50L);
                put32(locator, 4, 0);
                put64(locator, 8, zip64At);
                put32(locator, 16, 1);
                out.write(locator);
            }
            byte[] end = new byte[22];
            put32(end, 0, 0x06054b50L);
            put16(end, 8, Math.min(written.size(), 0xFFFF));
            put16(end, 10, Math.min(written.size(), 0xFFFF));
            put32(end, 12, centralSize >= 0xFFFFFFFFL
                ? 0xFFFFFFFFL : centralSize);
            put32(end, 16, centralStart >= 0xFFFFFFFFL
                ? 0xFFFFFFFFL : centralStart);
            put16(end, 20, 0);
            out.write(end);
            out.close();
            out = null;
            report(progress, totalBytes, totalBytes, "");
        } catch (Exception e) {
            closeQuietly(out);
            dest.delete();
            throw new ArchiveException("The ZIP file could not be "
                + "created. There may not be enough free space, or "
                + "a file could not be read.");
        }
    }

    private static void report(Progress progress, long done,
            long total, String name) {
        if (progress == null) return;
        int percent = total <= 0 ? 100
            : (int) Math.min(100, done * 100 / total);
        try { progress.onProgress(percent, name); }
        catch (Exception ignored) {}
    }

    private static void closeQuietly(RandomAccessFile raf) {
        try { if (raf != null) raf.close(); } catch (Exception ignored) {}
    }

    // ---------- read / extract ZIP ----------
    private static void checkMagic(File archive)
            throws ArchiveException {
        InputStream in = null;
        try {
            in = new FileInputStream(archive);
            byte[] magic = new byte[8];
            int read = 0;
            while (read < magic.length) {
                int n = in.read(magic, read, magic.length - read);
                if (n <= 0) break;
                read += n;
            }
            if (read >= 7 && magic[0] == 'R' && magic[1] == 'a'
                    && magic[2] == 'r' && magic[3] == '!') {
                throw new UnsupportedArchiveException(
                    unsupportedMessage(archive.getName()
                        .toLowerCase(Locale.ENGLISH).endsWith(".rar")
                        ? archive.getName() : archive.getName() + ".rar"));
            }
            if (read >= 6 && (magic[0] & 0xff) == 0x37
                    && (magic[1] & 0xff) == 0x7a
                    && (magic[2] & 0xff) == 0xbc
                    && (magic[3] & 0xff) == 0xaf
                    && (magic[4] & 0xff) == 0x27
                    && (magic[5] & 0xff) == 0x1c) {
                throw new UnsupportedArchiveException(
                    unsupportedMessage(archive.getName()
                        .toLowerCase(Locale.ENGLISH).endsWith(".7z")
                        ? archive.getName() : archive.getName() + ".7z"));
            }
        } catch (ArchiveException e) {
            throw e;
        } catch (Exception e) {
            throw new ArchiveException("This archive could not be "
                + "read. The file may be damaged or incomplete.");
        } finally {
            try { if (in != null) in.close(); }
            catch (Exception ignored) {}
        }
    }

    /** All entries in a ZIP, from its central directory. */
    public static List<EntryInfo> listEntries(File archive)
            throws ArchiveException {
        if (archive == null || !archive.isFile()) {
            throw new ArchiveException("This archive file was not "
                + "found on the phone.");
        }
        checkMagic(archive);
        RandomAccessFile raf = null;
        try {
            raf = new RandomAccessFile(archive, "r");
            long length = raf.length();
            if (length < 22) {
                throw new ArchiveException("This is not a complete "
                    + "ZIP file. It may still be downloading.");
            }
            int tailSize = (int) Math.min(length, 65557);
            byte[] tail = new byte[tailSize];
            raf.seek(length - tailSize);
            raf.readFully(tail);
            int eocd = -1;
            for (int i = tailSize - 22; i >= 0; i--) {
                if (get32(tail, i) == 0x06054b50L
                        && i + 22 + get16(tail, i + 20) == tailSize) {
                    eocd = i;
                    break;
                }
            }
            if (eocd < 0) {
                throw new ArchiveException("This is not a complete "
                    + "ZIP file. It may be damaged, or it may be "
                    + "another kind of archive with a ZIP name.");
            }
            long count = get16(tail, eocd + 10);
            long centralSize = get32(tail, eocd + 12);
            long centralAt = get32(tail, eocd + 16);
            if (count == 0xFFFF || centralSize == 0xFFFFFFFFL
                    || centralAt == 0xFFFFFFFFL) {
                // ZIP64 end record, found through its locator.
                long locatorAt = (length - tailSize) + eocd - 20;
                if (locatorAt < 0) throw damaged();
                byte[] locator = new byte[20];
                raf.seek(locatorAt);
                raf.readFully(locator);
                if (get32(locator, 0) != 0x07064b50L) throw damaged();
                long zip64At = get64(locator, 8);
                byte[] z64 = new byte[56];
                raf.seek(zip64At);
                raf.readFully(z64);
                if (get32(z64, 0) != 0x06064b50L) throw damaged();
                count = get64(z64, 32);
                centralSize = get64(z64, 40);
                centralAt = get64(z64, 48);
            }
            if (centralAt < 0 || centralAt + centralSize > length
                    || count < 0 || count > 1000000) {
                throw damaged();
            }
            List<EntryInfo> entries = new ArrayList<EntryInfo>();
            raf.seek(centralAt);
            byte[] central = new byte[46];
            for (long i = 0; i < count; i++) {
                raf.readFully(central);
                if (get32(central, 0) != 0x02014b50L) throw damaged();
                EntryInfo e = new EntryInfo();
                e.flags = get16(central, 8);
                e.method = get16(central, 10);
                e.modified = dosToMillis(get16(central, 12),
                    get16(central, 14));
                e.crc = get32(central, 16);
                e.compressedSize = get32(central, 20);
                e.size = get32(central, 24);
                int nameLen = get16(central, 28);
                int extraLen = get16(central, 30);
                int commentLen = get16(central, 32);
                long external = get32(central, 38);
                e.localOffset = get32(central, 42);
                byte[] nameBytes = new byte[nameLen];
                raf.readFully(nameBytes);
                byte[] extra = new byte[extraLen];
                raf.readFully(extra);
                if (commentLen > 0) raf.skipBytes(commentLen);
                e.name = decodeName(nameBytes, e.flags);
                e.encrypted = (e.flags & 0x1) != 0;
                e.directory = e.name.endsWith("/")
                    || (external & 0x10) != 0;
                // ZIP64 extra: values appear, in order, only for
                // the fields that hold 0xFFFFFFFF.
                int at = 0;
                while (at + 4 <= extra.length) {
                    int id = get16(extra, at);
                    int len = get16(extra, at + 2);
                    if (id == 0x0001) {
                        int p = at + 4;
                        if (e.size == 0xFFFFFFFFL && p + 8 <= at + 4 + len) {
                            e.size = get64(extra, p); p += 8;
                        }
                        if (e.compressedSize == 0xFFFFFFFFL
                                && p + 8 <= at + 4 + len) {
                            e.compressedSize = get64(extra, p); p += 8;
                        }
                        if (e.localOffset == 0xFFFFFFFFL
                                && p + 8 <= at + 4 + len) {
                            e.localOffset = get64(extra, p);
                        }
                    }
                    at += 4 + len;
                }
                entries.add(e);
            }
            return entries;
        } catch (ArchiveException e) {
            throw e;
        } catch (Exception e) {
            throw damaged();
        } finally {
            closeQuietly(raf);
        }
    }

    private static ArchiveException damaged() {
        return new ArchiveException("This ZIP file is damaged or "
            + "incomplete, so it cannot be opened.");
    }

    private static String decodeName(byte[] bytes, int flags) {
        String[] charsets = (flags & 0x800) != 0
            ? new String[]{"UTF-8"}
            : new String[]{"IBM437", "UTF-8"};
        for (String name : charsets) {
            try {
                return new String(bytes, Charset.forName(name));
            } catch (Exception ignored) {}
        }
        return new String(bytes);
    }

    public static boolean isEncrypted(File archive)
            throws ArchiveException {
        for (EntryInfo e : listEntries(archive)) {
            if (e.encrypted && !e.directory) return true;
        }
        return false;
    }

    /** Stream that stops after exactly `limit` bytes. */
    private static final class LimitedInputStream extends InputStream {
        private final InputStream in;
        private long remaining;
        LimitedInputStream(InputStream in, long limit) {
            this.in = in; this.remaining = limit;
        }
        public int read() throws IOException {
            if (remaining <= 0) return -1;
            int b = in.read();
            if (b >= 0) remaining--;
            return b;
        }
        public int read(byte[] buf, int off, int len)
                throws IOException {
            if (remaining <= 0) return -1;
            int n = in.read(buf, off,
                (int) Math.min(len, remaining));
            if (n > 0) remaining -= n;
            return n;
        }
    }

    /**
     * Write one entry's real contents to out. Password is used
     * only when the entry is encrypted. Returns bytes written.
     */
    public static long extractEntry(File archive, EntryInfo entry,
            OutputStream out, char[] password)
            throws ArchiveException {
        if (entry.method == 99) {
            throw new UnsupportedArchiveException(entry.name
                + " uses AES password protection, which BCW Tools "
                + "Pro cannot open yet. Please extract it with "
                + "another app, or ask the sender to use the "
                + "standard ZIP password.");
        }
        if (entry.method != 0 && entry.method != 8) {
            throw new UnsupportedArchiveException(entry.name
                + " uses a compression method BCW Tools Pro "
                + "cannot open. Please extract it with another app.");
        }
        if (entry.encrypted
                && (password == null || password.length == 0)) {
            throw new WrongPasswordException("This ZIP file is "
                + "password protected. Enter its password to "
                + "extract it.");
        }
        RandomAccessFile raf = null;
        try {
            raf = new RandomAccessFile(archive, "r");
            raf.seek(entry.localOffset);
            byte[] header = new byte[30];
            raf.readFully(header);
            if (get32(header, 0) != 0x04034b50L) throw damaged();
            int nameLen = get16(header, 26);
            int extraLen = get16(header, 28);
            raf.seek(entry.localOffset + 30 + nameLen + extraLen);
            InputStream raw = new LimitedInputStream(
                new FileInputStream(raf.getFD()),
                entry.compressedSize);
            // The fd stream shares the file position set above.
            ZipCrypto cipher = entry.encrypted
                ? new ZipCrypto(password) : null;
            if (cipher != null) {
                byte[] encHeader = new byte[12];
                int got = 0;
                while (got < 12) {
                    int n = raw.read(encHeader, got, 12 - got);
                    if (n <= 0) throw damaged();
                    got += n;
                }
                cipher.decrypt(encHeader, 0, 12);
                int expected = (entry.flags & 0x8) != 0
                    ? (get16(header, 10) >>> 8) & 0xff
                    : (int) ((entry.crc >>> 24) & 0xff);
                if ((encHeader[11] & 0xff) != expected) {
                    throw new WrongPasswordException("Wrong "
                        + "password for this ZIP file. Please "
                        + "check the password and try again.");
                }
            }
            CRC32 crc = new CRC32();
            long written = 0;
            byte[] buf = new byte[65536];
            if (entry.method == 0) {
                int n;
                while ((n = raw.read(buf)) > 0) {
                    if (cipher != null) cipher.decrypt(buf, 0, n);
                    crc.update(buf, 0, n);
                    out.write(buf, 0, n);
                    written += n;
                }
            } else {
                Inflater inflater = new Inflater(true);
                try {
                    byte[] inBuf = new byte[65536];
                    boolean inputDone = false;
                    while (!inflater.finished()) {
                        if (inflater.needsInput() && !inputDone) {
                            int n = raw.read(inBuf);
                            if (n <= 0) {
                                inputDone = true;
                                inflater.setInput(inBuf, 0, 0);
                                if (!inflater.finished()
                                        && inflater.needsInput()) {
                                    break;
                                }
                            } else {
                                if (cipher != null) {
                                    cipher.decrypt(inBuf, 0, n);
                                }
                                inflater.setInput(inBuf, 0, n);
                            }
                        }
                        int produced = inflater.inflate(buf);
                        if (produced > 0) {
                            crc.update(buf, 0, produced);
                            out.write(buf, 0, produced);
                            written += produced;
                        } else if (inputDone
                                && inflater.needsInput()) {
                            break;
                        }
                    }
                } finally { inflater.end(); }
            }
            out.flush();
            if (written != entry.size || crc.getValue() != entry.crc) {
                if (entry.encrypted) {
                    throw new WrongPasswordException("Wrong "
                        + "password for this ZIP file. Please "
                        + "check the password and try again.");
                }
                throw new ArchiveException(entry.name
                    + " is damaged inside this ZIP file, so it "
                    + "could not be extracted correctly.");
            }
            return written;
        } catch (ArchiveException e) {
            throw e;
        } catch (Exception e) {
            if (entry.encrypted) {
                throw new WrongPasswordException("Wrong password "
                    + "for this ZIP file. Please check the "
                    + "password and try again.");
            }
            throw damaged();
        } finally {
            closeQuietly(raf);
        }
    }

    /** Extract one named entry to a file (Package Installer). */
    public static File extractEntryToFile(File archive,
            EntryInfo entry, File dest, char[] password)
            throws ArchiveException {
        File parent = dest.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        OutputStream out = null;
        try {
            out = new BufferedOutputStream(new FileOutputStream(dest));
            extractEntry(archive, entry, out, password);
            out.close();
            out = null;
            return dest;
        } catch (ArchiveException e) {
            try { if (out != null) out.close(); }
            catch (Exception ignored) {}
            dest.delete();
            throw e;
        } catch (Exception e) {
            try { if (out != null) out.close(); }
            catch (Exception ignored) {}
            dest.delete();
            throw new ArchiveException("There was not enough "
                + "free space to extract " + entry.name + ".");
        }
    }

    /**
     * Extract every entry under destDir. Entries that try to
     * write outside destDir are refused. Existing files with the
     * same name are replaced. Returns the number of files.
     */
    public static int unzip(File archive, File destDir,
            char[] password, Progress progress)
            throws ArchiveException {
        List<EntryInfo> entries = listEntries(archive);
        long total = 0;
        for (EntryInfo e : entries) {
            if (!e.directory) total += Math.max(0, e.size);
        }
        if (!destDir.exists() && !destDir.mkdirs()) {
            throw new ArchiveException("The extract folder could "
                + "not be created. There may not be enough free "
                + "space.");
        }
        String basePath;
        try {
            basePath = destDir.getCanonicalPath();
        } catch (Exception e) {
            throw damaged();
        }
        int files = 0;
        long done = 0;
        for (EntryInfo entry : entries) {
            String safeName = entry.name.replace('\\', '/');
            while (safeName.startsWith("/")) {
                safeName = safeName.substring(1);
            }
            if (safeName.isEmpty() || safeName.equals(".")) continue;
            File target = new File(destDir, safeName);
            String targetPath;
            try {
                targetPath = target.getCanonicalPath();
            } catch (Exception e) {
                continue;
            }
            if (!targetPath.equals(basePath)
                    && !targetPath.startsWith(basePath + File.separator)) {
                throw new ArchiveException("This ZIP file "
                    + "contains an unsafe file path (" + entry.name
                    + "), so extraction was stopped for safety.");
            }
            if (entry.directory) {
                target.mkdirs();
                continue;
            }
            File parentDir = target.getParentFile();
            if (parentDir != null && !parentDir.exists()) {
                parentDir.mkdirs();
            }
            extractEntryToFile(archive, entry, target, password);
            if (entry.modified > 0) {
                target.setLastModified(entry.modified);
            }
            files++;
            done += Math.max(0, entry.size);
            report(progress, done, total, entry.name);
        }
        report(progress, total, total, "");
        return files;
    }

    // ---------- RAR / 7z / tar family (File Manager) ----------
    private static File safeTarget(File destDir, String entryName)
            throws ArchiveException {
        String safeName = entryName.replace('\\', '/');
        while (safeName.startsWith("/")) {
            safeName = safeName.substring(1);
        }
        if (safeName.isEmpty() || safeName.equals(".")) return null;
        File target = new File(destDir, safeName);
        try {
            String base = destDir.getCanonicalPath();
            String path = target.getCanonicalPath();
            if (!path.equals(base)
                    && !path.startsWith(base + File.separator)) {
                throw new ArchiveException(
                    "This archive contains an unsafe file path ("
                    + entryName + "), so extraction was stopped "
                    + "for safety.");
            }
        } catch (ArchiveException e) {
            throw e;
        } catch (Exception e) {
            return null;
        }
        return target;
    }

    private static void writeStream(InputStream in, File target)
            throws Exception {
        File parent = target.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        OutputStream out = new BufferedOutputStream(
            new FileOutputStream(target));
        try {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        } finally { out.close(); }
    }

    private static org.apache.commons.compress.archivers
            .ArchiveInputStream openTarStream(File archive)
            throws Exception {
        InputStream in = new BufferedInputStream(
            new FileInputStream(archive));
        String ext = extensionOf(archive.getName());
        if (ext.equals("gz") || ext.equals("tgz")
                || ext.equals("bz2") || ext.equals("xz")) {
            in = new org.apache.commons.compress.compressors
                .CompressorStreamFactory()
                .createCompressorInputStream(
                    new BufferedInputStream(in));
        }
        return new org.apache.commons.compress.archivers
            .ArchiveStreamFactory()
            .createArchiveInputStream(
                new BufferedInputStream(in));
    }

    /** Count files + total size for any archive type. */
    public static long[] countAny(File archive, char[] password)
            throws ArchiveException {
        String ext = extensionOf(archive.getName());
        try {
            if (isZipFamilyName(archive.getName())
                    || ext.isEmpty()) {
                long files = 0, total = 0;
                for (EntryInfo e : listEntries(archive)) {
                    if (!e.directory) {
                        files++; total += Math.max(0, e.size);
                    }
                }
                return new long[]{files, total};
            }
            if (ext.equals("7z")) {
                org.apache.commons.compress.archivers.sevenz
                    .SevenZFile seven = new org.apache.commons
                    .compress.archivers.sevenz.SevenZFile
                    .Builder().setFile(archive)
                    .setPassword(password).get();
                long files = 0, total = 0;
                try {
                    org.apache.commons.compress.archivers.sevenz
                        .SevenZArchiveEntry e;
                    while ((e = seven.getNextEntry()) != null) {
                        if (!e.isDirectory()) {
                            files++;
                            total += Math.max(0, e.getSize());
                        }
                    }
                } finally { seven.close(); }
                return new long[]{files, total};
            }
            if (ext.equals("rar")) {
                com.github.junrar.Archive rar =
                    new com.github.junrar.Archive(archive,
                        password == null ? null
                            : new String(password));
                long files = 0, total = 0;
                try {
                    for (com.github.junrar.rarfile.FileHeader h
                            : rar.getFileHeaders()) {
                        if (!h.isDirectory()) {
                            files++;
                            total += Math.max(0,
                                h.getUnpSize());
                        }
                    }
                } finally { rar.close(); }
                return new long[]{files, total};
            }
            // tar / gz / tgz / bz2 / xz via Commons Compress
            org.apache.commons.compress.archivers
                .ArchiveInputStream ais = openTarStream(archive);
            long files = 0, total = 0;
            org.apache.commons.compress.archivers
                .ArchiveEntry e;
            while ((e = ais.getNextEntry()) != null) {
                if (!e.isDirectory()) {
                    files++;
                    total += Math.max(0, e.getSize());
                }
            }
            ais.close();
            return new long[]{files, total};
        } catch (ArchiveException e) {
            throw e;
        } catch (Exception e) {
            throw new ArchiveException(unsupportedMessage(
                archive.getName()));
        }
    }

    /** Extract any archive type. Returns file count. */
    public static int extractAny(File archive, File destDir,
            char[] password, Progress progress)
            throws ArchiveException {
        String ext = extensionOf(archive.getName());
        if (isZipFamilyName(archive.getName()) || ext.isEmpty()) {
            return unzip(archive, destDir, password, progress);
        }
        if (!destDir.exists() && !destDir.mkdirs()) {
            throw new ArchiveException("The extract folder "
                + "could not be created. There may not be "
                + "enough free space.");
        }
        try {
            int files = 0;
            if (ext.equals("7z")) {
                org.apache.commons.compress.archivers.sevenz
                    .SevenZFile seven = new org.apache.commons
                    .compress.archivers.sevenz.SevenZFile
                    .Builder().setFile(archive)
                    .setPassword(password).get();
                try {
                    org.apache.commons.compress.archivers.sevenz
                        .SevenZArchiveEntry e;
                    byte[] buf = new byte[65536];
                    while ((e = seven.getNextEntry()) != null) {
                        File target = safeTarget(destDir,
                            e.getName());
                        if (target == null) continue;
                        if (e.isDirectory()) {
                            target.mkdirs(); continue;
                        }
                        File parent = target.getParentFile();
                        if (parent != null && !parent.exists()) {
                            parent.mkdirs();
                        }
                        OutputStream out =
                            new BufferedOutputStream(
                                new FileOutputStream(target));
                        try {
                            int n;
                            while ((n = seven.read(buf)) > 0) {
                                out.write(buf, 0, n);
                            }
                        } finally { out.close(); }
                        files++;
                        report(progress, files, files, e.getName());
                    }
                } finally { seven.close(); }
                return files;
            }
            if (ext.equals("rar")) {
                com.github.junrar.Archive rar =
                    new com.github.junrar.Archive(archive,
                        password == null ? null
                            : new String(password));
                try {
                    for (com.github.junrar.rarfile.FileHeader h
                            : rar.getFileHeaders()) {
                        File target = safeTarget(destDir,
                            h.getFileName());
                        if (target == null) continue;
                        if (h.isDirectory()) {
                            target.mkdirs(); continue;
                        }
                        File parent = target.getParentFile();
                        if (parent != null && !parent.exists()) {
                            parent.mkdirs();
                        }
                        OutputStream out =
                            new BufferedOutputStream(
                                new FileOutputStream(target));
                        try {
                            rar.extractFile(h, out);
                        } finally { out.close(); }
                        files++;
                        report(progress, files, files,
                            h.getFileName());
                    }
                } finally { rar.close(); }
                return files;
            }
            org.apache.commons.compress.archivers
                .ArchiveInputStream ais = openTarStream(archive);
            org.apache.commons.compress.archivers
                .ArchiveEntry e;
            while ((e = ais.getNextEntry()) != null) {
                File target = safeTarget(destDir, e.getName());
                if (target == null) continue;
                if (e.isDirectory()) {
                    target.mkdirs(); continue;
                }
                writeStream(ais, target);
                files++;
                report(progress, files, files, e.getName());
            }
            ais.close();
            return files;
        } catch (ArchiveException e) {
            throw e;
        } catch (Exception e) {
            throw new ArchiveException(unsupportedMessage(
                archive.getName()));
        }
    }

    // ================= Android screens =================

    /** Copy a content Uri into cache so the engine can read it. */
    static File copyUriToCache(MainActivity act, Uri uri, String name)
            throws Exception {
        File dir = new File(new File(act.getCacheDir(),
            "bcw-archive"),
            String.valueOf(System.currentTimeMillis()));
        if (!dir.exists()) dir.mkdirs();
        String safe = name == null || name.isEmpty()
            ? "archive.zip" : name.replaceAll("[^A-Za-z0-9._-]", "_");
        // Keep the real name: it becomes the entry name in a ZIP.
        File dest = new File(dir, safe);
        InputStream in = act.getContentResolver().openInputStream(uri);
        if (in == null) throw new Exception("no input stream");
        try {
            OutputStream out = new BufferedOutputStream(
                new FileOutputStream(dest));
            try {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            } finally { out.close(); }
        } finally { in.close(); }
        return dest;
    }

    /**
     * Save a finished file into Downloads (MediaStore on Android
     * 10+, plain folder before that, app folder as last resort).
     * Returns spoken location words. Same pattern as the media
     * editors' export saving.
     */
    static String publishToDownloads(MainActivity act, File temp,
            String displayName, String mime) throws Exception {
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, displayName);
            values.put(MediaStore.MediaColumns.MIME_TYPE, mime);
            values.put(MediaStore.MediaColumns.RELATIVE_PATH,
                Environment.DIRECTORY_DOWNLOADS);
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri uri = act.getContentResolver().insert(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (uri == null) {
                throw new Exception("Downloads insert failed");
            }
            try {
                OutputStream os =
                    act.getContentResolver().openOutputStream(uri);
                if (os == null) throw new Exception("no output stream");
                try {
                    InputStream in = new FileInputStream(temp);
                    try {
                        byte[] buf = new byte[65536];
                        int n;
                        while ((n = in.read(buf)) > 0) {
                            os.write(buf, 0, n);
                        }
                    } finally { in.close(); }
                } finally { os.close(); }
                ContentValues done = new ContentValues();
                done.put(MediaStore.MediaColumns.IS_PENDING, 0);
                act.getContentResolver().update(uri, done, null, null);
            } catch (Exception e) {
                try {
                    act.getContentResolver().delete(uri, null, null);
                } catch (Exception ignored) {}
                throw e;
            }
            return "Downloads folder";
        }
        File dir = Environment.getExternalStoragePublicDirectory(
            Environment.DIRECTORY_DOWNLOADS);
        String where = "Downloads folder";
        if (dir == null || (!dir.exists() && !dir.mkdirs())
                || !dir.canWrite()) {
            dir = act.getExternalFilesDir(
                Environment.DIRECTORY_DOWNLOADS);
            where = "this app's folder on this device";
        }
        if (dir == null) dir = new File(act.getFilesDir(), "downloads");
        if (!dir.exists()) dir.mkdirs();
        File dest = uniqueFile(dir, displayName);
        InputStream in = new FileInputStream(temp);
        try {
            OutputStream os = new FileOutputStream(dest);
            try {
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
            } finally { os.close(); }
        } finally { in.close(); }
        scanFile(act, dest);
        return where;
    }

    static File uniqueFile(File dir, String name) {
        File f = new File(dir, name);
        if (!f.exists()) return f;
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        for (int i = 1; i < 1000; i++) {
            f = new File(dir, base + " (" + i + ")" + ext);
            if (!f.exists()) return f;
        }
        return new File(dir, base + "-" + System.currentTimeMillis()
            + ext);
    }

    static void scanFile(MainActivity act, File file) {
        try {
            MediaScannerConnection.scanFile(act,
                new String[]{file.getAbsolutePath()}, null, null);
        } catch (Exception ignored) {}
    }

    static void scanFolder(MainActivity act, File dir) {
        List<String> paths = new ArrayList<String>();
        collectPaths(dir, paths, 0);
        if (paths.isEmpty()) return;
        try {
            MediaScannerConnection.scanFile(act,
                paths.toArray(new String[0]), null, null);
        } catch (Exception ignored) {}
    }

    private static void collectPaths(File file, List<String> out,
            int depth) {
        if (file == null || depth > 8 || out.size() > 2000) return;
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) {
                    collectPaths(child, out, depth + 1);
                }
            }
        } else {
            out.add(file.getAbsolutePath());
        }
    }

    /** Folder extracted files go to, spoken honestly. */
    private static File extractBase(MainActivity act, String baseName,
            String[] whereOut) {
        File downloads = Environment.getExternalStoragePublicDirectory(
            Environment.DIRECTORY_DOWNLOADS);
        if (downloads != null) {
            File dir = new File(new File(downloads, "BCW Extracted"),
                baseName);
            if ((dir.exists() || dir.mkdirs()) && dir.canWrite()) {
                whereOut[0] = "Downloads, BCW Extracted, " + baseName;
                return dir;
            }
        }
        File dir = act.getExternalFilesDir(null);
        if (dir == null) dir = act.getFilesDir();
        File out = new File(new File(dir, "BCW Extracted"), baseName);
        out.mkdirs();
        whereOut[0] = "this app's folder, BCW Extracted, " + baseName
            + ". Open File Manager, All files, to find them";
        return out;
    }

    private static String baseNameOf(String name) {
        String base = name == null ? "archive" : name;
        int slash = Math.max(base.lastIndexOf('/'),
            base.lastIndexOf('\\'));
        if (slash >= 0) base = base.substring(slash + 1);
        int dot = base.lastIndexOf('.');
        if (dot > 0) base = base.substring(0, dot);
        base = base.replaceAll("[^A-Za-z0-9._ -]", "_").trim();
        return base.isEmpty() ? "archive" : base;
    }

    // ---------- Zip screen ----------
    public static void openZipScreen(final MainActivity act,
            final List<File> sources, String suggestedName) {
        final String suggested = suggestedName == null
                || suggestedName.isEmpty()
            ? "BCW archive.zip"
            : (isZipName(suggestedName) ? suggestedName
                : suggestedName + ".zip");
        act.navShow(new Ui.Factory() {
            public Ui.Screen create() {
                return zipScreen(act, sources, suggested);
            }
        });
    }

    private static Ui.Screen zipScreen(final MainActivity act,
            final List<File> sources, String suggested) {
        final Ui.Screen screen = new Ui.Screen(act, "Create ZIP file");
        long totalSize = 0;
        StringBuilder names = new StringBuilder();
        for (File source : sources) {
            if (names.length() > 0) names.append(", ");
            names.append(source.getName());
            totalSize += folderSize(source, 0);
        }
        screen.line("Zipping: " + names.toString());
        screen.line("Total size " + FileManager.fmtSize(totalSize)
            + ". The ZIP file will be saved in Downloads.");
        final EditText nameField = screen.field("ZIP file name",
            Ui.INPUT_TEXT, "Keep .zip at the end of the name.");
        nameField.setText(suggested);
        final EditText passwordField = screen.field(
            "Password, optional", Ui.INPUT_PASSWORD,
            "Leave empty for no password. This is the standard ZIP "
            + "password every ZIP app can open. It keeps ordinary "
            + "people out, but it is not strong against an expert.");
        final EditText confirmField = screen.field(
            "Repeat password", Ui.INPUT_PASSWORD,
            "Type the same password again. Leave empty if you did "
            + "not set a password.");
        final Ui.ProgressLine progress =
            screen.progressLine("Zipping progress");
        progress.setVisible(false);
        screen.placeStatus();
        final Button[] createBtn = new Button[1];
        createBtn[0] = screen.button("Create ZIP file",
            android.R.drawable.ic_menu_save, new Ui.Action() {
                public void run() {
                    String name = NativeTools.textOf(nameField).trim();
                    if (name.isEmpty()) {
                        screen.err("Write a name for the ZIP file "
                            + "first.");
                        return;
                    }
                    if (!isZipName(name)) name = name + ".zip";
                    name = name.replaceAll("[/\\\\]", "_");
                    String password =
                        NativeTools.textOf(passwordField);
                    String confirm =
                        NativeTools.textOf(confirmField);
                    if (!password.equals(confirm)) {
                        screen.err("The two passwords are not the "
                            + "same. Please type them again.");
                        return;
                    }
                    final String zipName = name;
                    final char[] passwordChars = password.isEmpty()
                        ? null : password.toCharArray();
                    screen.busy(createBtn[0], true);
                    progress.setVisible(true);
                    progress.setPercent(0);
                    screen.info("Creating ZIP file, please wait");
                    new Thread(new Runnable() {
                        public void run() {
                            File temp = new File(act.getCacheDir(),
                                "bcw-zip-" + System.currentTimeMillis()
                                + ".zip");
                            try {
                                zip(sources, temp, passwordChars,
                                    new Progress() {
                                        public void onProgress(
                                                final int percent,
                                                String entryName) {
                                            act.runOnUiThread(
                                                new Runnable() {
                                                    public void run() {
                                                        progress
                                                            .setPercent(
                                                                percent);
                                                    }
                                                });
                                        }
                                    });
                                final String where =
                                    publishToDownloads(act, temp,
                                        zipName, "application/zip");
                                final long size = temp.length();
                                temp.delete();
                                act.runOnUiThread(new Runnable() {
                                    public void run() {
                                        screen.busy(createBtn[0], false);
                                        progress.setPercent(100);
                                        if (act.isCurrent(screen)) {
                                            screen.ok("ZIP file "
                                                + "created: " + zipName
                                                + ", "
                                                + FileManager.fmtSize(size)
                                                + ", saved in " + where
                                                + (passwordChars == null
                                                    ? "."
                                                    : ", with password "
                                                        + "protection."));
                                        }
                                    }
                                });
                            } catch (final Exception e) {
                                temp.delete();
                                act.runOnUiThread(new Runnable() {
                                    public void run() {
                                        screen.busy(createBtn[0], false);
                                        progress.setVisible(false);
                                        if (act.isCurrent(screen)) {
                                            screen.err(e instanceof
                                                    ArchiveException
                                                ? e.getMessage()
                                                : "The ZIP file could "
                                                    + "not be created. "
                                                    + "There may not be "
                                                    + "enough free space.");
                                        }
                                    }
                                });
                            }
                        }
                    }, "bcw-zip").start();
                }
            });
        NativeTools.backButton(screen);
        return screen;
    }

    private static long folderSize(File file, int depth) {
        if (file == null || depth > 12) return 0;
        if (!file.isDirectory()) return Math.max(0, file.length());
        long total = 0;
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) {
                total += folderSize(child, depth + 1);
            }
        }
        return total;
    }

    // ---------- Unzip screen ----------
    public static void openUnzipScreen(final MainActivity act,
            final File archive, final String displayName) {
        act.navShow(new Ui.Factory() {
            public Ui.Screen create() {
                return unzipScreen(act, archive, displayName);
            }
        });
    }

    public static void openUnzipScreen(final MainActivity act,
            final Uri uri, final String displayName) {
        final Ui.Screen loading = new Ui.Screen(act, "Extract archive file");
        loading.line("Opening " + displayName + ", please wait");
        NativeTools.backButton(loading);
        act.navShowScreen(loading);
        new Thread(new Runnable() {
            public void run() {
                try {
                    final File copied =
                        copyUriToCache(act, uri, displayName);
                    act.runOnUiThread(new Runnable() {
                        public void run() {
                            if (act.isCurrent(loading)) {
                                act.replaceCurrent(unzipScreen(act,
                                    copied, displayName));
                            }
                        }
                    });
                } catch (Exception e) {
                    act.runOnUiThread(new Runnable() {
                        public void run() {
                            if (act.isCurrent(loading)) {
                                loading.err(displayName
                                    + " could not be opened. The "
                                    + "file may have been moved or "
                                    + "deleted.");
                            }
                        }
                    });
                }
            }
        }, "bcw-unzip-copy").start();
    }

    /** Clear spoken screen for RAR / 7z / other archives. */
    public static void openUnsupportedScreen(final MainActivity act,
            final String displayName) {
        act.navShow(new Ui.Factory() {
            public Ui.Screen create() {
                Ui.Screen screen = new Ui.Screen(act, "Archive file");
                screen.line(unsupportedMessage(displayName));
                NativeTools.backButton(screen);
                return screen;
            }
        });
    }

    private static Ui.Screen unzipScreen(final MainActivity act,
            final File archive, final String displayName) {
        final Ui.Screen screen =
            new Ui.Screen(act, "Extract archive file");
        screen.line("Archive: " + displayName);
        final android.widget.TextView infoLine =
            screen.line("Reading archive, please wait");
        final EditText passwordField = screen.field(
            "Password, if this archive file has one", Ui.INPUT_PASSWORD,
            "Leave empty if there is no password.");
        final Ui.ProgressLine progress =
            screen.progressLine("Extracting progress");
        progress.setVisible(false);
        screen.placeStatus();
        final boolean[] ready = {false};
        new Thread(new Runnable() {
            public void run() {
                try {
                    long[] counted = countAny(archive, null);
                    int files = (int) counted[0];
                    long total = counted[1];
                    boolean encrypted = false;
                    if (isZipFamilyName(displayName)) {
                        for (EntryInfo e : listEntries(archive)) {
                            if (e.encrypted) encrypted = true;
                        }
                    }
                    final String info = "This archive file contains total "
                        + files + (files == 1 ? " file" : " files")
                        + ", " + FileManager.fmtSize(total)
                        + " when extracted"
                        + (encrypted
                            ? ". It is password protected; enter the "
                                + "password below."
                            : ".");
                    act.runOnUiThread(new Runnable() {
                        public void run() {
                            ready[0] = true;
                            infoLine.setText(info);
                        }
                    });
                } catch (final ArchiveException e) {
                    act.runOnUiThread(new Runnable() {
                        public void run() {
                            ready[0] = true;
                            infoLine.setText(e.getMessage());
                            if (act.isCurrent(screen)) {
                                screen.err(e.getMessage());
                            }
                        }
                    });
                }
            }
        }, "bcw-unzip-list").start();
        screen.button("Extract all files",
            android.R.drawable.ic_menu_save, new Ui.Action() {
                public void run() {
                    if (!ready[0]) {
                        screen.err("Please wait a moment; the "
                            + "archive is still being read.");
                        return;
                    }
                    String password =
                        NativeTools.textOf(passwordField);
                    final char[] passwordChars = password.isEmpty()
                        ? null : password.toCharArray();
                    progress.setVisible(true);
                    progress.setPercent(0);
                    screen.info("Extracting, please wait");
                    new Thread(new Runnable() {
                        public void run() {
                            try {
                                String[] where = {""};
                                File destDir = extractBase(act,
                                    baseNameOf(displayName), where);
                                final int files = extractAny(archive,
                                    destDir, passwordChars,
                                    new Progress() {
                                        public void onProgress(
                                                final int percent,
                                                String entryName) {
                                            act.runOnUiThread(
                                                new Runnable() {
                                                    public void run() {
                                                        progress
                                                            .setPercent(
                                                                percent);
                                                    }
                                                });
                                        }
                                    });
                                scanFolder(act, destDir);
                                final String whereWords = where[0];
                                act.runOnUiThread(new Runnable() {
                                    public void run() {
                                        progress.setPercent(100);
                                        if (act.isCurrent(screen)) {
                                            screen.ok("Extracted total "
                                                + files
                                                + (files == 1
                                                    ? " file" : " files")
                                                + " to " + whereWords
                                                + ".");
                                        }
                                    }
                                });
                            } catch (final Exception e) {
                                act.runOnUiThread(new Runnable() {
                                    public void run() {
                                        progress.setVisible(false);
                                        if (act.isCurrent(screen)) {
                                            screen.err(e instanceof
                                                    ArchiveException
                                                ? e.getMessage()
                                                : "Extraction failed. "
                                                    + "There may not be "
                                                    + "enough free space.");
                                        }
                                    }
                                });
                            }
                        }
                    }, "bcw-unzip").start();
                }
            });
        NativeTools.backButton(screen);
        return screen;
    }
}
