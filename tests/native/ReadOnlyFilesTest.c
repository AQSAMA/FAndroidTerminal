// SPDX-License-Identifier: GPL-3.0-only
#include "../../core/runtime/src/main/cpp/read_only.c"
#include <assert.h>
#include <pthread.h>
#include <stdatomic.h>

static const char *id = "ee95f9ff-8b03-4df6-bc43-429fc5ae1a69";
static char base[] = "/tmp/guest-reader-XXXXXX";
static uint8_t output[DIRECTORY_LIMIT];
static atomic_int stop;
static int root;

static int folder(int parent, const char *name) {
    assert(!mkdirat(parent, name, 0700));
    int fd = openat(parent, name, O_DIRECTORY | O_RDONLY);
    assert(fd >= 0);
    return fd;
}

static void write_file(int parent, const char *name, const char *data) {
    int fd = openat(parent, name, O_CREAT | O_EXCL | O_WRONLY, 0600);
    assert(fd >= 0);
    ssize_t n = (ssize_t)strlen(data);
    assert(write(fd, data, n) == n);
    close(fd);
}

static int snapshot(const char *path, int preview) {
    return inspect(base, id, path, preview, output);
}

static void *switch_parent(void *unused) {
    (void)unused;
    while (!atomic_load(&stop)) {
        assert(!renameat(root, "src", root, "parked"));
        assert(!symlinkat("..", root, "src"));
        assert(!unlinkat(root, "src", 0));
        assert(!renameat(root, "parked", root, "src"));
    }
    return NULL;
}

int main(void) {
    assert(mkdtemp(base));
    int files = open(base, O_RDONLY | O_DIRECTORY);
    int env = folder(files, "environments");
    int instance = folder(env, id);
    root = folder(instance, "rootfs");
    int src = folder(root, "src");
    write_file(src, "notes", "hello");
    write_file(instance, "notes", "SECRET");
    assert(snapshot("/src/notes", 1) == 5 && !memcmp(output, "hello", 5));
    assert(snapshot("/src", 0) == 16 && output[0] == 0 && output[1] == 0 &&
           output[9] == 5 && output[10] == 5 && !memcmp(output + 11, "notes", 5));
    assert(snapshot("/src/notes", 0) == -1 && snapshot("/src", 1) == -1);
    assert(snapshot("/", 1) == -1 && snapshot("src", 0) == -1);
    assert(snapshot("/src//notes", 1) == -1 && snapshot("/src/../src/notes", 1) == -1);
    assert(snapshot("/./src", 0) == -1 && snapshot("/../notes", 1) == -1);
    assert(!symlinkat("../notes", root, "alias"));
    assert(!symlinkat("src", root, "linked"));
    assert(!linkat(instance, "notes", root, "hard", 0));
    assert(!mkfifoat(root, "pipe", 0600));
    write_file(root, ".l2s.file", "backing");
    write_file(root, ".proot.l2s.other", "backing");
    close(folder(root, "shared"));
    close(folder(root, "proc"));
    assert(snapshot("/alias", 1) == -1 && snapshot("/linked/notes", 1) == -1);
    assert(snapshot("/hard", 1) == -1 && snapshot("/pipe", 1) == -1);
    assert(snapshot("/.l2s.file", 1) == -1 && snapshot("/.proot.l2s.other", 1) == -1);
    assert(snapshot("/shared", 0) == -1 && snapshot("/proc", 0) == -1);
    assert(snapshot("/", 0) == 14 && output[0] == OMITTED && output[1] == 1 &&
           output[10] == 3 && !memcmp(output + 11, "src", 3));
    assert(!symlinkat("absent", instance, "root-access.pending"));
    assert(snapshot("/", 0) == -1 && snapshot("/src/notes", 1) == -1);
    assert(!unlinkat(instance, "root-access.pending", 0));
    assert(!renameat(instance, "rootfs", instance, "other"));
    assert(!symlinkat("other", instance, "rootfs"));
    assert(snapshot("/", 0) == -1);
    assert(!unlinkat(instance, "rootfs", 0));
    assert(!renameat(instance, "other", instance, "rootfs"));

    // Even an unchanged st_dev cannot override a mount-ID mismatch.
    struct pin parent = { .fd = root }, item;
    assert(!fstat(root, &parent.st));
    assert(!child(&parent, "src", mount_id(root) + 1, &item));

    int large = openat(root, "long", O_CREAT | O_EXCL | O_WRONLY, 0600);
    assert(large >= 0 && !ftruncate(large, TEXT_LIMIT));
    assert(snapshot("/long", 1) == TEXT_LIMIT);
    assert(!ftruncate(large, TEXT_LIMIT + 1) && snapshot("/long", 1) == -1);
    close(large);

    pthread_t worker;
    assert(!pthread_create(&worker, NULL, switch_parent, NULL));
    for (int i = 0; i < 500; ++i) {
        int n = snapshot("/src/notes", 1);
        assert(n == -1 || (n == 5 && !memcmp(output, "hello", 5)));
    }
    atomic_store(&stop, 1);
    assert(!pthread_join(worker, NULL));
    assert(snapshot("/src/notes", 1) == 5);

    const char *names[] = { "alias", "linked", "hard", "pipe", ".l2s.file", ".proot.l2s.other", "long", NULL };
    for (int i = 0; names[i]; ++i) assert(!unlinkat(root, names[i], 0));
    assert(!unlinkat(root, "shared", AT_REMOVEDIR) && !unlinkat(root, "proc", AT_REMOVEDIR));
    assert(!unlinkat(src, "notes", 0) && !unlinkat(root, "src", AT_REMOVEDIR));
    assert(!unlinkat(instance, "notes", 0) && !unlinkat(instance, "rootfs", AT_REMOVEDIR));
    assert(!unlinkat(env, id, AT_REMOVEDIR) && !unlinkat(files, "environments", AT_REMOVEDIR));
    close(src); close(root); close(instance); close(env); close(files);
    assert(!rmdir(base));
    puts("PASS: live guest path pinning, metadata guards, link/device rejection, preview cap and rename races");
}
