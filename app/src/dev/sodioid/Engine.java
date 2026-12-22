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
    private volatile long lastLine;
    private boolean androidMode;

    private Engine(Context c) { ctx = c; }

    public synchronized boolean isRunning() { return running; }
    public synchronized String logText() { return log.toString(); }
    public synchronized Integer exitCode() { return exitCode; }
    public File logPath() { return new File(ctx.getExternalFilesDir(null), "sodioid-boot.log"); }

    /**
     * What to send when something goes wrong, small enough to paste: the
     * header, the diagnosis so far, and the end of the log (where the boot
     * stopped). Overlong lines such as the kernel command line are trimmed.
     */
    public synchronized String shortLog() {
        String all = log.toString();
        StringBuilder sb = new StringBuilder();
        int nl = all.indexOf('\n');
        sb.append(nl > 0 ? all.substring(0, nl) : "").append('\n');
        if (!diag.isEmpty()) {
            sb.append("== diagnosis so far ==\n");
            for (String d : diag) sb.append("- ").append(d).append('\n');
        }
        StringBuilder link = new StringBuilder();
        for (String line : all.split("\n")) if (line.startsWith("link: ") && link.length() < 12000)
            link.append(line, 0, Math.min(line.length(), 3000)).append('\n');
        if (link.length() > 0) sb.append("== what Android answered ==\n").append(link);
        all = squeeze(all);
        final int tail = 24000;
        String end = all.length() > tail ? all.substring(all.length() - tail) : all;
        int cut = end.indexOf('\n');
        if (all.length() > tail && cut >= 0) end = end.substring(cut + 1);
        sb.append(all.length() > tail ? "== last part of the log ==\n" : "== log ==\n");
        for (String line : end.split("\n", -1)) {
            if (line.length() > 300) line = line.substring(0, 300) + "…";
            sb.append(line).append('\n');
        }
        return sb.toString();
    }

    /** Drops routine boot chatter and repeats so the short log keeps what matters. */
    private static String squeeze(String all) {
        StringBuilder out = new StringBuilder();
        java.util.HashMap<String, Integer> seen = new java.util.HashMap<>();
        int dropped = 0;
        for (String line : all.split("\n", -1)) {
            String body = line.replaceFirst("^\\[[ 0-9.]+\\]\\[ *T[0-9]+\\] ", "");
            boolean noise = body.startsWith("init: Parsing file") || body.contains("Found pre-installed APEX")
                    || body.startsWith("libprocessgroup: Created cgroup") || body.startsWith("libprocessgroup: Removed cgroup")
                    || body.startsWith("libprocessgroup: Removing ") || body.matches("init\\(1 init\\) syscall (52|167) .*")
                    || body.matches("(loop[0-9]+: detected capacity|erofs \\(device loop).*")
                    || body.matches("(audit: )?type=13(00|27|20|09) audit.*") || body.startsWith("selinux: \t\t/");
            if (noise) { dropped++; continue; }
            // collapse repeats that differ only in numbers (timestamps, pids, serials)
            String key = body.replaceAll("[0-9]+", "#");
            int n = seen.merge(key, 1, Integer::sum);
            if (n == 4) out.append("   (repeats of the line above are left out)\n");
            if (n > 3) { dropped++; continue; }
            out.append(line).append('\n');
        }
        if (dropped > 0) out.append("(").append(dropped).append(" routine or repeated lines left out; the full log has them)\n");
        return out.toString();
    }

    public synchronized void addListener(Listener l) { listeners.add(l); }
    public synchronized void removeListener(Listener l) { listeners.remove(l); }

    /** Boot LineageOS if its image is installed, otherwise the engine self-test. */
    public synchronized void start() { start(new ImageStore(ctx).installed()); }

    public synchronized boolean isAndroid() { return androidMode; }

    /** Android's own frames (not the kernel's console) are on the screen. */
    private volatile boolean drawing;
    public boolean guestDrawing() { return drawing; }
    private volatile boolean booted;
    /** Android said it finished starting. */
    public boolean guestBooted() { return booted; }

    public synchronized void start(boolean bootAndroid) {
        if (running) return;
        androidMode = bootAndroid;
        drawing = false;
        booted = false;
        log.setLength(0);
        diag.clear();
        gpuCtxSeen = false;
        exitCode = null;
        running = true;
        try { logFile = new FileOutputStream(logPath()); } catch (Exception e) { logFile = null; }

        emit("== Sodioid " + BuildInfo.VERSION + " on " + Build.MANUFACTURER + " " + Build.MODEL
                + ", Android " + Build.VERSION.RELEASE + " ==");
        new Thread(this::run, "sodioid-engine").start();
    }

    public void stop() {
        final Process p;
        synchronized (this) { p = proc; }
        if (p == null) return;
        p.destroy();
        // Asked to end while its devices go away, the kernel can get stuck complaining for ever
        new Thread(() -> {
            try { Thread.sleep(2000); } catch (InterruptedException ignored) { }
            long pid = pidOf(p);
            if (p.isAlive() && pid > 0) android.os.Process.killProcess((int) pid);
        }, "sodioid-stop").start();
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

            // GPU device: the kernel connects to this socket (virtio id 16).
            File gpuSock = new File(ctx.getCacheDir(), "gpu.sock");
            android.graphics.Point size = displaySize();
            guestDisplay = size;
            // 3D crash guard: if the last 3D start never reported success, the
            // app died in it. After a crash in Mesa Zink use Android's GLES;
            // after a crash in that too, use 2D.
            android.content.SharedPreferences pr = ctx.getSharedPreferences("sodioid", Context.MODE_PRIVATE);
            boolean pending = pr.getBoolean("gpu3d_pending", false);
            String last = pr.getString("gpu3d_try", "mesa");
            String mode = !pending ? "mesa" : last.equals("mesa") ? "gles" : "2d";
            boolean allow3d = !mode.equals("2d");
            if (pending) {
                emit("gpu: the previous " + last + " 3D start crashed the app; using " + mode + " this time");
                note("The GPU renderer (" + last + ") crashed the app on its last start, so this boot uses "
                        + (mode.equals("gles") ? "Android's GLES instead" : "2D") + ". The [gpu] 'last run' lines say where it crashed.");
            }
            try {
                if (mode.equals("gles")) android.system.Os.setenv("SODIOID_GPU_GLES", "1", true);
                else android.system.Os.unsetenv("SODIOID_GPU_GLES");
            } catch (Exception ignored) { }
            pr.edit().putBoolean("gpu3d_pending", allow3d).putString("gpu3d_try", mode).commit();
            try {
                android.util.DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
                int wmm = Math.round(size.x / dm.xdpi * 25.4f), hmm = Math.round(size.y / dm.ydpi * 25.4f);
                android.system.Os.setenv("SODIOID_DISPLAY_MM", wmm + "," + hmm, true);
                emit("gpu: screen " + size.x + "x" + size.y + ", " + wmm + "x" + hmm + " mm, density " + dm.densityDpi);
            } catch (Exception ignored) { }
            int g = Gpu.nativeStart(this, gpuSock.getAbsolutePath(), size.x, size.y, allow3d);
            emit("gpu: backend " + (g == 0 ? "listening, display " + size.x + "x" + size.y : "failed: " + g));

            File touchSock = new File(ctx.getCacheDir(), "touch.sock");
            File keySock = new File(ctx.getCacheDir(), "keys.sock");
            int in = Gpu.nativeStartInput(touchSock.getAbsolutePath(), keySock.getAbsolutePath());
            if (in != 0) emit("input: touchscreen failed: " + in);

            File vsock = new File(ctx.getCacheDir(), "vsock.sock");
            int vs = androidMode ? Gpu.nativeStartVsock(vsock.getAbsolutePath()) : -1;
            if (androidMode && vs != 0) emit("vsock: failed: " + vs);

            File netSock = new File(ctx.getCacheDir(), "net.sock");
            int net = androidMode ? Gpu.nativeStartNet(netSock.getAbsolutePath()) : -1;
            if (androidMode && net != 0) emit("net: failed: " + net);

            List<String> cmd = new ArrayList<>();
            cmd.add(kernel.getAbsolutePath());
            if (androidMode) {
                // LineageOS 24: the image's own boot line plus our disks/memory.
                ImageStore store = new ImageStore(ctx);
                store.ensureMetadataFormatted(new ImageStore.Progress() {
                    @Override public void onProgress(String what, long done, long total) { }
                    @Override public void onLog(String line) { emit(line); }
                });
                cmd.addAll(store.kernelArgs(false, guestMemMiB()));
                // log init's failing system calls (why the linker/init stops)
                cmd.add("syscall_errors=60");
                // Android reads ro.sf.lcd_density from this (the image copies it at early-init)
                cmd.add("androidboot.lcd_density=" + ctx.getResources().getDisplayMetrics().densityDpi);
                String[] e = edges;
                if (e != null) cmd.add("androidboot.kernarium.edges=1/" + size.x + "x" + size.y + "/" + e[0]
                        + "/-/" + e[1] + "/" + e[2] + "/" + e[3]);
                // The app manages Android through adb on the private channel; nothing else can reach it
                cmd.add("androidboot.kernarium.adb_auth=0");
                cmd.add("androidboot.kernarium.adb_tcp=0");
            } else {
                cmd.add("mem=1024M");
                cmd.add("initrd=" + guest.getAbsolutePath());
                cmd.add("rdinit=/init");
                cmd.add("loglevel=8");
            }
            cmd.add("ncpus=" + cpus());
            cmd.add("seccomp=on");
            cmd.add("stub_exe=" + stub.getAbsolutePath());
            cmd.add("uml_dir=" + umlDir.getAbsolutePath());
            cmd.add("con0=fd:0,fd:1");
            // The GPU has to be the first virtio device: the image's SELinux policy labels
            // virtio-uml.0 as the GPU, and only that label lets SurfaceFlinger use it.
            if (g == 0) cmd.add("virtio_uml.device=" + gpuSock.getAbsolutePath() + ":16");
            if (in == 0) {
                cmd.add("virtio_uml.device=" + touchSock.getAbsolutePath() + ":18");
                cmd.add("virtio_uml.device=" + keySock.getAbsolutePath() + ":18");
            }
            if (vs == 0) cmd.add("virtio_uml.device=" + vsock.getAbsolutePath() + ":19");
            if (net == 0) cmd.add("virtio_uml.device=" + netSock.getAbsolutePath() + ":1");
            cmd.add("earlyprintk");
            emit("$ " + String.join(" ", cmd));

            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true);
            pb.environment().put("TMPDIR", umlDir.getAbsolutePath());
            pb.environment().put("HOME", ctx.getFilesDir().getAbsolutePath());
            // A guest reboot exits (code 99) instead of re-executing in place.
            pb.environment().put("UML_REBOOT_EXIT", "1");
            Process p = pb.start();
            if (androidMode) VmService.start(ctx);
            synchronized (this) { proc = p; }
            startWatchdog(p);
            if (androidMode && vs == 0) {
                GuestLink l = new GuestLink(ctx, this::emit);
                if (edges != null) l.setEdges(edgesBody(edges));
                l.start();
                link = l;
            }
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
        GuestLink old = link;
        link = null;
        if (old != null) old.stop();
        VmService.stop(ctx);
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

    /** Log lines from the native GPU backend. */
    @SuppressWarnings("unused")
    private volatile String[] edges;
    private volatile GuestLink link;

    /** The shape of the screen the guest is shown on (UiUtil.edges); null leaves it as it was. */
    public void setEdges(String[] e) {
        if (e == null) return;
        edges = e;
        GuestLink l = link;
        if (l != null) l.setEdges(edgesBody(e));
    }

    private static String edgesBody(String[] e) {
        return "top=" + e[0] + " bottom=- rt=" + e[1] + " rb=" + e[2] + " pad=" + e[3];
    }

    /** The phone was folded shut or opened. */
    public void folded(boolean closed) {
        GuestLink l = link;
        if (l != null) l.folded(closed);
    }

    void onGpuLog(String line) {
        if (line.startsWith("scanout 0 -> blob")) drawing = true;
        if (line.startsWith("3D: ") || line.startsWith("3D disabled") || line.contains("3D disabled"))
            ctx.getSharedPreferences("sodioid", Context.MODE_PRIVATE).edit().putBoolean("gpu3d_pending", false).apply();
        if (line.startsWith("virglrenderer init failed")) {
            // treat like a crash: the next start uses the other renderer
            ctx.getSharedPreferences("sodioid", Context.MODE_PRIVATE).edit().putBoolean("gpu3d_pending", true).apply();
            note("GPU renderer failed to start (" + line + "); the next start tries Android's GLES instead.");
        }
        if (line.startsWith("Mesa check") || line.startsWith("Mesa GL:")) note("GPU: " + line);
        if (line.startsWith("3D: virglrenderer up")) note("GPU 3D renderer started: " + line.substring(4));
        if (line.startsWith("context ") && line.contains("created") && !gpuCtxSeen) {
            gpuCtxSeen = true;
            note("Android started using the GPU (" + line + ").");
        }
        emit("[gpu] " + line);
        scan("[gpu] " + line);
    }

    /** RAM for the guest: 4 GiB on phones with 12 GB or more, else 3 GiB. */
    private int guestMemMiB() {
        android.app.ActivityManager am = (android.app.ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
        android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
        am.getMemoryInfo(mi);
        return mi.totalMem >= (11L << 30) ? 4096 : 3072;
    }

    private volatile android.graphics.Point guestDisplay;
    public android.graphics.Point guestSize() { return guestDisplay; }

    /** Virtual CPUs: leave two of the phone's cores to the display and the GPU translator. */
    private int cpus() {
        int set = ctx.getSharedPreferences("sodioid", Context.MODE_PRIVATE).getInt("cpus", 0);
        return set > 0 ? set : Math.max(1, Math.min(8, Runtime.getRuntime().availableProcessors() - 2));
    }

    private android.graphics.Point displaySize() {
        android.graphics.Point p = new android.graphics.Point();
        android.hardware.display.DisplayManager dm =
                (android.hardware.display.DisplayManager) ctx.getSystemService(Context.DISPLAY_SERVICE);
        dm.getDisplay(android.view.Display.DEFAULT_DISPLAY).getRealSize(p);
        // portrait, guest framebuffer must be a multiple of 8 wide
        int w = Math.min(p.x, p.y) & ~7, h = Math.max(p.x, p.y);
        return new android.graphics.Point(w, h);
    }

    /** Recognise known failure lines and keep a plain-language explanation. */
    private void scan(String l) {
        int ii = l.indexOf(" init: ");
        if (ii >= 0 && !l.contains("InitFatalReboot") && !l.contains("init:   #") && !l.contains("Reboot ending"))
            lastInit = l.substring(ii + 1).trim();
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
        else if (l.contains("[gpu] kernel connected"))
            note("The guest's virtual GPU connected to the app's GPU backend.");
        else if (l.contains("reboot: Restarting system with command"))
            note("Android asked to reboot (" + l.substring(l.indexOf("command")).replace("command ", "") + "). "
                    + "The init: lines just before say why.");
        else if (l.contains("Got shutdown_command"))
            note("Android started shutting down: " + l.substring(l.indexOf("Got shutdown_command")));
        else if (l.contains("Unknown subsys name"))
            note("The kernel lacks a cgroup controller Android needs: " + l.trim());
        else if (l.contains("a32: ") && l.contains("32-bit ARM"))
            note("Android tried to run a 32-bit ARM program; this CPU has no 32-bit mode, so its 64-bit "
                    + "twin (or a no-op) ran instead. 32-bit-only apps can't run on this phone.");
        else if (l.contains("InitFatalReboot") && lastInit != null)
            note("Android init hit a fatal error and rebooted. Last init message: " + lastInit);
        else if (l.contains("init: starting service 'zygote'"))
            note("Android started zygote (the app runtime).");
        else if (l.contains("init: starting service 'surfaceflinger'"))
            note("Android started SurfaceFlinger (the display system).");
        else if (l.contains("sys.boot_completed=1"))
        {
            booted = true;
            note("Android FINISHED BOOTING (sys.boot_completed=1).");
        }
        else if (l.contains("[gpu] Mesa") || l.contains("[gpu] EGL init failed") || l.contains("[gpu] last run:") || l.contains("[gpu] GL as libepoxy"))
            note("GPU: " + l.substring(l.indexOf("[gpu]") + 6).trim());
        else if (l.contains("[gpu] virgl:") && l.contains("context error reported"))
            note("The GPU translator reported GL errors for an app's renderer (first: " + l.substring(l.indexOf("virgl:")).trim() + ").");
        else if (l.contains("[gpu] scanout 0 ->"))
            note("Android chose a picture for the screen: " + l.substring(l.indexOf("scanout")).trim());
        else if (l.contains("init: Service '") && l.contains("received SIGSEGV"))
            note("Android services are crashing (SIGSEGV), e.g. " + l.substring(l.indexOf("Service '")).trim());
        else if ((l.contains("NetBpfLoad") || l.contains("netbpfload") || l.contains("bpfloader")) && (l.contains("rror") || l.contains("fail") || l.contains("FAIL")))
            note("Android's BPF network-filter loader failed: " + l.trim());
        else if (l.contains("kernarium_net_setup") && l.contains("did not appear"))
            note("The guest has no network card yet (eth0), so networking is skipped for now.");
        else if (l.contains("logcat F ") || l.contains("FATAL EXCEPTION") || l.contains("logcat E AndroidRuntime"))
            note("Android app/framework error: " + l.substring(l.indexOf("logcat")).trim());
        else if (l.contains("[gpu] scanout blob "))
            note("Display: " + l.substring(l.indexOf("scanout blob")).trim());
        else if (l.contains("[gpu] frame "))
            note("Display: " + l.substring(l.indexOf("frame ")).trim());
        else if (l.contains("logcat ") && (l.contains(" E SurfaceFlinger") || l.contains(" F SurfaceFlinger")
                || l.contains("hwc") || l.contains("drmhwc") || l.contains("DrmDisplay") || l.contains("composer")))
            note("Display service: " + l.substring(l.indexOf("logcat")).trim());
        else if (l.contains("Attempted to kill init"))
            note("Android's init process exited, which stops the whole guest. The init: lines above say why.");
        else if (l.contains("init: ") && (l.contains("Failed to mount") || l.contains("first stage mount")
                || l.contains("Failed to load SELinux") || l.contains("Failed to")))
            note("Android init reported: " + l.substring(l.indexOf("init: ")));
        else if (l.contains("VFS: Cannot open root") || l.contains("Failed to initialize ubd"))
            note("A guest disk could not be opened: " + l.trim());
        else if (l.contains("init: init first stage started"))
            note("Android's first-stage init started (the image's boot ramdisk works).");
        else if (l.contains("init: Loading SELinux policy"))
            note("Android loaded its SELinux security policy.");
        else if (l.contains("init: init second stage started"))
            note("Android's second-stage init started: system partitions mounted and SELinux loaded.");
        else if (l.contains("[guest] RESULT: ALL PASS"))
            note("Guest self-test passed: Linux userspace runs natively on this phone.");
        else if (l.contains("[guest] RESULT: FAIL"))
            note("Guest self-test had failures; see the [guest] lines.");
    }

    private String lastInit;
    private boolean gpuCtxSeen;
    private void note(String s) { if (!diag.contains(s)) diag.add(s); }

    private String diagnose(int code) {
        StringBuilder sb = new StringBuilder();
        for (String s : diag) sb.append("- ").append(s).append('\n');
        if (code == 99)
            sb.append("- The guest rebooted itself (kernel exit code 99).\n");
        if (diag.isEmpty() && code != 0 && code != 99)
            sb.append("- The kernel stopped with code ").append(code)
              .append(code > 128 ? " (signal " + (code - 128) + ")" : "")
              .append(" and no known error was recognised. Copy the log and send it.\n");
        return sb.toString().trim();
    }

    private void emit(String line) {
        lastLine = System.currentTimeMillis();
        List<Listener> ls;
        synchronized (this) {
            log.append(line).append('\n');
            // bound memory: keep the first 256 KB and the last ~3 MB
            if (log.length() > 4_000_000) {
                log.delete(256_000, log.length() - 3_000_000);
                log.insert(256_000, "\n(… middle of a very long log dropped to save memory …)\n");
            }
            ls = new ArrayList<>(listeners);
        }
        try { if (logFile != null) { logFile.write((line + "\n").getBytes()); logFile.flush(); } }
        catch (Exception ignored) { }
        android.util.Log.i("Sodioid", line);
        for (Listener l : ls) l.onLine(line);
    }

    /** If the kernel goes quiet, record what its threads are doing. */
    private void startWatchdog(Process p) {
        new Thread(() -> {
            int reports = 0;
            while (p.isAlive() && reports < 3) {
                try { Thread.sleep(5000); } catch (InterruptedException e) { return; }
                if (System.currentTimeMillis() - lastLine < 15000 || !p.isAlive()) continue;
                reports++;
                emit("== no output for 15 s: snapshot " + reports + " ==");
                long pid = pidOf(p);
                if (pid <= 0) { emit("(could not get the kernel's pid)"); continue; }
                // Ask the kernel to print where it is executing (SIGPWR = 30).
                try { android.os.Process.sendSignal((int) pid, 30); } catch (Throwable ignored) { }
                try { Thread.sleep(300); } catch (InterruptedException e) { return; }
                dumpProcess(pid, "kernel");
                // guest stub processes are children of the kernel
                File[] all = new File("/proc").listFiles();
                if (all != null) for (File d : all) {
                    String n = d.getName();
                    if (!n.matches("\\d+")) continue;
                    String st = read(new File(d, "stat"));
                    String[] f = afterComm(st);
                    if (f.length > 1 && f[1].equals(String.valueOf(pid))) dumpProcess(Long.parseLong(n), "child");
                }
                note("The kernel stopped making progress (hang). The snapshot shows where each thread was waiting.");
            }
        }, "sodioid-watchdog").start();
    }

    private void dumpProcess(long pid, String role) {
        File[] tasks = new File("/proc/" + pid + "/task").listFiles();
        if (tasks == null) { emit("  " + role + " " + pid + ": cannot read /proc"); return; }
        for (File t : tasks) {
            String stat = read(new File(t, "stat"));
            String comm = stat.indexOf('(') >= 0 ? stat.substring(stat.indexOf('(') + 1, stat.lastIndexOf(')')) : "?";
            String[] f = afterComm(stat);
            String state = f.length > 0 ? f[0] : "?";
            emit("  " + role + " " + pid + "/" + t.getName() + " " + comm + " state=" + state
                    + " wchan=" + read(new File(t, "wchan")).trim()
                    + " syscall=" + read(new File(t, "syscall")).trim());
        }
    }

    private static String[] afterComm(String stat) {
        int i = stat.lastIndexOf(')');
        return i < 0 ? new String[0] : stat.substring(i + 2).trim().split(" ");
    }

    private static String read(File f) {
        try { return new String(java.nio.file.Files.readAllBytes(f.toPath())); }
        catch (Throwable t) { return "<" + t.getClass().getSimpleName() + ">"; }
    }

    private static long pidOf(Process p) {
        if (Build.VERSION.SDK_INT >= 33) {
            try { return p.pid(); } catch (Throwable ignored) { }
        }
        try {
            java.lang.reflect.Field f = p.getClass().getDeclaredField("pid");
            f.setAccessible(true);
            return f.getInt(p);
        } catch (Throwable t) { return -1; }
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
