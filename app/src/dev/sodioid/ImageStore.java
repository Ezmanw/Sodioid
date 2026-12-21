package dev.sodioid;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.UUID;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * The LineageOS 24 (Android 17) system image. It comes from Kernarium's
 * Andarium release (an iOS app archive that carries the image), which the
 * phone downloads from GitHub, unpacks, and turns into the files the kernel
 * boots: a read-only system disk, a writable data disk and a boot ramdisk.
 */
final class ImageStore {
    interface Progress {
        void onProgress(String what, long done, long total);
        void onLog(String line);
    }

    static final String RELEASES_API = "https://api.github.com/repos/imxieyi/Kernarium/releases?per_page=10";
    private static final long GIB = 1L << 30;

    private final Context ctx;
    final File dir;

    ImageStore(Context c) {
        ctx = c.getApplicationContext();
        dir = new File(ctx.getFilesDir(), "images/lineage24");
    }

    File systemDisk() { return new File(dir, "guest/system.img"); }
    File layout() { return new File(dir, "guest/partition-layout.json"); }
    File cmdline() { return new File(dir, "boot/kernel-command-line.txt"); }
    File magiskBoot() { return new File(dir, "root/init_boot-magisk.img"); }
    File dataDisk() { return new File(dir, "data.img"); }
    File ramdisk(boolean magisk) { return new File(dir, magisk ? "ramdisk-magisk.img" : "ramdisk.img"); }
    private File ipa() { return new File(ctx.getFilesDir(), "images/andarium.ipa"); }

    boolean installed() {
        return systemDisk().length() > 0 && cmdline().length() > 0 && new File(dir, ".complete").exists();
    }

    SharedPreferences prefs() { return ctx.getSharedPreferences("sodioid", Context.MODE_PRIVATE); }
    boolean allowMobileData() { return prefs().getBoolean("allow_mobile_data", false); }
    void setAllowMobileData(boolean b) { prefs().edit().putBoolean("allow_mobile_data", b).apply(); }

    /** Wi-Fi (or any unmetered network), unless the user allowed mobile data. */
    boolean networkOk() {
        ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
        NetworkCapabilities nc = cm.getNetworkCapabilities(cm.getActiveNetwork());
        if (nc == null) return false;
        return allowMobileData() || nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED);
    }

    /** Download, unpack and prepare everything. Blocking; call off the UI thread. */
    void install(Progress p) throws Exception {
        dir.mkdirs();
        File ipa = ipa();
        if (!systemDisk().exists() || !new File(dir, ".extracted").exists()) {
            if (!networkOk()) throw new IllegalStateException(
                    "Not on Wi-Fi. Connect to Wi-Fi, or allow mobile data in the Sodioid menu.");
            String[] asset = findIpa(p);
            p.onLog("image source: " + asset[0] + " (" + (Long.parseLong(asset[2]) >> 20) + " MiB)");
            long free = ctx.getFilesDir().getUsableSpace();
            long need = Long.parseLong(asset[2]) * 6;   // archive + unpacked disk + data headroom
            if (free < need) throw new IllegalStateException("Not enough free storage: need about "
                    + (need >> 30) + " GB, have " + (free >> 30) + " GB.");
            download(asset[1], Long.parseLong(asset[2]), ipa, p);
            extract(ipa, p);
            ipa.delete();
            new File(dir, ".extracted").createNewFile();
        }
        if (!dataDisk().exists()) createDataDisk(8, p);
        ensureMetadataFormatted(p);
        extractRamdisk(systemDisk(), ramdisk(false), p);
        if (magiskBoot().exists()) extractRamdiskFromBootImage(magiskBoot(), 0, ramdisk(true), p);
        new File(dir, ".complete").createNewFile();
        p.onLog("LineageOS 24 is ready to boot");
    }

    void delete() {
        deleteTree(new File(ctx.getFilesDir(), "images"));
    }

    // ---- download ----

    /** Returns {name, url, size} of the newest release's .ipa. */
    private String[] findIpa(Progress p) throws Exception {
        p.onProgress("Finding the latest LineageOS 24 release", 0, 0);
        HttpURLConnection c = (HttpURLConnection) new URL(RELEASES_API).openConnection();
        c.setRequestProperty("Accept", "application/vnd.github+json");
        c.setConnectTimeout(20000);
        c.setReadTimeout(30000);
        if (c.getResponseCode() != 200) throw new IllegalStateException("GitHub answered HTTP " + c.getResponseCode());
        String body;
        try (InputStream in = c.getInputStream()) { body = new String(readAll(in), StandardCharsets.UTF_8); }
        JSONArray rels = new JSONArray(body);
        for (int i = 0; i < rels.length(); i++) {
            JSONObject r = rels.getJSONObject(i);
            if (r.optBoolean("draft")) continue;
            JSONArray as = r.getJSONArray("assets");
            for (int k = 0; k < as.length(); k++) {
                JSONObject a = as.getJSONObject(k);
                if (a.getString("name").toLowerCase().endsWith(".ipa"))
                    return new String[] { r.getString("tag_name") + "/" + a.getString("name"),
                            a.getString("browser_download_url"), String.valueOf(a.getLong("size")) };
            }
        }
        throw new IllegalStateException("No release with an .ipa found at imxieyi/Kernarium");
    }

    private void download(String url, long size, File out, Progress p) throws Exception {
        out.getParentFile().mkdirs();
        long have = out.exists() ? out.length() : 0;
        if (have == size) return;
        if (have > size) { out.delete(); have = 0; }
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(20000);
        c.setReadTimeout(60000);
        if (have > 0) c.setRequestProperty("Range", "bytes=" + have + "-");
        int code = c.getResponseCode();
        if (code == 200 && have > 0) have = 0;     // server ignored Range: start over
        else if (code != 200 && code != 206) throw new IllegalStateException("Download failed: HTTP " + code);
        try (InputStream in = c.getInputStream();
             FileOutputStream o = new FileOutputStream(out, have > 0)) {
            byte[] b = new byte[1 << 16];
            long done = have, lastReport = 0;
            int n;
            while ((n = in.read(b)) > 0) {
                o.write(b, 0, n);
                done += n;
                if (done - lastReport > (4 << 20)) {
                    lastReport = done;
                    p.onProgress("Downloading LineageOS 24", done, size);
                    if (!networkOk()) throw new IllegalStateException(
                            "Left Wi-Fi: download paused. It resumes where it stopped next time.");
                }
            }
        }
        if (out.length() != size) throw new IllegalStateException(
                "Download incomplete (" + out.length() + " of " + size + " bytes); it will resume next time.");
    }

    // ---- unpack ----

    private void extract(File ipa, Progress p) throws Exception {
        try (ZipFile z = new ZipFile(ipa)) {
            String prefix = null;
            for (Enumeration<? extends ZipEntry> e = z.entries(); e.hasMoreElements(); ) {
                String n = e.nextElement().getName();
                if (n.endsWith("guest/system.img")) { prefix = n.substring(0, n.length() - "guest/system.img".length()); break; }
            }
            if (prefix == null) {
                List<String> big = new ArrayList<>();
                for (Enumeration<? extends ZipEntry> e = z.entries(); e.hasMoreElements(); ) {
                    ZipEntry ze = e.nextElement();
                    if (ze.getSize() > (8 << 20)) big.add(ze.getName() + " (" + (ze.getSize() >> 20) + " MiB)");
                }
                p.onLog("large files in the archive: " + big);
                throw new IllegalStateException("The archive has no guest/system.img; its layout changed.");
            }
            p.onLog("image root in archive: " + prefix);
            for (Enumeration<? extends ZipEntry> e = z.entries(); e.hasMoreElements(); ) {
                ZipEntry ze = e.nextElement();
                String n = ze.getName();
                if (ze.isDirectory() || !n.startsWith(prefix)) continue;
                String rel = n.substring(prefix.length());
                if (!(rel.startsWith("guest/") || rel.startsWith("boot/") || rel.startsWith("root/")
                        || rel.equals("release-manifest.json"))) continue;
                File dst = new File(dir, rel);
                if (!dst.getCanonicalPath().startsWith(dir.getCanonicalPath())) continue;
                dst.getParentFile().mkdirs();
                try (InputStream in = z.getInputStream(ze); OutputStream o = new FileOutputStream(dst)) {
                    byte[] b = new byte[1 << 16];
                    long done = 0, last = 0;
                    int k;
                    while ((k = in.read(b)) > 0) {
                        o.write(b, 0, k);
                        done += k;
                        if (done - last > (16 << 20)) { last = done; p.onProgress("Unpacking " + rel, done, ze.getSize()); }
                    }
                }
                p.onLog("unpacked " + rel + " (" + (dst.length() >> 20) + " MiB)");
            }
        }
    }

    // ---- data disk (GPT) ----

    void createDataDisk(int gib, Progress p) throws Exception {
        JSONObject data = null;
        try {
            JSONObject root = new JSONObject(new String(Files.readAllBytes(layout().toPath()), StandardCharsets.UTF_8));
            data = findKey(root, "data_disk");
        } catch (Exception ignored) { }
        if (data == null) data = new JSONObject(DEFAULT_DATA_DISK);
        int align = data.optInt("alignment_bytes", 1 << 20);
        long trailing = data.optLong("trailing_free_bytes", 1 << 20);
        long size = gib * GIB;
        JSONArray parts = data.getJSONArray("partitions");
        List<long[]> ranges = new ArrayList<>();
        List<JSONObject> objs = new ArrayList<>();
        for (int i = 0; i < parts.length(); i++) {
            JSONObject o = parts.getJSONObject(i);
            long start = o.getLong("start_bytes");
            long len = o.isNull("size_bytes") ? ((size - trailing - start) / align) * align : o.getLong("size_bytes");
            ranges.add(new long[] { start, len });
            objs.add(o);
        }
        File f = dataDisk();
        File tmp = new File(dir, "data.img.tmp");
        try (RandomAccessFile r = new RandomAccessFile(tmp, "rw")) {
            r.setLength(size);   // sparse
            writeGpt(r, size, parseGuid(data.optString("disk_guid", UUID.randomUUID().toString())), objs, ranges);
        }
        if (!tmp.renameTo(f)) throw new IllegalStateException("could not create the data disk");
        p.onLog("created " + gib + " GiB data disk (Android formats it on first boot)");
    }

    private static void writeGpt(RandomAccessFile r, long size, byte[] diskGuid, List<JSONObject> parts,
                                 List<long[]> ranges) throws Exception {
        final int ss = 512, nEnt = 128, entSz = 128;
        long last = size / ss - 1;
        ByteBuffer ents = ByteBuffer.allocate(nEnt * entSz).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < parts.size(); i++) {
            JSONObject o = parts.get(i);
            ents.position(i * entSz);
            ents.put(parseGuid(o.getString("type_guid")));
            ents.put(parseGuid(o.getString("unique_guid")));
            ents.putLong(ranges.get(i)[0] / ss);
            ents.putLong((ranges.get(i)[0] + ranges.get(i)[1]) / ss - 1);
            ents.putLong(0);
            byte[] name = o.getString("name").getBytes(StandardCharsets.UTF_16LE);
            ents.put(name, 0, Math.min(name.length, 72));
        }
        CRC32 ec = new CRC32();
        ec.update(ents.array());
        long entsCrc = ec.getValue();

        // protective MBR
        ByteBuffer mbr = ByteBuffer.allocate(ss).order(ByteOrder.LITTLE_ENDIAN);
        mbr.position(446);
        mbr.put((byte) 0).put((byte) 0).put((byte) 2).put((byte) 0).put((byte) 0xEE)
           .put((byte) 0xff).put((byte) 0xff).put((byte) 0xff).putInt(1)
           .putInt((int) Math.min(last, 0xffffffffL));
        mbr.position(510);
        mbr.put((byte) 0x55).put((byte) 0xAA);
        r.seek(0);
        r.write(mbr.array());

        for (int backup = 0; backup < 2; backup++) {
            long hdrLba = backup == 0 ? 1 : last;
            long altLba = backup == 0 ? last : 1;
            long entLba = backup == 0 ? 2 : last - 32;
            ByteBuffer h = ByteBuffer.allocate(ss).order(ByteOrder.LITTLE_ENDIAN);
            h.put("EFI PART".getBytes(StandardCharsets.US_ASCII));
            h.putInt(0x00010000).putInt(92).putInt(0).putInt(0);
            h.putLong(hdrLba).putLong(altLba).putLong(34).putLong(last - 33);
            h.put(diskGuid);
            h.putLong(entLba).putInt(nEnt).putInt(entSz).putInt((int) entsCrc);
            CRC32 hc = new CRC32();
            hc.update(h.array(), 0, 92);
            h.putInt(16, (int) hc.getValue());
            r.seek(entLba * ss);
            r.write(ents.array());
            r.seek(hdrLba * ss);
            r.write(h.array());
        }
    }

    /** GPT stores the first three GUID fields little-endian. */
    static byte[] parseGuid(String s) {
        UUID u = UUID.fromString(s);
        ByteBuffer b = ByteBuffer.allocate(16);
        long hi = u.getMostSignificantBits(), lo = u.getLeastSignificantBits();
        b.order(ByteOrder.LITTLE_ENDIAN).putInt((int) (hi >>> 32)).putShort((short) (hi >>> 16)).putShort((short) hi);
        b.order(ByteOrder.BIG_ENDIAN).putLong(lo);
        return b.array();
    }

    private static final String DEFAULT_DATA_DISK = "{\"alignment_bytes\":1048576,\"trailing_free_bytes\":1048576,"
            + "\"disk_guid\":\"6917c8fc-d2af-5438-8fec-68f845a8d595\",\"partitions\":["
            + "{\"name\":\"misc\",\"start_bytes\":1048576,\"size_bytes\":1048576,"
            + "\"type_guid\":\"0fc63daf-8483-4772-8e79-3d69d8477de4\",\"unique_guid\":\"0c75e9c7-83e5-5561-b210-8392111fdb97\"},"
            + "{\"name\":\"metadata\",\"start_bytes\":2097152,\"size_bytes\":16777216,"
            + "\"type_guid\":\"0fc63daf-8483-4772-8e79-3d69d8477de4\",\"unique_guid\":\"936c6b70-34c2-5de7-94cf-ea7180856311\"},"
            + "{\"name\":\"userdata\",\"start_bytes\":67108864,\"size_bytes\":null,"
            + "\"type_guid\":\"0fc63daf-8483-4772-8e79-3d69d8477de4\",\"unique_guid\":\"523abb36-1f98-5d08-92d0-31c3c8a47304\"}]}";

    /**
     * Android mounts /metadata in first-stage init before anything could
     * format it, so make sure the data disk's metadata partition holds an
     * ext4 filesystem (an empty one shipped in the APK).
     */
    void ensureMetadataFormatted(Progress p) throws Exception {
        final long start = 2L << 20;                     // metadata partition offset
        try (RandomAccessFile r = new RandomAccessFile(dataDisk(), "rw")) {
            byte[] magic = new byte[2];
            r.seek(start + 1024 + 56);
            r.readFully(magic);
            if ((magic[0] & 0xff) == 0x53 && (magic[1] & 0xff) == 0xEF) return;
            try (InputStream in = new java.util.zip.GZIPInputStream(ctx.getAssets().open("metadata.ext4.gz"))) {
                byte[] b = new byte[1 << 16];
                long off = start;
                int n;
                while ((n = in.read(b)) > 0) { r.seek(off); r.write(b, 0, n); off += n; }
            }
        }
        p.onLog("formatted the metadata partition (ext4)");
    }

    // ---- boot ramdisk ----

    /** Find init_boot in the system disk's GPT and pull out its ramdisk. */
    private void extractRamdisk(File disk, File out, Progress p) throws Exception {
        try (RandomAccessFile r = new RandomAccessFile(disk, "r")) {
            byte[] hdr = new byte[92];
            r.seek(512);
            r.readFully(hdr);
            ByteBuffer h = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN);
            if (!new String(hdr, 0, 8, StandardCharsets.US_ASCII).equals("EFI PART"))
                throw new IllegalStateException("system disk has no GPT");
            long entLba = h.getLong(72);
            int n = h.getInt(80), sz = h.getInt(84);
            byte[] e = new byte[sz];
            for (int i = 0; i < n; i++) {
                r.seek(entLba * 512 + (long) i * sz);
                r.readFully(e);
                String name = new String(e, 56, 72, StandardCharsets.UTF_16LE).replace("\0", "");
                if (name.equals("init_boot")) {
                    long first = ByteBuffer.wrap(e).order(ByteOrder.LITTLE_ENDIAN).getLong(32);
                    extractRamdiskFromBootImage(disk, first * 512, out, p);
                    return;
                }
            }
        }
        throw new IllegalStateException("system disk has no init_boot partition");
    }

    /** Android boot image v3/v4 (init_boot): 4 KiB pages, ramdisk after the kernel. */
    void extractRamdiskFromBootImage(File f, long base, File out, Progress p) throws Exception {
        try (RandomAccessFile r = new RandomAccessFile(f, "r")) {
            byte[] hb = new byte[64];
            r.seek(base);
            r.readFully(hb);
            if (!new String(hb, 0, 8, StandardCharsets.US_ASCII).equals("ANDROID!"))
                throw new IllegalStateException(f.getName() + ": not an Android boot image");
            ByteBuffer h = ByteBuffer.wrap(hb).order(ByteOrder.LITTLE_ENDIAN);
            int kernelSize = h.getInt(8), ramdiskSize = h.getInt(12), version = h.getInt(40);
            if (version < 3) throw new IllegalStateException("boot image v" + version + " is not supported");
            long off = base + 4096 + ((kernelSize + 4095L) & ~4095L);
            byte[] rd = new byte[ramdiskSize];
            r.seek(off);
            r.readFully(rd);
            try (FileOutputStream o = new FileOutputStream(out)) { o.write(rd); }
            p.onLog("boot ramdisk: " + out.getName() + " (" + (ramdiskSize >> 10) + " KiB, boot image v" + version + ")");
        }
    }

    // ---- kernel command line ----

    /** The image's own command line, adapted to Sodioid's devices. */
    List<String> kernelArgs(boolean magisk, int memMiB) throws Exception {
        String line = new String(Files.readAllBytes(cmdline().toPath()), StandardCharsets.UTF_8).trim();
        List<String> args = new ArrayList<>();
        for (String t : line.split("\\s+")) {
            if (t.isEmpty() || t.startsWith("console=") || t.startsWith("androidboot.console=")
                    || t.startsWith("panic=") || t.startsWith("8250.") || t.startsWith("virtio_snd."))
                continue;
            args.add(t);
        }
        args.add("mem=" + memMiB + "M");
        args.add("ubd0r=" + systemDisk().getAbsolutePath());
        args.add("ubd1=" + dataDisk().getAbsolutePath());
        File rd = ramdisk(magisk && ramdisk(true).exists());
        args.add("initrd=" + rd.getAbsolutePath());
        return args;
    }

    // ---- helpers ----

    private static JSONObject findKey(JSONObject o, String key) {
        if (o.has(key) && o.opt(key) instanceof JSONObject) return o.optJSONObject(key);
        for (java.util.Iterator<String> it = o.keys(); it.hasNext(); ) {
            Object v = o.opt(it.next());
            if (v instanceof JSONObject) {
                JSONObject r = findKey((JSONObject) v, key);
                if (r != null) return r;
            }
        }
        return null;
    }

    private static byte[] readAll(InputStream in) throws Exception {
        java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[65536];
        int n;
        while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
        return b.toByteArray();
    }

    private static void deleteTree(File f) {
        File[] c = f.listFiles();
        if (c != null) for (File x : c) deleteTree(x);
        f.delete();
    }
}
