package dev.sodioid;

import android.content.Context;
import android.content.res.AssetManager;
import android.os.Build;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Runs the Sodioid kernel (User-Mode Linux for arm64) as a child process.
 * The kernel and its guest stub ship as native libraries because that is the
 * only place Android lets an app execute files from.
 */
public final class Engine {
    public interface Listener {
        void onLine(String line);
        void onExit(int code, String diagnosis);
    }

    private static Engine instance;

    public static synchronized Engine get(Context c) {
        if (instance == null) instance = new Engine(c.getApplicationContext());
        return instance;
    }

    private final Context ctx;
    private final StringBuilder log = new StringBuilder();
    private final List<Listener> listeners = new ArrayList<>();
    private final List<String> diag = new ArrayList<>();
    private Process proc;
    private boolean running;
    private Integer exitCode;
    private FileOutputStream logFile;

    private Engine(Context c) { ctx = c; }

    public synchronized boolean isRunning() { return running; }
    public synchronized String logText() { return log.toString(); }
    public synchronized Integer exitCode() { return exitCode; }
    public File logPath() { return new File(ctx.getExternalFilesDir(null), "sodioid-boot.log"); }

    public synchronized void addListener(Listener l) { listeners.add(l); }
    public synchronized void removeListener(Listener l) { listeners.remove(l); }

    public synchronized void start() {
        if (running) return;
        log.setLength(0);
        diag.clear();
        exitCode = null;
        running = true;
        try { logFile = new FileOutputStream(logPath()); } catch (Exception e) { logFile = null; }

        emit("== Sodioid " + BuildInfo.VERSION + " on " + Build.MANUFACTURER + " " + Build.MODEL
                + ", Android " + Build.VERSION.RELEASE + " ==");
        new Thread(this::run, "sodioid-engine").start();
    }

    public void stop() {
        Process p;
        synchronized (this) { p = proc; }
        if (p != null) p.destroy();
    }

    private void run() {
        String libs = ctx.getApplicationInfo().nativeLibraryDir;
        File kernel = new File(libs, "libkernel.so");
        File stub = new File(libs, "libumlstub.so");
        File guest = new File(ctx.getFilesDir(), "guest.cpio");
        File umlDir = new File(ctx.getCacheDir(), "uml");
        int code = -1;
        try {
            copyAsset("guest.cpio", guest);
            umlDir.mkdirs();
            if (!kernel.exists()) throw new IllegalStateException("kernel missing: " + kernel);
            if (!stub.exists()) throw new IllegalStateException("stub missing: " + stub);

            List<String> cmd = new ArrayList<>();
            cmd.add(kernel.getAbsolutePath());
            cmd.add("mem=1024M");
            cmd.add("seccomp=on");
            cmd.add("stub_exe=" + stub.getAbsolutePath());
            cmd.add("uml_dir=" + umlDir.getAbsolutePath());
            cmd.add("initrd=" + guest.getAbsolutePath());
            cmd.add("rdinit=/init");
            cmd.add("con0=fd:0,fd:1");
            emit("$ " + String.join(" ", cmd));

            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true);
            pb.environment().put("TMPDIR", umlDir.getAbsolutePath());
            pb.environment().put("HOME", ctx.getFilesDir().getAbsolutePath());
            Process p = pb.start();
            synchronized (this) { proc = p; }
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                String line;
                while ((line = r.readLine()) != null) {
                    emit(line);
                    scan(line);
                }
            }
            code = p.waitFor();
        } catch (Throwable t) {
            emit("ENGINE ERROR: " + t);
            diag.add("The app could not start the kernel process: " + t.getMessage()
                    + ". Android may be blocking execution from the app's library folder.");
        }
        String d = diagnose(code);
        emit("== kernel exited with code " + code + " ==");
        if (!d.isEmpty()) emit("== diagnosis ==\n" + d);
        List<Listener> ls;
        synchronized (this) {
            running = false;
            exitCode = code;
            proc = null;
            ls = new ArrayList<>(listeners);
        }
        try { if (logFile != null) logFile.close(); } catch (Exception ignored) { }
        for (Listener l : ls) l.onExit(code, d);
    }

    /** Recognise known failure lines and keep a plain-language explanation. */
    private void scan(String l) {
        if (l.contains("killed by signal 31"))
            note("A guest helper process was killed by SIGSYS: Android's app syscall filter blocked "
                    + "a system call the engine uses. The log line above it shows which process.");
        else if (l.contains("killed by signal 11"))
            note("A guest helper process crashed (SIGSEGV) inside the engine's stub code.");
        else if (l.contains("killed by signal 9"))
            note("A guest helper process was killed (SIGKILL), possibly by Android's low-memory killer.");
        else if (l.contains("seccomp filters can be installed...") && !l.endsWith("OK"))
            note("The phone refused the seccomp trap the engine needs to run guest code natively.");
        else if (l.contains("Checking PROT_EXEC mmap") && !l.endsWith("OK"))
            note("Android refused executable guest memory (memfd PROT_EXEC).");
        else if (l.contains("Kernel panic"))
            note("The guest kernel panicked: " + l.substring(l.indexOf("Kernel panic")));
        else if (l.contains("Could not open stub executable"))
            note("The guest stub executable is missing from the APK's native libraries.");
        else if (l.contains("[guest] RESULT: ALL PASS"))
            note("Guest self-test passed: Linux userspace runs natively on this phone.");
        else if (l.contains("[guest] RESULT: FAIL"))
            note("Guest self-test had failures; see the [guest] lines.");
    }

    private void note(String s) { if (!diag.contains(s)) diag.add(s); }

    private String diagnose(int code) {
        StringBuilder sb = new StringBuilder();
        for (String s : diag) sb.append("- ").append(s).append('\n');
        if (diag.isEmpty() && code != 0)
            sb.append("- The kernel stopped with code ").append(code)
              .append(code > 128 ? " (signal " + (code - 128) + ")" : "")
              .append(" and no known error was recognised. Copy the log and send it.\n");
        return sb.toString().trim();
    }

    private void emit(String line) {
        List<Listener> ls;
        synchronized (this) {
            log.append(line).append('\n');
            ls = new ArrayList<>(listeners);
        }
        try { if (logFile != null) { logFile.write((line + "\n").getBytes()); logFile.flush(); } }
        catch (Exception ignored) { }
        android.util.Log.i("Sodioid", line);
        for (Listener l : ls) l.onLine(line);
    }

    private void copyAsset(String name, File dst) throws Exception {
        AssetManager am = ctx.getAssets();
        try (InputStream in = am.open(name); OutputStream out = new FileOutputStream(dst)) {
            byte[] b = new byte[65536];
            int n;
            while ((n = in.read(b)) > 0) out.write(b, 0, n);
        }
    }
}
