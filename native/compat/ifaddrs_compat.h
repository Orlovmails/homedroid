/*
 * Declarations bionic hides below API 24; force-included into proot by build-proot.sh
 * when targeting older Android. Implemented in ifaddrs_compat.c.
 */
#ifndef HOMEDROID_IFADDRS_COMPAT_H
#define HOMEDROID_IFADDRS_COMPAT_H

#include <ifaddrs.h>
#include <net/if.h>

#if defined(__ANDROID_API__) && __ANDROID_API__ < 24
int getifaddrs(struct ifaddrs **list);
void freeifaddrs(struct ifaddrs *list);
struct if_nameindex *if_nameindex(void);
void if_freenameindex(struct if_nameindex *list);
#endif

#endif
