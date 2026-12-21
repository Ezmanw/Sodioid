/* Shim: the NDK's <linux/vhost.h> pulls in system virtio_ring.h, which clashes
 * with libvhost-user's standard-headers copies. Only the feature bits and
 * vhost_types are needed. */
#ifndef SODIOID_SHIM_LINUX_VHOST_H
#define SODIOID_SHIM_LINUX_VHOST_H
#include "standard-headers/linux/vhost_types.h"
#endif
