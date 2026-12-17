/*
 * libc calls toybox uses that bionic only declares from a later API level than the
 * homedroid5.1 port targets (21). Force-included into every toybox source file by
 * build-toybox.sh; each one is built from calls Android 5 has.
 */
#ifndef HD_TOYBOX_COMPAT_C
#define HD_TOYBOX_COMPAT_C

#include <errno.h>
#include <grp.h>
#include <langinfo.h>
#include <string.h>

#if __ANDROID_API__ < 24
/* Copies the static result of getgrgid/getgrnam into the caller's buffer, as the _r forms do. */
static inline int hd_copy_group(struct group *src, struct group *grp, char *buf, size_t buflen,
                                struct group **result) {
    size_t used = 0, n, members = 0;
    char **mem;
    *result = 0;
    if (!src) return errno == ERANGE ? ERANGE : 0;
    if (src->gr_mem) while (src->gr_mem[members]) members++;
    /* The member list comes first in buf, pointer aligned. */
    used = (members + 1) * sizeof(char *);
    if (used > buflen) return ERANGE;
    mem = (char **)buf;
    for (size_t i = 0; i < members; i++) {
        n = strlen(src->gr_mem[i]) + 1;
        if (used + n > buflen) return ERANGE;
        mem[i] = memcpy(buf + used, src->gr_mem[i], n);
        used += n;
    }
    mem[members] = 0;
    n = strlen(src->gr_name) + 1;
    if (used + n > buflen) return ERANGE;
    grp->gr_name = memcpy(buf + used, src->gr_name, n);
    used += n;
    n = src->gr_passwd ? strlen(src->gr_passwd) + 1 : 0;
    if (used + n > buflen) return ERANGE;
    grp->gr_passwd = n ? memcpy(buf + used, src->gr_passwd, n) : 0;
    grp->gr_gid = src->gr_gid;
    grp->gr_mem = mem;
    *result = grp;
    return 0;
}

static inline int getgrgid_r(gid_t gid, struct group *grp, char *buf, size_t buflen, struct group **result) {
    errno = 0;
    return hd_copy_group(getgrgid(gid), grp, buf, buflen, result);
}

static inline int getgrnam_r(const char *name, struct group *grp, char *buf, size_t buflen, struct group **result) {
    errno = 0;
    return hd_copy_group(getgrnam(name), grp, buf, buflen, result);
}
#endif

#if __ANDROID_API__ < 26
/* Android's C library only ever speaks UTF-8. */
static inline char *nl_langinfo(nl_item item) {
    return item == CODESET ? (char *)"UTF-8" : (char *)"";
}
#endif

#endif
