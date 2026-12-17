/*
 * The few libselinux calls toybox makes, built on the kernel's security.selinux extended
 * attribute and /proc/self/attr (homedroid5.1 port). The NDK ships no libselinux, and toybox
 * needs one for chcon (`chcon -h`, which the chroot feature uses to hand files back to the app).
 * build-toybox.sh puts native/compat first on the include path.
 */
#ifndef HD_SELINUX_SHIM_H
#define HD_SELINUX_SHIM_H

#include <errno.h>
#include <fcntl.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/xattr.h>
#include <unistd.h>

#define HD_SELINUX_XATTR "security.selinux"
#define HD_SELINUX_MAX 4096

static inline void freecon(char *con) { free(con); }

/* 1 when the kernel has SELinux mounted. */
static inline int is_selinux_enabled(void) {
    return access("/sys/fs/selinux/enforce", F_OK) == 0 || access("/selinux/enforce", F_OK) == 0;
}

/* Copies a value of [n] bytes into a fresh NUL-terminated string. */
static inline int hd_selinux_dup(const char *buf, ssize_t n, char **con) {
    if (n < 0) return -1;
    while (n > 0 && !buf[n - 1]) n--;
    if (!(*con = malloc(n + 1))) return -1;
    memcpy(*con, buf, n);
    (*con)[n] = 0;
    return (int)n;
}

static inline int getfilecon(const char *path, char **con) {
    char buf[HD_SELINUX_MAX];
    return hd_selinux_dup(buf, getxattr(path, HD_SELINUX_XATTR, buf, sizeof(buf)), con);
}

static inline int lgetfilecon(const char *path, char **con) {
    char buf[HD_SELINUX_MAX];
    return hd_selinux_dup(buf, lgetxattr(path, HD_SELINUX_XATTR, buf, sizeof(buf)), con);
}

static inline int fgetfilecon(int fd, char **con) {
    char buf[HD_SELINUX_MAX];
    return hd_selinux_dup(buf, fgetxattr(fd, HD_SELINUX_XATTR, buf, sizeof(buf)), con);
}

/* The kernel takes the context with its trailing NUL, as libselinux sends it. */
static inline int setfilecon(const char *path, const char *con) {
    return setxattr(path, HD_SELINUX_XATTR, con, strlen(con) + 1, 0);
}

static inline int lsetfilecon(const char *path, const char *con) {
    return lsetxattr(path, HD_SELINUX_XATTR, con, strlen(con) + 1, 0);
}

static inline int fsetfilecon(int fd, const char *con) {
    return fsetxattr(fd, HD_SELINUX_XATTR, con, strlen(con) + 1, 0);
}

/* Reads or writes this thread's /proc attr file ("current", "fscreate"). */
static inline int hd_selinux_attr(const char *name, int write_it, const char *in, char **out) {
    char path[64], buf[HD_SELINUX_MAX];
    ssize_t n;
    int fd;
    snprintf(path, sizeof(path), "/proc/self/task/%d/attr/%s", (int)gettid(), name);
    fd = open(path, (write_it ? O_WRONLY : O_RDONLY) | O_CLOEXEC);
    if (fd < 0) return -1;
    if (write_it) n = write(fd, in ? in : "", in ? strlen(in) + 1 : 0);
    else n = read(fd, buf, sizeof(buf));
    close(fd);
    if (write_it) return n < 0 ? -1 : 0;
    return hd_selinux_dup(buf, n, out) < 0 ? -1 : 0;
}

static inline int getcon(char **con) { return hd_selinux_attr("current", 0, 0, con); }

static inline int setfscreatecon(const char *con) { return hd_selinux_attr("fscreate", 1, con, 0); }

#endif
