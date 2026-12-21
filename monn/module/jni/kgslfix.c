// Tiny JNI helper for Y700 monn: call KGSL_IOCTL_DEVICE_SETPROPERTY(0x0e, 1).
// Built with clang -target aarch64-linux-android -nostdlib; raw syscalls only.
typedef unsigned int u32;
typedef unsigned long u64;
typedef long s64;

struct kgsl_prop_args {
    u32 type;       // 0x0e
    u32 pad;
    u32 *value;     // pointer to u32 value
    u64 sizebytes;  // 4
};

static long sys_openat(const char *path) {
    register long x0 __asm__("x0") = -100; // AT_FDCWD
    register long x1 __asm__("x1") = (long)path;
    register long x2 __asm__("x2") = 0x80002; // O_RDWR | O_CLOEXEC
    register long x3 __asm__("x3") = 0;
    register long x8 __asm__("x8") = 56; // __NR_openat
    __asm__ volatile("svc #0" : "+r"(x0) : "r"(x1), "r"(x2), "r"(x3), "r"(x8) : "memory");
    return x0;
}

static long sys_ioctl(long fd, unsigned long req, void *arg) {
    register long x0 __asm__("x0") = fd;
    register long x1 __asm__("x1") = (long)req;
    register long x2 __asm__("x2") = (long)arg;
    register long x8 __asm__("x8") = 29; // __NR_ioctl
    __asm__ volatile("svc #0" : "+r"(x0) : "r"(x1), "r"(x2), "r"(x8) : "memory");
    return x0;
}

static long sys_close(long fd) {
    register long x0 __asm__("x0") = fd;
    register long x8 __asm__("x8") = 57; // __NR_close
    __asm__ volatile("svc #0" : "+r"(x0) : "r"(x8) : "memory");
    return x0;
}

__attribute__((visibility("default")))
int Java_com_y700_mon_KgslFix_enablePwrscale(void *env, void *cls) {
    (void)env; (void)cls;
    long fd = sys_openat("/dev/kgsl-3d0");
    if (fd < 0) return (int)fd;
    u32 val = 1;
    struct kgsl_prop_args a;
    a.type = 0x0e;
    a.pad = 0;
    a.value = &val;
    a.sizebytes = 4;
    long ret = sys_ioctl(fd, 0x40180932UL, &a);
    sys_close(fd);
    return (int)ret;
}
