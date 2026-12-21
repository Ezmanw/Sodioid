// Sodioid device probe: checks whether this phone allows the tricks a
// UML-style "native kernel + native guest userspace" engine needs, without root.
// Every risky test runs in a forked child so a crash can't take the app down.
#define _GNU_SOURCE
#include <jni.h>
#include <android/log.h>
#include <errno.h>
#include <fcntl.h>
#include <linux/filter.h>
#include <linux/seccomp.h>
#include <linux/audit.h>
#include <poll.h>
#include <signal.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/auxv.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <sys/prctl.h>
#include <sys/ptrace.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <sys/uio.h>
#include <sys/utsname.h>
#include <sys/wait.h>
#include <time.h>
#include <ucontext.h>
#include <unistd.h>
#include <elf.h>
#include <sched.h>
#include <vulkan/vulkan.h>

#define TAG "SodioidProbe"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)

/* ---------- report buffer (parent side) ---------- */
static char *g_rep;
static size_t g_len, g_cap;
static int g_pass, g_fail;

static void rep(const char *fmt, ...) {
    char line[2048];
    va_list ap;
    va_start(ap, fmt);
    int n = vsnprintf(line, sizeof line, fmt, ap);
    va_end(ap);
    if (n < 0) return;
    if ((size_t)n >= sizeof line) n = sizeof line - 1;
    if (g_len + n + 2 > g_cap) {
        g_cap = (g_cap + n + 2) * 2;
        g_rep = realloc(g_rep, g_cap);
    }
    memcpy(g_rep + g_len, line, n);
    g_len += n;
    g_rep[g_len++] = '\n';
    g_rep[g_len] = 0;
    LOGI("%s", line);
}

/* ---------- child side output ---------- */
static char c_out[4096];
static size_t c_len;
static void out(const char *fmt, ...) {
    va_list ap;
    va_start(ap, fmt);
    int n = vsnprintf(c_out + c_len, sizeof c_out - c_len, fmt, ap);
    va_end(ap);
    if (n > 0) c_len += (size_t)n < sizeof c_out - c_len ? (size_t)n : sizeof c_out - c_len - 1;
}

static uint64_t now_ns(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (uint64_t)ts.tv_sec * 1000000000ull + ts.tv_nsec;
}

static const char *g_files_dir, *g_lib_dir;

/* result codes from a test: 0 PASS, 1 FAIL, 2 INFO */
typedef int (*test_fn)(void);

static void run_test(const char *id, const char *name, int critical, test_fn fn) {
    int p[2];
    if (pipe(p) < 0) { rep("[FAIL] %s %s: pipe: %s", id, name, strerror(errno)); g_fail++; return; }
    pid_t pid = fork();
    if (pid < 0) { rep("[FAIL] %s %s: fork: %s", id, name, strerror(errno)); g_fail++; close(p[0]); close(p[1]); return; }
    if (pid == 0) {
        close(p[0]);
        c_len = 0; c_out[0] = 0;
        int r = fn();
        if (write(p[1], c_out, c_len) < 0) {}
        _exit(r);
    }
    close(p[1]);
    char buf[4096];
    size_t got = 0;
    uint64_t deadline = now_ns() + 6000000000ull;
    for (;;) {
        int64_t left = (int64_t)(deadline - now_ns()) / 1000000;
        if (left <= 0) break;
        struct pollfd pf = {p[0], POLLIN, 0};
        int pr = poll(&pf, 1, (int)left);
        if (pr <= 0) break;
        ssize_t n = read(p[0], buf + got, sizeof buf - 1 - got);
        if (n <= 0) break;
        got += n;
    }
    buf[got] = 0;
    close(p[0]);
    int st = 0, timed_out = 0;
    if (waitpid(pid, &st, WNOHANG) == 0) {
        usleep(200000);
        if (waitpid(pid, &st, WNOHANG) == 0) {
            kill(pid, SIGKILL);
            waitpid(pid, &st, 0);
            timed_out = 1;
        }
    }
    const char *tag;
    int res;
    if (timed_out) { tag = "FAIL"; res = 1; }
    else if (WIFSIGNALED(st)) { tag = "FAIL"; res = 1; }
    else { res = WEXITSTATUS(st); tag = res == 0 ? "PASS" : res == 2 ? "INFO" : "FAIL"; }
    if (res == 1 && !critical) tag = "WARN";
    if (res == 0) g_pass++;
    else if (res == 1 && critical) g_fail++;
    rep("[%s] %s %s", tag, id, name);
    if (timed_out) rep("      timed out (killed)");
    if (!timed_out && WIFSIGNALED(st)) rep("      crashed with signal %d (%s)", WTERMSIG(st), strsignal(WTERMSIG(st)));
    if (got) {
        // indent child output
        char *s = buf, *nl;
        while (*s) {
            nl = strchr(s, '\n');
            if (nl) *nl = 0;
            if (*s) rep("      %s", s);
            if (!nl) break;
            s = nl + 1;
        }
    }
}

/* ===================== tests ===================== */

static int t_sysinfo(void) {
    struct utsname u;
    uname(&u);
    out("kernel: %s %s %s\n", u.sysname, u.release, u.machine);
    out("page size: %ld (AT_PAGESZ %lu)\n", sysconf(_SC_PAGESIZE), getauxval(AT_PAGESZ));
    out("cpus online: %ld\n", sysconf(_SC_NPROCESSORS_ONLN));
    unsigned long h = getauxval(AT_HWCAP), h2 = getauxval(AT_HWCAP2);
    out("hwcap: atomics=%d sve=%d pacg=%d paca=%d sb=%d\n",
        !!(h & (1 << 8)), !!(h & (1 << 22)), !!(h & (1ul << 31)), !!(h & (1ul << 30)), !!(h & (1 << 29)));
    out("hwcap2: bti=%d mte=%d sve2=%d sme=%d\n",
        !!(h2 & (1 << 17)), !!(h2 & (1 << 18)), !!(h2 & (1 << 1)), !!(h2 & (1ul << 23)));
    int fd = open("/proc/cpuinfo", O_RDONLY);
    if (fd >= 0) {
        static char b[16384];
        ssize_t n = read(fd, b, sizeof b - 1);
        close(fd);
        if (n > 0) {
            b[n] = 0;
            char *p = strstr(b, "CPU part");
            if (p) { char *e = strchr(p, '\n'); if (e) *e = 0; out("%s\n", p); }
        }
    }
    return 2;
}

static volatile int g_sigsys_hits;
static volatile long g_sigsys_nr;
static void sigsys_handler(int sig, siginfo_t *si, void *ctx) {
    (void)sig;
    ucontext_t *uc = ctx;
    g_sigsys_hits++;
    g_sigsys_nr = si->si_syscall;
    uc->uc_mcontext.regs[0] = 4242;
}

static int install_filter(uint32_t nr, uint32_t action, unsigned flags) {
    struct sock_filter f[] = {
        BPF_STMT(BPF_LD | BPF_W | BPF_ABS, offsetof(struct seccomp_data, arch)),
        BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, AUDIT_ARCH_AARCH64, 1, 0),
        BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ALLOW),
        BPF_STMT(BPF_LD | BPF_W | BPF_ABS, offsetof(struct seccomp_data, nr)),
        BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, nr, 0, 1),
        BPF_STMT(BPF_RET | BPF_K, action),
        BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ALLOW),
    };
    struct sock_fprog prog = {sizeof f / sizeof f[0], f};
    if (prctl(PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0) < 0) { out("no_new_privs: %s\n", strerror(errno)); return -1; }
    return (int)syscall(__NR_seccomp, SECCOMP_SET_MODE_FILTER, flags, &prog);
}

static int t_seccomp_trap(void) {
    struct sigaction sa = {0};
    sa.sa_sigaction = sigsys_handler;
    sa.sa_flags = SA_SIGINFO;
    sigaction(SIGSYS, &sa, NULL);
    if (install_filter(__NR_getppid, SECCOMP_RET_TRAP, 0) < 0) { out("seccomp(): %s\n", strerror(errno)); return 1; }
    long r = syscall(__NR_getppid);
    out("trapped getppid -> %ld (want 4242), handler hits=%d nr=%ld\n", r, g_sigsys_hits, g_sigsys_nr);
    if (r != 4242) return 1;
    const int N = 20000;
    uint64_t t0 = now_ns();
    for (int i = 0; i < N; i++) syscall(__NR_getppid);
    uint64_t t1 = now_ns();
    for (int i = 0; i < N; i++) syscall(__NR_getpid);
    uint64_t t2 = now_ns();
    out("trap round trip: %.0f ns/call (plain syscall: %.0f ns)\n", (double)(t1 - t0) / N, (double)(t2 - t1) / N);
    return 0;
}

static int t_seccomp_notif(void) {
    int lfd = install_filter(__NR_getppid, SECCOMP_RET_USER_NOTIF, SECCOMP_FILTER_FLAG_NEW_LISTENER);
    if (lfd < 0) { out("listener: %s\n", strerror(errno)); return 1; }
    pid_t g = fork();
    if (g == 0) { long r = syscall(__NR_getppid); _exit(r == 777 ? 0 : 1); }
    struct pollfd pf = {lfd, POLLIN, 0};
    if (poll(&pf, 1, 2000) <= 0) { out("no notification arrived\n"); kill(g, SIGKILL); return 1; }
    struct seccomp_notif req;
    struct seccomp_notif_resp resp;
    memset(&req, 0, sizeof req);
    if (ioctl(lfd, SECCOMP_IOCTL_NOTIF_RECV, &req) < 0) { out("NOTIF_RECV: %s\n", strerror(errno)); kill(g, SIGKILL); return 1; }
    memset(&resp, 0, sizeof resp);
    resp.id = req.id;
    resp.val = 777;
    if (ioctl(lfd, SECCOMP_IOCTL_NOTIF_SEND, &resp) < 0) { out("NOTIF_SEND: %s\n", strerror(errno)); kill(g, SIGKILL); return 1; }
    int st;
    waitpid(g, &st, 0);
    out("supervisor got nr=%d, child saw reply: %s\n", req.data.nr, WIFEXITED(st) && WEXITSTATUS(st) == 0 ? "yes" : "no");
    return WIFEXITED(st) && WEXITSTATUS(st) == 0 ? 0 : 1;
}

static int t_ptrace(void) {
    pid_t g = fork();
    if (g == 0) {
        if (ptrace(PTRACE_TRACEME, 0, 0, 0) < 0) _exit(10);
        raise(SIGSTOP);
        syscall(__NR_getppid);
        syscall(__NR_getppid);
        _exit(0);
    }
    int st;
    waitpid(g, &st, 0);
    if (!WIFSTOPPED(st)) { out("child did not stop (status %x) - TRACEME refused?\n", st); return 1; }
    ptrace(PTRACE_SETOPTIONS, g, 0, PTRACE_O_TRACESYSGOOD | PTRACE_O_EXITKILL);
    int rc = 0;
    // PTRACE_SYSEMU = 31 (arm64 since 5.3): lets a tracer swallow syscalls (UML's classic mode)
    if (ptrace(31, g, 0, 0) == 0) {
        waitpid(g, &st, 0);
        out("PTRACE_SYSEMU: supported\n");
    } else {
        out("PTRACE_SYSEMU: %s\n", strerror(errno));
        ptrace(PTRACE_SYSCALL, g, 0, 0);
        waitpid(g, &st, 0);
    }
    if (WIFSTOPPED(st) && (WSTOPSIG(st) & 0x80)) {
        struct user_regs_struct { uint64_t regs[31], sp, pc, pstate; } regs;
        struct iovec iov = {&regs, sizeof regs};
        if (ptrace(PTRACE_GETREGSET, g, (void *)NT_PRSTATUS, &iov) == 0)
            out("syscall-stop ok: x8=%llu (getppid=%d) pc=%llx\n", (unsigned long long)regs.regs[8], __NR_getppid, (unsigned long long)regs.pc);
        else { out("GETREGSET: %s\n", strerror(errno)); rc = 1; }
    } else { out("no syscall-stop (status %x)\n", st); rc = 1; }
    // process_vm_readv on the tracee
    static int marker = 0x5050;
    int v = 0;
    struct iovec l = {&v, sizeof v}, r = {&marker, sizeof marker};
    if (process_vm_readv(g, &l, 1, &r, 1, 0) == sizeof v) out("process_vm_readv: ok\n");
    else out("process_vm_readv: %s\n", strerror(errno));
    kill(g, SIGKILL);
    waitpid(g, &st, 0);
    return rc;
}

static const uint32_t ret42[] = {0x52800540 /* mov w0,#42 */, 0xd65f03c0 /* ret */};
typedef int (*fn_t)(void);

static int t_memfd_dual(void) {
    int fd = (int)syscall(__NR_memfd_create, "jit", 0);
    if (fd < 0) { out("memfd_create: %s\n", strerror(errno)); return 1; }
    if (ftruncate(fd, 65536) < 0) { out("ftruncate: %s\n", strerror(errno)); return 1; }
    void *rw = mmap(NULL, 65536, PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
    if (rw == MAP_FAILED) { out("RW map: %s\n", strerror(errno)); return 1; }
    memcpy(rw, ret42, sizeof ret42);
    void *rx = mmap(NULL, 65536, PROT_READ | PROT_EXEC, MAP_SHARED, fd, 0);
    if (rx == MAP_FAILED) { out("RX map of memfd: %s\n", strerror(errno)); return 1; }
    __builtin___clear_cache(rx, (char *)rx + 64);
    int v = ((fn_t)rx)();
    out("ran code from memfd: returned %d\n", v);
    return v == 42 ? 0 : 1;
}

static int t_memfd_rwx(void) {
    int fd = (int)syscall(__NR_memfd_create, "jit", 0);
    if (fd < 0 || ftruncate(fd, 65536) < 0) { out("memfd: %s\n", strerror(errno)); return 1; }
    void *p = mmap(NULL, 65536, PROT_READ | PROT_WRITE | PROT_EXEC, MAP_SHARED, fd, 0);
    if (p == MAP_FAILED) { out("RWX map of memfd: %s\n", strerror(errno)); return 1; }
    memcpy(p, ret42, sizeof ret42);
    __builtin___clear_cache(p, (char *)p + 64);
    out("returned %d\n", ((fn_t)p)());
    return 0;
}

static int t_anon_rwx(void) {
    void *p = mmap(NULL, 65536, PROT_READ | PROT_WRITE | PROT_EXEC, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    if (p == MAP_FAILED) { out("RWX anon: %s\n", strerror(errno)); return 1; }
    memcpy(p, ret42, sizeof ret42);
    __builtin___clear_cache(p, (char *)p + 64);
    out("JIT-style RWX memory works, returned %d\n", ((fn_t)p)());
    return 0;
}

static int t_exec_helper(void) {
    char path[512];
    snprintf(path, sizeof path, "%s/libexechelper.so", g_lib_dir);
    pid_t g = fork();
    if (g == 0) {
        char *argv[] = {path, NULL};
        execv(path, argv);
        _exit(100 + (errno & 0x7f));
    }
    int st;
    waitpid(g, &st, 0);
    if (WIFEXITED(st) && WEXITSTATUS(st) == 7) { out("bundled executable ran (native lib dir)\n"); return 0; }
    out("exec %s -> status %d (errno %d)\n", path, WEXITSTATUS(st), WEXITSTATUS(st) >= 100 ? WEXITSTATUS(st) - 100 : 0);
    return 1;
}

static int t_exec_data(void) {
    char path[512];
    snprintf(path, sizeof path, "%s/probe_exec", g_files_dir);
    char src[512];
    snprintf(src, sizeof src, "%s/libexechelper.so", g_lib_dir);
    int in = open(src, O_RDONLY), o = open(path, O_WRONLY | O_CREAT | O_TRUNC, 0755);
    if (in < 0 || o < 0) { out("copy: %s\n", strerror(errno)); return 1; }
    static char b[65536];
    ssize_t n;
    while ((n = read(in, b, sizeof b)) > 0) if (write(o, b, n) != n) break;
    close(in); close(o);
    chmod(path, 0755);
    pid_t g = fork();
    if (g == 0) {
        char *argv[] = {path, NULL};
        execv(path, argv);
        _exit(100 + (errno & 0x7f));
    }
    int st;
    waitpid(g, &st, 0);
    if (WIFEXITED(st) && WEXITSTATUS(st) == 7) { out("exec from app data dir works\n"); return 0; }
    int e = WEXITSTATUS(st) >= 100 ? WEXITSTATUS(st) - 100 : 0;
    out("blocked: %s (expected with targetSdk>=29; not needed)\n", e ? strerror(e) : "?");
    return 1;
}

static int t_va_layout(void) {
    struct { const char *n; uintptr_t a; } probes[] = {
        {"0x10000 (low)", 0x10000},
        {"0x1000_0000", 0x10000000},
        {"0x40_0000_0000 (256G)", 0x4000000000ull},
        {"0x7f_0000_0000 (39-bit top)", 0x7f00000000ull},
        {"0x1000_0000_0000 (needs 48-bit)", 0x100000000000ull},
    };
    for (unsigned i = 0; i < sizeof probes / sizeof probes[0]; i++) {
        void *p = mmap((void *)probes[i].a, 65536, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS | MAP_FIXED_NOREPLACE, -1, 0);
        if (p == MAP_FAILED) out("%s: %s\n", probes[i].n, strerror(errno));
        else { out("%s: ok\n", probes[i].n); munmap(p, 65536); }
    }
    int fd = open("/proc/sys/vm/mmap_min_addr", O_RDONLY);
    if (fd >= 0) { char b[32] = {0}; if (read(fd, b, 31) > 0) out("mmap_min_addr: %s", b); close(fd); }
    return 2;
}

static int t_kvm(void) {
    if (access("/dev/kvm", F_OK) < 0) { out("/dev/kvm absent\n"); return 1; }
    int fd = open("/dev/kvm", O_RDWR);
    if (fd < 0) { out("/dev/kvm exists but: %s (expected without root)\n", strerror(errno)); return 1; }
    out("/dev/kvm OPENED - hardware virtualization available!\n");
    return 0;
}

static int t_misc(void) {
    long u = syscall(__NR_userfaultfd, O_CLOEXEC | 1 /* UFFD_USER_MODE_ONLY */);
    out("userfaultfd: %s\n", u >= 0 ? "ok" : strerror(errno));
    if (unshare(CLONE_NEWUSER) == 0) out("user namespaces: ok\n");
    else out("user namespaces: %s\n", strerror(errno));
    int sv = (int)syscall(__NR_memfd_create, "s", 0x0004 /* MFD_NOEXEC_SEAL */);
    out("memfd noexec flag: %s\n", sv >= 0 ? "kernel knows it" : strerror(errno));
    struct rlimit { unsigned long cur, max; } rl;
    if (syscall(__NR_prlimit64, 0, 8 /* RLIMIT_MEMLOCK */, NULL, &rl) == 0) out("memlock limit: %lu KiB\n", rl.cur / 1024);
    return 2;
}

/* ---------- Vulkan (in-process, not forked) ---------- */
static void vulkan_probe(void) {
    VkApplicationInfo ai = {VK_STRUCTURE_TYPE_APPLICATION_INFO};
    ai.pApplicationName = "SodioidProbe";
    ai.apiVersion = VK_API_VERSION_1_3;
    VkInstanceCreateInfo ci = {VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO};
    ci.pApplicationInfo = &ai;
    VkInstance inst;
    VkResult r = vkCreateInstance(&ci, NULL, &inst);
    if (r != VK_SUCCESS) { rep("[FAIL] V1 Vulkan instance: VkResult %d", r); g_fail++; return; }
    uint32_t n = 0;
    vkEnumeratePhysicalDevices(inst, &n, NULL);
    VkPhysicalDevice devs[4];
    if (n > 4) n = 4;
    vkEnumeratePhysicalDevices(inst, &n, devs);
    if (!n) { rep("[FAIL] V1 Vulkan: no GPU"); g_fail++; vkDestroyInstance(inst, NULL); return; }
    rep("[PASS] V1 Vulkan GPU access");
    g_pass++;
    for (uint32_t i = 0; i < n; i++) {
        VkPhysicalDeviceDriverProperties dp = {VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_DRIVER_PROPERTIES};
        VkPhysicalDeviceProperties2 p2 = {VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PROPERTIES_2, &dp};
        vkGetPhysicalDeviceProperties2(devs[i], &p2);
        VkPhysicalDeviceProperties *p = &p2.properties;
        rep("      %s, Vulkan %u.%u.%u, vendor 0x%x", p->deviceName, VK_API_VERSION_MAJOR(p->apiVersion),
            VK_API_VERSION_MINOR(p->apiVersion), VK_API_VERSION_PATCH(p->apiVersion), p->vendorID);
        rep("      driver: %s / %s", dp.driverName, dp.driverInfo);
        VkPhysicalDeviceMemoryProperties mp;
        vkGetPhysicalDeviceMemoryProperties(devs[i], &mp);
        uint64_t tot = 0;
        for (uint32_t h = 0; h < mp.memoryHeapCount; h++) tot += mp.memoryHeaps[h].size;
        rep("      GPU heaps: %llu MiB, max 2D image %u", (unsigned long long)(tot >> 20), p->limits.maxImageDimension2D);
        uint32_t en = 0;
        vkEnumerateDeviceExtensionProperties(devs[i], NULL, &en, NULL);
        VkExtensionProperties *ex = calloc(en, sizeof *ex);
        vkEnumerateDeviceExtensionProperties(devs[i], NULL, &en, ex);
        static const char *want[] = {
            "VK_ANDROID_external_memory_android_hardware_buffer", "VK_KHR_external_memory_fd",
            "VK_EXT_external_memory_dma_buf", "VK_EXT_image_drm_format_modifier",
            "VK_KHR_external_semaphore_fd", "VK_KHR_external_fence_fd", "VK_KHR_timeline_semaphore",
            "VK_EXT_external_memory_host", "VK_KHR_dynamic_rendering", "VK_EXT_descriptor_indexing",
            "VK_KHR_sampler_ycbcr_conversion", "VK_EXT_transform_feedback", "VK_KHR_maintenance4",
            "VK_EXT_extended_dynamic_state3", "VK_EXT_custom_border_color", "VK_KHR_shader_float16_int8",
        };
        rep("      %u device extensions; key ones:", en);
        for (unsigned w = 0; w < sizeof want / sizeof want[0]; w++) {
            int has = 0;
            for (uint32_t k = 0; k < en; k++) if (!strcmp(ex[k].extensionName, want[w])) { has = 1; break; }
            rep("        %s %s", has ? "+" : "-", want[w]);
        }
        free(ex);
    }
    vkDestroyInstance(inst, NULL);
}

JNIEXPORT jstring JNICALL
Java_dev_sodioid_probe_MainActivity_runNative(JNIEnv *env, jclass cls, jstring files, jstring libdir) {
    (void)cls;
    g_files_dir = (*env)->GetStringUTFChars(env, files, NULL);
    g_lib_dir = (*env)->GetStringUTFChars(env, libdir, NULL);
    free(g_rep);
    g_rep = NULL; g_len = g_cap = 0; g_pass = g_fail = 0;

    run_test("S1", "System info", 0, t_sysinfo);
    run_test("C1", "seccomp syscall trap (SIGSYS)", 1, t_seccomp_trap);
    run_test("C2", "seccomp user notification", 0, t_seccomp_notif);
    run_test("C3", "ptrace own child processes", 1, t_ptrace);
    run_test("M1", "exec code from memfd (dual map)", 1, t_memfd_dual);
    run_test("M2", "exec code from memfd (RWX)", 0, t_memfd_rwx);
    run_test("M3", "JIT memory (anonymous RWX)", 0, t_anon_rwx);
    run_test("E1", "run bundled native executable", 1, t_exec_helper);
    run_test("E2", "run executable from app data", 0, t_exec_data);
    run_test("A1", "address space layout", 0, t_va_layout);
    run_test("K1", "/dev/kvm (needs root, info only)", 0, t_kvm);
    run_test("X1", "misc kernel features", 0, t_misc);
    vulkan_probe();
    rep("");
    rep("critical: %d passed, %d failed", g_pass, g_fail);

    (*env)->ReleaseStringUTFChars(env, files, g_files_dir);
    (*env)->ReleaseStringUTFChars(env, libdir, g_lib_dir);
    return (*env)->NewStringUTF(env, g_rep ? g_rep : "(empty)");
}
