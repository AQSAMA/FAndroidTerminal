// SPDX-License-Identifier: GPL-3.0-only
// Linked only into the second Linux host fixture. Alternate two setup failures
// after /dev/ptmx opens. Neither path is allowed to start a real child.
#include <errno.h>
#include <sys/types.h>

int __real_grantpt(int fd);

int __wrap_grantpt(int fd) {
    static unsigned attempt;
    if (++attempt % 2 == 0) return __real_grantpt(fd);
    errno = EACCES;
    return -1;
}

pid_t __wrap_fork(void) {
    errno = EAGAIN;
    return -1;
}
