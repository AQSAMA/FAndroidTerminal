// SPDX-License-Identifier: GPL-3.0-only
// Exercise only path and lease helpers, without mounting, namespaces or privilege.
#include "../../core/runtime/src/main/cpp/chroot.c"
#include <dirent.h>
#include <time.h>

struct Fixture {
    char directory[64];
    char root[4096];
    char marker[4096];
    char lock[4096];
    char external[4096];
};

static struct Fixture fixture = { .directory = "/tmp/fandroid-chroot-XXXXXX" };
static const char *scenario = "fixture setup";
static int fixture_exists;

static void check_at(int condition, const char *expression, int line) {
    if (condition) return;
    int saved = errno;
    fprintf(stderr, "FAIL %s (line %d): %s [errno=%d: %s]\n",
        scenario, line, expression, saved, strerror(saved));
    exit(EXIT_FAILURE);
}

#define CHECK(condition) check_at(!!(condition), #condition, __LINE__)

static void path_join(char out[4096], const char *base, const char *name) {
    int n = snprintf(out, 4096, "%s/%s", base, name);
    CHECK(n >= 0 && n < 4096);
}

static int delete_entry(const char *path, const struct stat *status, int kind, struct FTW *walk) {
    (void)status; (void)kind; (void)walk;
    return remove(path);
}

static void cleanup_fixture(void) {
    if (fixture_exists && nftw(fixture.directory, delete_entry, 16, FTW_DEPTH | FTW_PHYS) != 0)
        perror("cleanup temporary chroot fixture");
}

static void create_file(const char *path) {
    int fd = open(path, O_CREAT | O_EXCL | O_WRONLY | O_CLOEXEC, 0600);
    CHECK(fd >= 0);
    CHECK(write(fd, "fixture", 7) == 7);
    CHECK(!close(fd));
}

static void setup(void) {
    CHECK(mkdtemp(fixture.directory) != NULL);
    fixture_exists = 1;
    CHECK(!atexit(cleanup_fixture));
    path_join(fixture.root, fixture.directory, "rootfs");
    path_join(fixture.marker, fixture.directory, "root-access.pending");
    path_join(fixture.lock, fixture.directory, "root-access.lock");
    path_join(fixture.external, fixture.directory, "outside");
    CHECK(!mkdir(fixture.root, 0700));
    CHECK(!mkdir(fixture.external, 0700));
    owner = getuid();
}

static void require_kind(const char *path, mode_t kind) {
    struct stat st;
    CHECK(!lstat(path, &st));
    CHECK((st.st_mode & S_IFMT) == kind);
}

static void require_absent(const char *path) {
    struct stat st;
    errno = 0;
    CHECK(lstat(path, &st) == -1 && errno == ENOENT);
}

static size_t descriptor_count(void) {
    DIR *open = opendir("/proc/self/fd");
    CHECK(open != NULL);
    size_t count = 0;
    while (readdir(open)) count++;
    CHECK(!closedir(open));
    return count;
}

static void reject_root(const char *root, int repair) {
    size_t before = descriptor_count();
    struct Recovery test = { .lock = 999 };
    CHECK(reserve(&test, root, repair) == -1);
    CHECK(test.lock == -1);
    CHECK(descriptor_count() == before);
}

/** Bound negative tests that deliberately put a FIFO or exit-on-error path in front of C. */
static void require_child_status(pid_t pid, int code) {
    CHECK(pid > 0);
    int status = 0;
    for (int attempt = 0; attempt < 300; ++attempt) {
        pid_t got = waitpid(pid, &status, WNOHANG);
        if (got == pid) {
            if (!WIFEXITED(status) || WEXITSTATUS(status) != code)
                fprintf(stderr, "child %ld: expected %d, wait status %#x\n", (long)pid, code, status);
            CHECK(WIFEXITED(status) && WEXITSTATUS(status) == code);
            return;
        }
        CHECK(got == 0 || (got == -1 && errno == EINTR));
        nanosleep(&(struct timespec){ .tv_nsec = 10000000 }, NULL);
    }
    kill(pid, SIGKILL);
    while (waitpid(pid, &status, 0) == -1 && errno == EINTR) {}
    check_at(0, "bounded child fixture did not finish", __LINE__);
}

static void reject_fifo_reservation(void) {
    pid_t pid = fork();
    CHECK(pid >= 0);
    if (!pid) {
        // Child diagnostics may use exit(), but must not remove the parent's fixture.
        fixture_exists = 0;
        reject_root(fixture.root, 0);
        _exit(0);
    }
    require_child_status(pid, 0);
}

static void lease_and_recovery(void) {
    scenario = "shared leases, final ownership and failed-recovery retry";
    struct Recovery first, last, rival;
    CHECK(reserve(&rival, fixture.root, 1) == 0); // nothing to repair
    CHECK(rival.lock == -1);
    CHECK(reserve(&first, fixture.root, 0) == 1);
    CHECK(reserve(&last, fixture.root, 0) == 1);
    require_kind(fixture.marker, S_IFREG);
    reject_root(fixture.root, 1); // no repair over live shared leases
    CHECK(cleanupLease(first.lock) != 0);
    CHECK(!close(first.lock));
    require_kind(fixture.marker, S_IFREG); // The departing non-final holder did not erase it.
    CHECK(!cleanupLease(last.lock));
    reject_root(fixture.root, 0); // no new lease during exclusive repair

    char missing[4096];
    path_join(missing, fixture.root, "unavailable");
    CHECK(recoverOwnership(&last, missing) == 125);
    CHECK(last.lock == -1);
    require_kind(fixture.marker, S_IFREG);

    // A dangling link would make a following walk fail. A confined fixture
    // link to a sibling represents a referent outside the recovered rootfs.
    char dangling[4096], external_link[4096], sentinel[4096];
    path_join(dangling, fixture.root, "dangling");
    path_join(external_link, fixture.root, "external");
    path_join(sentinel, fixture.external, "sentinel");
    create_file(sentinel);
    struct stat original;
    CHECK(!stat(sentinel, &original));
    CHECK(!symlink("not-present", dangling));
    CHECK(!symlink(fixture.external, external_link));
    CHECK(reserve(&rival, fixture.root, 1) == 1);
    CHECK(!recoverOwnership(&rival, fixture.root));
    CHECK(rival.lock == -1);
    require_absent(fixture.marker);
    require_kind(dangling, S_IFLNK);
    require_kind(external_link, S_IFLNK);
    struct stat unchanged;
    CHECK(!stat(sentinel, &unchanged));
    CHECK(unchanged.st_ino == original.st_ino && unchanged.st_mode == original.st_mode);
    CHECK(unchanged.st_ctim.tv_sec == original.st_ctim.tv_sec &&
        unchanged.st_ctim.tv_nsec == original.st_ctim.tv_nsec);
    CHECK(reserve(&rival, fixture.root, 1) == 0);
    puts("PASS: shared leases, failed recovery keeps marker, retry succeeds without following links");
}

static void invalid_metadata(void) {
    scenario = "mount ownership marker validation";
    CHECK(!symlink(fixture.external, fixture.marker));
    reject_root(fixture.root, 1);
    require_kind(fixture.marker, S_IFLNK);
    CHECK(!unlink(fixture.marker));

    CHECK(!mkfifo(fixture.marker, 0600));
    reject_fifo_reservation();
    require_kind(fixture.marker, S_IFIFO);
    CHECK(!unlink(fixture.marker));

    char alias[4096];
    path_join(alias, fixture.external, "metadata-alias");
    create_file(alias);
    CHECK(!link(alias, fixture.marker));
    reject_root(fixture.root, 0); // The lock is clean; this specifically checks the marker.
    CHECK(!unlink(fixture.marker));

    scenario = "lock metadata and linked root refusal";
    CHECK(!unlink(fixture.lock));
    CHECK(!link(alias, fixture.lock));
    reject_root(fixture.root, 0);
    require_absent(fixture.marker);
    CHECK(!unlink(fixture.lock));
    CHECK(!symlink(alias, fixture.lock));
    reject_root(fixture.root, 0);
    CHECK(!unlink(fixture.lock));
    CHECK(!mkfifo(fixture.lock, 0600));
    reject_fifo_reservation();
    CHECK(!unlink(fixture.lock));

    char linked_root[4096];
    path_join(linked_root, fixture.directory, "linked-root");
    CHECK(!symlink(fixture.external, linked_root));
    reject_root(linked_root, 0);
    reject_root("rootfs", 0);
    require_absent(fixture.lock);
    puts("PASS: symlink, FIFO, hard-link and nonabsolute ownership metadata are rejected");
}

static void mount_target_paths(void) {
    scenario = "mountpoint path creation and symlink refusal (no mount)";
    char device[4096], same_path[4096];
    path_join(device, fixture.root, "dev");
    pid_t builder = fork();
    CHECK(builder >= 0);
    if (!builder) {
        target(fixture.root, "dev", same_path);
        _exit(0);
    }
    require_child_status(builder, 0);
    require_kind(device, S_IFDIR);
    CHECK(!rmdir(device));
    CHECK(!symlink(fixture.external, device));
    pid_t reject = fork();
    CHECK(reject >= 0);
    if (!reject) {
        target(fixture.root, "dev", same_path);
        _exit(0);
    }
    require_child_status(reject, 125);
    require_kind(device, S_IFLNK);
    require_kind(fixture.external, S_IFDIR);
    puts("PASS: mountpoint helper creates real directory and refuses symlink target");
}

int main(void) {
    setup();
    lease_and_recovery();
    invalid_metadata();
    mount_target_paths();
    return EXIT_SUCCESS;
}
