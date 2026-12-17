/*
 * getifaddrs(3), freeifaddrs(3), if_nameindex(3) and if_freenameindex(3) for Android
 * releases older than 7.0 (API 24), whose bionic lacks them. Built only when targeting
 * API < 24 (see native/build-proot.sh); newer builds use bionic's own.
 *
 * Interfaces and addresses come from two NETLINK_ROUTE dumps (RTM_GETLINK, RTM_GETADDR),
 * the same source bionic uses. Each interface yields one AF_PACKET entry (name, flags,
 * hardware address) followed by one entry per IPv4/IPv6 address, like glibc and bionic.
 */
#include "ifaddrs_compat.h"

#include <errno.h>
#include <linux/if_packet.h>
#include <linux/netlink.h>
#include <linux/rtnetlink.h>
#include <net/if.h>
#include <netinet/in.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <unistd.h>

struct compat_ifaddrs {
	struct ifaddrs ifa; /* first, so a struct ifaddrs * is a struct compat_ifaddrs * */
	struct sockaddr_storage addr, mask, extra;
	char name[IFNAMSIZ];
};

struct link_info {
	int index;
	unsigned int flags;
	char name[IFNAMSIZ];
};

struct state {
	struct compat_ifaddrs *head, *tail;
	struct link_info *links;
	size_t nlinks, cap;
	int failed;
};

typedef void (*nl_cb)(struct state *, struct nlmsghdr *);

/* Sends one dump request and feeds every reply message to @cb. Returns 0 or -1. */
static int nl_dump(int type, struct state *st, nl_cb cb)
{
	struct {
		struct nlmsghdr hdr;
		struct rtgenmsg gen;
	} req;
	struct sockaddr_nl kernel;
	char buf[16384];
	int fd, done = 0, rc = -1;

	fd = socket(AF_NETLINK, SOCK_RAW | SOCK_CLOEXEC, NETLINK_ROUTE);
	if (fd < 0)
		return -1;

	memset(&req, 0, sizeof(req));
	req.hdr.nlmsg_len = NLMSG_LENGTH(sizeof(req.gen));
	req.hdr.nlmsg_type = type;
	req.hdr.nlmsg_flags = NLM_F_REQUEST | NLM_F_DUMP;
	req.hdr.nlmsg_seq = 1;
	req.gen.rtgen_family = AF_UNSPEC;
	memset(&kernel, 0, sizeof(kernel));
	kernel.nl_family = AF_NETLINK;

	if (sendto(fd, &req, req.hdr.nlmsg_len, 0, (struct sockaddr *) &kernel, sizeof(kernel)) < 0)
		goto out;

	while (!done) {
		ssize_t n = recv(fd, buf, sizeof(buf), 0);
		struct nlmsghdr *h;

		if (n < 0) {
			if (errno == EINTR)
				continue;
			goto out;
		}
		if (n == 0)
			break;
		for (h = (struct nlmsghdr *) buf; NLMSG_OK(h, (size_t) n); h = NLMSG_NEXT(h, n)) {
			if (h->nlmsg_type == NLMSG_DONE) {
				done = 1;
				break;
			}
			if (h->nlmsg_type == NLMSG_ERROR)
				goto out;
			cb(st, h);
		}
	}
	rc = 0;
out:
	close(fd);
	return rc;
}

static struct link_info *find_link(struct state *st, int index)
{
	size_t i;
	for (i = 0; i < st->nlinks; i++)
		if (st->links[i].index == index)
			return &st->links[i];
	return NULL;
}

static struct compat_ifaddrs *append(struct state *st, const char *name, unsigned int flags)
{
	struct compat_ifaddrs *e = calloc(1, sizeof(*e));
	if (e == NULL) {
		st->failed = 1;
		return NULL;
	}
	strncpy(e->name, name, IFNAMSIZ - 1);
	e->ifa.ifa_name = e->name;
	e->ifa.ifa_flags = flags;
	if (st->tail != NULL)
		st->tail->ifa.ifa_next = &e->ifa;
	else
		st->head = e;
	st->tail = e;
	return e;
}

/* Collects interfaces; with st->head tracking enabled it also emits AF_PACKET entries. */
static void on_link(struct state *st, struct nlmsghdr *h)
{
	struct ifinfomsg *ifi;
	struct rtattr *rta;
	int len;
	const char *name = NULL;
	const unsigned char *hw = NULL;
	int hwlen = 0;
	struct link_info *li;
	struct compat_ifaddrs *e;
	struct sockaddr_ll *ll;

	if (h->nlmsg_type != RTM_NEWLINK)
		return;
	ifi = NLMSG_DATA(h);
	len = IFLA_PAYLOAD(h);
	for (rta = IFLA_RTA(ifi); RTA_OK(rta, len); rta = RTA_NEXT(rta, len)) {
		if (rta->rta_type == IFLA_IFNAME)
			name = RTA_DATA(rta);
		else if (rta->rta_type == IFLA_ADDRESS) {
			hw = RTA_DATA(rta);
			hwlen = RTA_PAYLOAD(rta);
		}
	}
	if (name == NULL)
		return;

	if (st->nlinks == st->cap) {
		size_t cap = st->cap ? st->cap * 2 : 16;
		struct link_info *n = realloc(st->links, cap * sizeof(*n));
		if (n == NULL) {
			st->failed = 1;
			return;
		}
		st->links = n;
		st->cap = cap;
	}
	li = &st->links[st->nlinks++];
	memset(li, 0, sizeof(*li));
	li->index = ifi->ifi_index;
	li->flags = ifi->ifi_flags;
	strncpy(li->name, name, IFNAMSIZ - 1);

	e = append(st, name, ifi->ifi_flags);
	if (e == NULL)
		return;
	ll = (struct sockaddr_ll *) &e->addr;
	ll->sll_family = AF_PACKET;
	ll->sll_ifindex = ifi->ifi_index;
	ll->sll_hatype = ifi->ifi_type;
	if (hw != NULL && hwlen > 0) {
		if (hwlen > (int) sizeof(ll->sll_addr))
			hwlen = sizeof(ll->sll_addr);
		ll->sll_halen = hwlen;
		memcpy(ll->sll_addr, hw, hwlen);
	}
	e->ifa.ifa_addr = (struct sockaddr *) &e->addr;
}

static void set_ip(struct sockaddr_storage *ss, int family, const void *data)
{
	memset(ss, 0, sizeof(*ss));
	if (family == AF_INET) {
		struct sockaddr_in *sin = (struct sockaddr_in *) ss;
		sin->sin_family = AF_INET;
		memcpy(&sin->sin_addr, data, 4);
	} else {
		struct sockaddr_in6 *sin6 = (struct sockaddr_in6 *) ss;
		sin6->sin6_family = AF_INET6;
		memcpy(&sin6->sin6_addr, data, 16);
	}
}

static void set_mask(struct sockaddr_storage *ss, int family, int prefix)
{
	unsigned char bytes[16] = { 0 };
	int max = family == AF_INET ? 32 : 128;
	int i;

	if (prefix > max)
		prefix = max;
	for (i = 0; i < prefix; i++)
		bytes[i / 8] |= (unsigned char) (0x80 >> (i % 8));
	set_ip(ss, family, bytes);
}

static void on_addr(struct state *st, struct nlmsghdr *h)
{
	struct ifaddrmsg *ifa;
	struct rtattr *rta;
	int len;
	const void *address = NULL, *local = NULL, *broadcast = NULL;
	const char *label = NULL;
	struct link_info *li;
	struct compat_ifaddrs *e;
	int scope_id;

	if (h->nlmsg_type != RTM_NEWADDR)
		return;
	ifa = NLMSG_DATA(h);
	if (ifa->ifa_family != AF_INET && ifa->ifa_family != AF_INET6)
		return;
	len = IFA_PAYLOAD(h);
	for (rta = IFA_RTA(ifa); RTA_OK(rta, len); rta = RTA_NEXT(rta, len)) {
		switch (rta->rta_type) {
		case IFA_ADDRESS:   address = RTA_DATA(rta); break;
		case IFA_LOCAL:     local = RTA_DATA(rta); break;
		case IFA_BROADCAST: broadcast = RTA_DATA(rta); break;
		case IFA_LABEL:     label = RTA_DATA(rta); break;
		}
	}
	li = find_link(st, ifa->ifa_index);
	if (label == NULL)
		label = li != NULL ? li->name : NULL;
	if (label == NULL)
		return;

	e = append(st, label, li != NULL ? li->flags : 0);
	if (e == NULL)
		return;
	/* IPv4 point-to-point links report the peer in IFA_ADDRESS and our end in IFA_LOCAL. */
	set_ip(&e->addr, ifa->ifa_family, local != NULL ? local : address);
	if (local == NULL && address == NULL) {
		e->ifa.ifa_addr = NULL;
	} else {
		e->ifa.ifa_addr = (struct sockaddr *) &e->addr;
	}
	if (ifa->ifa_family == AF_INET6) {
		scope_id = ifa->ifa_index;
		((struct sockaddr_in6 *) &e->addr)->sin6_scope_id =
			(IN6_IS_ADDR_LINKLOCAL(&((struct sockaddr_in6 *) &e->addr)->sin6_addr)) ? scope_id : 0;
	}
	set_mask(&e->mask, ifa->ifa_family, ifa->ifa_prefixlen);
	e->ifa.ifa_netmask = (struct sockaddr *) &e->mask;
	if (broadcast != NULL) {
		set_ip(&e->extra, ifa->ifa_family, broadcast);
		e->ifa.ifa_broadaddr = (struct sockaddr *) &e->extra;
	} else if (local != NULL && address != NULL && memcmp(local, address,
			ifa->ifa_family == AF_INET ? 4 : 16) != 0) {
		set_ip(&e->extra, ifa->ifa_family, address);
		e->ifa.ifa_dstaddr = (struct sockaddr *) &e->extra;
	}
}

void freeifaddrs(struct ifaddrs *list)
{
	while (list != NULL) {
		struct ifaddrs *next = list->ifa_next;
		free(list);
		list = next;
	}
}

int getifaddrs(struct ifaddrs **out)
{
	struct state st;

	memset(&st, 0, sizeof(st));
	*out = NULL;
	if (nl_dump(RTM_GETLINK, &st, on_link) != 0 || st.failed
	    || nl_dump(RTM_GETADDR, &st, on_addr) != 0 || st.failed) {
		freeifaddrs(st.head != NULL ? &st.head->ifa : NULL);
		free(st.links);
		errno = errno ? errno : ENOMEM;
		return -1;
	}
	free(st.links);
	*out = st.head != NULL ? &st.head->ifa : NULL;
	return 0;
}

struct if_nameindex *if_nameindex(void)
{
	struct state st;
	struct if_nameindex *list;
	char *names;
	size_t i;

	memset(&st, 0, sizeof(st));
	if (nl_dump(RTM_GETLINK, &st, on_link) != 0 || st.failed) {
		freeifaddrs(st.head != NULL ? &st.head->ifa : NULL);
		free(st.links);
		return NULL;
	}
	freeifaddrs(st.head != NULL ? &st.head->ifa : NULL);

	/* One block: the array (ending in {0, NULL}) followed by the names it points to. */
	list = malloc((st.nlinks + 1) * (sizeof(*list) + IFNAMSIZ));
	if (list == NULL) {
		free(st.links);
		return NULL;
	}
	names = (char *) (list + st.nlinks + 1);
	for (i = 0; i < st.nlinks; i++) {
		memcpy(names + i * IFNAMSIZ, st.links[i].name, IFNAMSIZ);
		list[i].if_index = st.links[i].index;
		list[i].if_name = names + i * IFNAMSIZ;
	}
	list[st.nlinks].if_index = 0;
	list[st.nlinks].if_name = NULL;
	free(st.links);
	return list;
}

void if_freenameindex(struct if_nameindex *list)
{
	free(list);
}
