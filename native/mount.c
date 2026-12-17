// Optional scratch bind. This program never reformats a volume, walks the
// Selvas tree, or changes ownership of an existing directory.
#define _GNU_SOURCE
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <sched.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mount.h>
#include <sys/stat.h>
#include <unistd.h>
#include "identities.h"

#define VOLUME "/mnt/selvas"
#define BLOCK "/dev/block/by-name/selvas"
#define FLASH "/storage/emulated/0"
#define LEAF "AstraDisk"
#define DST FLASH "/" LEAF
#define CHECK(x) do { if (!(x)) { fprintf(stderr, "Scratch check failed at line %d\n", __LINE__); return 1; } } while (0)

static int empty(int fd) {
    DIR *dir = fdopendir(dup(fd));
    if (!dir) return 0;
    struct dirent *entry;
    int ok = 1;
    errno = 0;
    while ((entry = readdir(dir))) {
        if (strcmp(entry->d_name, ".") && strcmp(entry->d_name, "..")) {
            ok = 0;
            break;
        }
    }
    if (errno) ok = 0;
    closedir(dir);
    return ok;
}

static int private_flash(void) {
    FILE *info = fopen("/proc/self/mountinfo", "re");
    if (!info) return 0;
    char line[4096];
    int ok = 0;
    while (fgets(line, sizeof line, info)) {
        if (strstr(line, " /storage/emulated "))
            ok = !strstr(line, " shared:") && strstr(line, " - fuse ");
        if (strstr(line, " " FLASH " ")) { ok = 0; break; }
    }
    fclose(info);
    return ok;
}

int main(int argc, char **argv) {
    int prepare = argc == 2 && !strcmp(argv[1], "prepare");
    CHECK(getuid() == 0 && (prepare || argc == 3) && load_owners() && names == bs6_names);
    int detach = !prepare && !strcmp(argv[2], "detach");
    int status = !prepare && !strcmp(argv[2], "status");
    CHECK(prepare || detach || status || !strcmp(argv[2], "attach"));
    if (!prepare && !detach) {
        CHECK(access(BASEDIR "/scratch", F_OK) == 0);
        CHECK(access(BASEDIR "/disabled", F_OK) && errno == ENOENT);
    }
    const int flags = O_RDONLY | O_DIRECTORY | O_CLOEXEC | O_NOFOLLOW;
    int volume = open(VOLUME, flags);
    struct stat parent, block, src, dest, proc, init;
    CHECK(volume >= 0 && !fstat(volume, &parent) && parent.st_uid == 0);
    CHECK(!stat(BLOCK, &block) && S_ISBLK(block.st_mode) && block.st_rdev == parent.st_dev);
    int created = 0;
    if (prepare) {
        if (!mkdirat(volume, LEAF, 0700)) created = 1;
        else CHECK(errno == EEXIST);
    }
    int source = openat(volume, LEAF, flags);
    CHECK(source >= 0 && !fstat(source, &src) && src.st_dev == parent.st_dev);
    if (created) {
        CHECK(src.st_uid == 0 && (src.st_mode & 07777) == 0700 && empty(source));
        CHECK(!fchown(source, owners[FM_ID], owners[MP_ID]) && !fchmod(source, 0710));
        CHECK(!fstat(source, &src));
    }
    CHECK(src.st_uid == owners[FM_ID] && src.st_gid == owners[MP_ID] && (src.st_mode & 07777) == 0710);
    if (prepare) return 0;

    char path[80], name[100] = {0}, *end;
    long pid = strtol(argv[1], &end, 10);
    CHECK(!*end && pid > 1 && pid <= 4194304);
    snprintf(path, sizeof path, "/proc/%ld", pid);
    int process = open(path, flags);
    CHECK(process >= 0 && !fstat(process, &proc));
    int ns = openat(process, "ns/mnt", O_RDONLY | O_CLOEXEC);
    CHECK(ns >= 0 && !fstat(ns, &parent) && !stat("/proc/1/ns/mnt", &init) && parent.st_ino != init.st_ino);
    int cmd = openat(process, "cmdline", O_RDONLY | O_CLOEXEC);
    CHECK(cmd >= 0 && read(cmd, name, sizeof name - 1) > 0);
    int player = !strcmp(name, names[MP_ID]) && proc.st_uid == owners[MP_ID];
    CHECK(player || (!strcmp(name, names[FM_ID]) && proc.st_uid == owners[FM_ID]));
    CHECK(!setns(ns, CLONE_NEWNS) && private_flash());
    // Linux requires both sides of a bind mount in the current namespace.
    // Reopen the source there and check that it is still the same directory.
    int local = open(VOLUME "/" LEAF, flags);
    CHECK(local >= 0 && !fstat(local, &parent));
    CHECK(parent.st_dev == src.st_dev && parent.st_ino == src.st_ino);
    int flash = open(FLASH, flags);
    CHECK(flash >= 0 && !fstat(flash, &parent));
    if (!detach && !status && mkdirat(flash, LEAF, 0700)) CHECK(errno == EEXIST);
    int target = openat(flash, LEAF, flags);
    if (target < 0 && errno == ENOENT && detach) return 0;
    CHECK(target >= 0 && !fstat(target, &dest));
    int same = dest.st_dev == src.st_dev && dest.st_ino == src.st_ino;
    if (detach) return same && umount2(DST, MNT_DETACH | UMOUNT_NOFOLLOW);
    if (status || same) return !same;
    CHECK(dest.st_dev == parent.st_dev && empty(target));
    char from[64], to[64];
    snprintf(from, sizeof from, "/proc/self/fd/%d", local);
    snprintf(to, sizeof to, "/proc/self/fd/%d", target);
    CHECK(!mount(from, to, NULL, MS_BIND, NULL));
    CHECK(!lstat(DST, &dest) && dest.st_dev == src.st_dev && dest.st_ino == src.st_ino);
    unsigned long options = MS_REMOUNT | MS_BIND | MS_NOSUID | MS_NODEV | MS_NOEXEC;
    if (mount(NULL, DST, NULL, options | (player ? MS_RDONLY : 0), NULL)) {
        perror("Scratch mount attributes");
        umount2(DST, MNT_DETACH | UMOUNT_NOFOLLOW);
        return 1;
    }
    return 0;
}
