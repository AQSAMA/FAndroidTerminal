// SPDX-License-Identifier: GPL-3.0-only
// Live PRoot inspection. No raw syscalls (Android seccomp), guest-supplied links,
// unpinned data opens, writes, provider exports or inherited descriptors.
#define _GNU_SOURCE
#include <jni.h>
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

enum { MAX_DEPTH = 64, MAX_ROWS = 4096, TEXT_LIMIT = 65536,
       DIRECTORY_LIMIT = 1 + MAX_ROWS * (10 + NAME_MAX), OMITTED = 1, LIMITED = 2 };

struct pin {
    int fd;
    struct stat st;
};

// st_dev alone would not catch same-filesystem bind mounts. Refuse to guess
// when an OEM restricts access to our own proc descriptors or mount IDs.
static long mount_id(int fd) {
    char path[64], data[512];
    snprintf(path, sizeof(path), "/proc/self/fdinfo/%d", fd);
    int info = open(path, O_RDONLY | O_CLOEXEC | O_NOFOLLOW);
    if (info < 0) return -1;
    ssize_t n = read(info, data, sizeof(data) - 1);
    close(info);
    if (n <= 0) return -1;
    data[n] = 0;
    char *line = strstr(data, "\nmnt_id:");
    long id = -1;
    if (line) sscanf(line, "\nmnt_id: %ld", &id);
    return id;
}

static int still_here(int fd, const char *expected) {
    char path[64], actual[PATH_MAX];
    snprintf(path, sizeof(path), "/proc/self/fd/%d", fd);
    ssize_t n = readlink(path, actual, sizeof(actual));
    return n > 0 && (size_t)n == strlen(expected) && !memcmp(actual, expected, n);
}

static int unchanged(const struct pin *p) {
    struct stat st;
    if (fstat(p->fd, &st)) return 0;
    return st.st_nlink == p->st.st_nlink && st.st_size == p->st.st_size &&
           st.st_ctim.tv_sec == p->st.st_ctim.tv_sec && st.st_ctim.tv_nsec == p->st.st_ctim.tv_nsec &&
           st.st_mtim.tv_sec == p->st.st_mtim.tv_sec && st.st_mtim.tv_nsec == p->st.st_mtim.tv_nsec;
}

static int safe_name(const char *name, int at_root) {
    if (!*name || strlen(name) > NAME_MAX || !strcmp(name, ".") || !strcmp(name, "..") ||
        strchr(name, '/') || !strncmp(name, ".l2s.", 5) || !strncmp(name, ".proot.l2s.", 11)) return 0;
    for (const unsigned char *s = (const unsigned char *)name; *s; ++s)
        if (*s < 32 || *s == 127) return 0;
    // PRoot -b mappings are virtual; even their empty host placeholders would mislead.
    static const char *const reserved[] = {
        "dev", "proc", "sys", "system", "apex", "vendor", "android", "shared", NULL
    };
    if (at_root) for (int i = 0; reserved[i]; ++i) if (!strcmp(name, reserved[i])) return 0;
    return 1;
}

static int app_owned(int instance) {
    struct stat st;
    return fstatat(instance, "root-access.pending", &st, AT_SYMLINK_NOFOLLOW) == -1 && errno == ENOENT;
}

// Pin the entry without opening a device or FIFO, then classify that exact inode.
static int child(const struct pin *parent, const char *name, long mount, struct pin *p) {
    int fd = openat(parent->fd, name, O_PATH | O_NOFOLLOW | O_CLOEXEC);
    if (fd < 0) return 0;
    struct stat *st = &p->st;
    if (fstat(fd, st) || st->st_uid != getuid() || st->st_dev != parent->st.st_dev ||
        !(S_ISDIR(st->st_mode) || (S_ISREG(st->st_mode) && st->st_nlink == 1)) ||
        mount_id(fd) != mount) {
        close(fd);
        return 0;
    }
    p->fd = fd;
    return 1;
}

static int directory(const struct pin *dir, long mount, int at_root, uint8_t *output) {
    int fd = openat(dir->fd, ".", O_RDONLY | O_DIRECTORY | O_CLOEXEC | O_NOFOLLOW);
    if (fd < 0) return -1;
    DIR *stream = fdopendir(fd);
    if (!stream) { close(fd); return -1; }

    int length = 1, count = 0;
    output[0] = 0;
    for (;;) {
        errno = 0;
        const struct dirent *e = readdir(stream);
        if (!e) {
            if (errno) length = -1;
            break;
        }
        const char *name = e->d_name;
        if (!strcmp(name, ".") || !strcmp(name, "..")) continue;
        if (++count > MAX_ROWS) { output[0] |= LIMITED; break; }
        struct pin item;
        if (!safe_name(name, at_root) || !child(dir, name, mount, &item)) {
            output[0] |= OMITTED;
            continue;
        }
        close(item.fd);
        output[length++] = S_ISDIR(item.st.st_mode);
        uint64_t size = (uint64_t)item.st.st_size;
        for (int shift = 56; shift >= 0; shift -= 8) output[length++] = (uint8_t)(size >> shift);
        size_t n = strlen(name);
        output[length++] = (uint8_t)n;
        memcpy(output + length, name, n);
        length += (int)n;
    }
    closedir(stream);
    return length;
}

static int text(const struct pin *p, uint8_t *output) {
    if (p->st.st_size < 0 || p->st.st_size > TEXT_LIMIT) return -1;
    // The only followed link is kernel-generated for this still-open O_PATH fd.
    // Never re-open the guest name: it could now be a pipe, link or device.
    char path[64];
    snprintf(path, sizeof(path), "/proc/self/fd/%d", p->fd);
    int fd = open(path, O_RDONLY | O_CLOEXEC | O_NONBLOCK | O_NOCTTY);
    if (fd < 0) return -1;
    struct stat st;
    int length = 0;
    if (fstat(fd, &st) || st.st_dev != p->st.st_dev || st.st_ino != p->st.st_ino ||
        !S_ISREG(st.st_mode) || st.st_nlink != 1) length = -1;
    while (length >= 0 && length <= TEXT_LIMIT) {
        ssize_t n = read(fd, output + length, TEXT_LIMIT + 1 - length);
        if (n <= 0) {
            if (n < 0) length = -1;
            break;
        }
        length += (int)n;
    }
    close(fd);
    return length == p->st.st_size ? length : -1;
}

static int inspect(const char *base, const char *id, const char *guest, int preview, uint8_t *output) {
    char expected[PATH_MAX], components[PATH_MAX];
    if (*base != '/' || strlen(base) >= sizeof(expected) || *guest != '/' ||
        strlen(guest) >= sizeof(components) || strlen(id) != 36 || !safe_name(id, 0)) return -1;
    strcpy(expected, base);
    strcpy(components, guest + 1);
    const char *names[3 + MAX_DEPTH] = { "environments", id, "rootfs" };
    int depth = 3;
    char *next = components;
    if (*next) {
        while (next) {
            if (depth == 3 + MAX_DEPTH) return -1;
            char *part = strsep(&next, "/");
            if (!safe_name(part, depth == 3)) return -1;
            names[depth++] = part;
        }
    }

    // 'base' is Context.filesDir, not a path supplied by the guest. Pin every
    // descendant including the instance and rootfs, not just the leaf.
    struct pin chain[4 + MAX_DEPTH];
    int last = 0, result = -1;
    chain[0].fd = open(base, O_PATH | O_CLOEXEC | O_DIRECTORY | O_NOFOLLOW);
    if (chain[0].fd < 0) return -1;
    long mount = mount_id(chain[0].fd);
    if (mount < 0 || fstat(chain[0].fd, &chain[0].st) || chain[0].st.st_uid != getuid()) goto done;
    if (!still_here(chain[0].fd, base)) {
        // Older Android releases use /data/user/0 as an OS alias of /data/data.
        // Match only this exact prefix substitution on the trusted filesDir fd.
        const char prefix[] = "/data/user/0/";
        if (strncmp(base, prefix, sizeof(prefix) - 1)) goto done;
        strcpy(expected, "/data/data/");
        strcat(expected, base + sizeof(prefix) - 1);
        if (!still_here(chain[0].fd, expected)) goto done;
    }
    for (int i = 0; i < depth; ++i) {
        size_t used = strlen(expected);
        if (used + 1 + strlen(names[i]) >= sizeof(expected)) goto done;
        expected[used] = '/';
        strcpy(expected + used + 1, names[i]);
        if (!child(&chain[last], names[i], mount, &chain[last + 1])) goto done;
        struct pin *p = &chain[++last];
        int file = preview && last == depth && last > 3;
        if ((file ? !S_ISREG(p->st.st_mode) : !S_ISDIR(p->st.st_mode)) ||
            !still_here(p->fd, expected) || (last == 2 && !app_owned(p->fd))) goto done;
    }
    if (preview && last == 3) goto done;
    result = preview ? text(&chain[last], output) : directory(&chain[last], mount, last == 3, output);
    if (!still_here(chain[last].fd, expected) || !app_owned(chain[2].fd)) result = -1;
    // A rename away and back can restore a pathname. Also check the pinned
    // ancestors' timestamps; never publish a result on detected churn.
    for (int i = 0; i <= last; ++i) if (!unchanged(&chain[i])) result = -1;
done:
    while (last >= 0) close(chain[last--].fd);
    return result;
}

static int copy_bytes(JNIEnv *env, jbyteArray bytes, char *out, size_t capacity) {
    if (!bytes) return 0;
    jsize n = (*env)->GetArrayLength(env, bytes);
    if (n < 1 || (size_t)n >= capacity) return 0;
    (*env)->GetByteArrayRegion(env, bytes, 0, n, (jbyte *)out);
    if ((*env)->ExceptionCheck(env) || memchr(out, 0, n)) return 0;
    out[n] = 0;
    return 1;
}

JNIEXPORT jbyteArray JNICALL Java_io_github_aqsama_fandroidterminal_runtime_linux_ReadOnlyNative_scan(
    JNIEnv *env, jobject self, jbyteArray jbase, jbyteArray jid, jbyteArray jguest, jboolean preview) {
    (void)self;
    char base[PATH_MAX], id[37], guest[PATH_MAX];
    if (!copy_bytes(env, jbase, base, sizeof(base)) || !copy_bytes(env, jid, id, sizeof(id)) ||
        !copy_bytes(env, jguest, guest, sizeof(guest))) return NULL;
    uint8_t *data = malloc(preview ? TEXT_LIMIT + 1 : DIRECTORY_LIMIT);
    if (!data) return NULL;
    int length = inspect(base, id, guest, preview, data);
    jbyteArray result = length < 0 ? NULL : (*env)->NewByteArray(env, length);
    if (result && length) (*env)->SetByteArrayRegion(env, result, 0, length, (const jbyte *)data);
    free(data);
    return result;
}
