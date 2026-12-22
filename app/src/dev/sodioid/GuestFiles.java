package dev.sodioid;

import android.database.Cursor;
import android.database.MatrixCursor;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.provider.DocumentsContract.Root;
import android.provider.DocumentsProvider;
import android.webkit.MimeTypeMap;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/** The guest's storage as "Sodioid" in the phone's Files app. Documents are named by their guest path. */
public class GuestFiles extends DocumentsProvider {
    static final String AUTHORITY = "dev.sodioid.files";
    private static final String TOP = "/sdcard";
    private static final long SEEKABLE_MAX = 256L << 20;
    private static final String[] ROOT = {Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID, Root.COLUMN_TITLE,
            Root.COLUMN_SUMMARY, Root.COLUMN_FLAGS, Root.COLUMN_ICON};
    private static final String[] DOC = {Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS};

    @Override public boolean onCreate() { return true; }

    /** Only paths inside the guest's shared storage. */
    private static String path(String id) throws FileNotFoundException {
        if (id == null || !(id.equals(TOP) || id.startsWith(TOP + "/")) || ("/" + id + "/").contains("/../")
                || id.indexOf('\n') >= 0 || id.indexOf('\0') >= 0) throw new FileNotFoundException("bad path");
        return id;
    }

    private static String child(String parent, String name) throws FileNotFoundException {
        if (name == null || name.isEmpty() || name.contains("/") || name.equals("..") || name.equals("."))
            throw new FileNotFoundException("bad name");
        return path(path(parent) + "/" + name);
    }

    private static String shell(String cmd) throws FileNotFoundException {
        try { return Adb.shell(cmd); }
        catch (IOException e) { throw new FileNotFoundException("Start the VM first (" + e.getMessage() + ")"); }
    }

    private static void check(String cmd) throws FileNotFoundException {
        String r = shell(cmd + " && echo __ok");
        if (!r.endsWith("__ok")) throw new FileNotFoundException(r);
    }

    private static boolean exists(String p) throws FileNotFoundException {
        return shell("[ -e " + Adb.quote(p) + " ] && echo y").equals("y");
    }

    @Override public Cursor queryRoots(String[] projection) {
        MatrixCursor c = new MatrixCursor(projection != null ? projection : ROOT);
        c.newRow().add(Root.COLUMN_ROOT_ID, "guest").add(Root.COLUMN_DOCUMENT_ID, TOP)
                .add(Root.COLUMN_TITLE, "Sodioid").add(Root.COLUMN_SUMMARY, "Files in the VM")
                .add(Root.COLUMN_FLAGS, Root.FLAG_SUPPORTS_CREATE | Root.FLAG_SUPPORTS_IS_CHILD)
                .add(Root.COLUMN_ICON, R.drawable.ic_launcher);
        return c;
    }

    private static String mime(String name) {
        int dot = name.lastIndexOf('.');
        String m = dot < 0 ? null : MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substring(dot + 1).toLowerCase());
        return m != null ? m : "application/octet-stream";
    }

    /** One line of stat -c '%F|%s|%Y|%n'. */
    private static void row(MatrixCursor c, String id, String line) {
        String[] f = line.split("\\|", 4);
        if (f.length != 4) return;
        boolean dir = f[0].equals("directory");
        String name = id.equals(TOP) ? "Sodioid" : id.substring(id.lastIndexOf('/') + 1);
        int flags = id.equals(TOP) ? 0 : Document.FLAG_SUPPORTS_DELETE | Document.FLAG_SUPPORTS_RENAME;
        flags |= dir ? Document.FLAG_DIR_SUPPORTS_CREATE : Document.FLAG_SUPPORTS_WRITE;
        try {
            c.newRow().add(Document.COLUMN_DOCUMENT_ID, id).add(Document.COLUMN_DISPLAY_NAME, name)
                    .add(Document.COLUMN_MIME_TYPE, dir ? Document.MIME_TYPE_DIR : mime(name))
                    .add(Document.COLUMN_SIZE, dir ? null : Long.parseLong(f[1]))
                    .add(Document.COLUMN_LAST_MODIFIED, Long.parseLong(f[2]) * 1000).add(Document.COLUMN_FLAGS, flags);
        } catch (NumberFormatException ignored) { }
    }

    @Override public Cursor queryDocument(String id, String[] projection) throws FileNotFoundException {
        MatrixCursor c = new MatrixCursor(projection != null ? projection : DOC);
        if (id.equals(TOP)) { row(c, TOP, "directory|0|0|" + TOP); return c; }
        String r = shell("stat -L -c '%F|%s|%Y|%n' " + Adb.quote(path(id)));
        if (!r.contains("|")) throw new FileNotFoundException(r);
        row(c, id, r);
        return c;
    }

    @Override public Cursor queryChildDocuments(String parent, String[] projection, String sort) throws FileNotFoundException {
        MatrixCursor c = new MatrixCursor(projection != null ? projection : DOC);
        String p = path(parent);
        String r;
        try {
            r = Adb.shell("cd " + Adb.quote(p) + " && find . -mindepth 1 -maxdepth 1 -exec stat -L -c '%F|%s|%Y|%n' {} +");
        } catch (IOException e) {
            android.os.Bundle b = new android.os.Bundle();
            b.putString(DocumentsContract.EXTRA_INFO, "Open Sodioid and wait for Android to start, then come back.");
            c.setExtras(b);
            return c;
        }
        for (String l : r.split("\n")) {
            int at = l.indexOf("|./");
            if (at > 0) row(c, p + "/" + l.substring(at + 3), l);
        }
        c.setNotificationUri(getContext().getContentResolver(), DocumentsContract.buildChildDocumentsUri(AUTHORITY, parent));
        return c;
    }

    @Override public boolean isChildDocument(String parent, String id) { return id.startsWith(parent + "/"); }

    @Override public ParcelFileDescriptor openDocument(String id, String mode, CancellationSignal signal) throws FileNotFoundException {
        String p = path(id);
        try {
            if (mode.contains("w")) {
                if (mode.contains("r")) throw new FileNotFoundException("open for reading and writing isn't supported");
                ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createReliablePipe();
                new Thread(() -> upload(pipe[0], p, mode.contains("a")), "guest-upload").start();
                return pipe[1];
            }
            String size = shell("stat -L -c %s " + Adb.quote(p));
            if (size.matches("\\d{1,18}") && Long.parseLong(size) <= SEEKABLE_MAX) {
                // Viewers want to seek: hand out a private copy that vanishes when closed
                File tmp = File.createTempFile("guest", null, getContext().getCacheDir());
                try (Adb.Stream s = Adb.get().exec("cat " + Adb.quote(p)); FileOutputStream o = new FileOutputStream(tmp)) {
                    copy(s.in, o, signal);
                }
                ParcelFileDescriptor fd = ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY);
                tmp.delete();
                if (fd.getStatSize() != Long.parseLong(size)) { fd.close(); throw new FileNotFoundException("the copy was cut short"); }
                return fd;
            }
            ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createReliablePipe();
            new Thread(() -> {
                try (Adb.Stream s = Adb.get().exec("cat " + Adb.quote(p));
                     OutputStream o = new ParcelFileDescriptor.AutoCloseOutputStream(pipe[1])) {
                    copy(s.in, o, signal);
                } catch (IOException e) {
                    try { pipe[1].closeWithError(String.valueOf(e.getMessage())); } catch (IOException ignored) { }
                }
            }, "guest-download").start();
            return pipe[0];
        } catch (FileNotFoundException e) {
            throw e;
        } catch (IOException e) {
            throw new FileNotFoundException(e.getMessage());
        }
    }

    private static void copy(InputStream in, OutputStream out, CancellationSignal signal) throws IOException {
        byte[] b = new byte[65536];
        for (int n; (n = in.read(b)) > 0; ) {
            if (signal != null && signal.isCanceled()) throw new IOException("cancelled");
            out.write(b, 0, n);
        }
    }

    /** exec: has no end-of-input, so the guest is told the size first; the data waits in a file here. */
    private void upload(ParcelFileDescriptor from, String p, boolean append) {
        File tmp = null;
        try {
            tmp = File.createTempFile("upload", null, getContext().getCacheDir());
            try (InputStream in = new ParcelFileDescriptor.AutoCloseInputStream(from);
                 FileOutputStream o = new FileOutputStream(tmp)) {
                copy(in, o, null);
                from.checkError();
            }
            put(tmp, p, append);
        } catch (IOException e) {
            android.util.Log.e("sodioid", "saving " + p + " in the VM failed", e);
        } finally {
            if (tmp != null) tmp.delete();
        }
        changed(p);
    }

    static void put(File from, String p, boolean append) throws IOException {
        String q = Adb.quote(p);
        try (Adb.Stream s = Adb.get().exec("head -c " + from.length() + (append ? " >> " : " > ") + q + " && echo __ok");
             InputStream in = new java.io.FileInputStream(from)) {
            byte[] b = new byte[65536];
            for (int n; (n = in.read(b)) > 0; ) s.write(b, n);
            byte[] r = new byte[64];
            int n = s.in.read(r);
            if (n <= 0 || !new String(r, 0, n).startsWith("__ok")) throw new IOException("the VM couldn't write the file");
        }
    }

    private void changed(String p) {
        int slash = p.lastIndexOf('/');
        if (slash > 0) getContext().getContentResolver().notifyChange(
                DocumentsContract.buildChildDocumentsUri(AUTHORITY, p.substring(0, slash)), null);
    }

    @Override public String createDocument(String parent, String type, String name) throws FileNotFoundException {
        String p = child(parent, name);
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name, ext = dot > 0 ? name.substring(dot) : "";
        for (int i = 1; exists(p) && i < 100; i++) p = child(parent, base + " (" + i + ")" + ext);
        check((Document.MIME_TYPE_DIR.equals(type) ? "mkdir " : "touch ") + Adb.quote(p));
        changed(p);
        return p;
    }

    @Override public void deleteDocument(String id) throws FileNotFoundException {
        if (path(id).equals(TOP)) throw new FileNotFoundException("can't delete the whole storage");
        check("rm -rf " + Adb.quote(id));
        revokeDocumentPermission(id);
        changed(id);
    }

    @Override public String renameDocument(String id, String name) throws FileNotFoundException {
        if (path(id).equals(TOP)) throw new FileNotFoundException("can't rename the storage");
        String to = child(id.substring(0, id.lastIndexOf('/')), name);
        if (exists(to)) throw new FileNotFoundException(name + " already exists");
        check("mv " + Adb.quote(id) + " " + Adb.quote(to));
        changed(to);
        return to;
    }
}
