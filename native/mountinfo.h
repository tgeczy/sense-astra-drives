// Parse only mount points under Flashdisk. A shared ancestor may coexist
// with a private FUSE mount for user 0. Check the closest covering mount.
#ifndef ASTRA_MOUNTINFO_H
#define ASTRA_MOUNTINFO_H
#include <stdio.h>
#include <string.h>

#define PARENT "/storage/emulated/0"
#define LEAF "AstraNetwork"
#define TARGET PARENT "/" LEAF
#define SRC "AstraNetwork"

static int network_target(FILE *stream) {
    char line[8192];
    int depth = 0, eligible = 0, target = 0;
    while (fgets(line, sizeof line, stream)) {
        if (!strchr(line, '\n')) return -1;
        // mountinfo field 5 is the mount point. Paths in earlier fields,
        // including the bind source root, must not influence this decision.
        char *path = line;
        for (int field=1; field<5; ++field) {
            char *next = strchr(path, ' ');
            if (!next || next == path) return -1;
            path = next + 1;
        }
        char *save = strchr(path, ' ');
        if (!save) return -1;
        *save++ = '\0';
        int current = !strcmp(path, PARENT) ? 2 : !strcmp(path, "/storage/emulated") ? 1 : 0;
        if (!current && strcmp(path, TARGET)) continue;
        const char *type = strstr(save, " - ");
        if (!type) return -1;
        const char *shared = strstr(save, " shared:");
        int private_mount = !shared || shared > type;
        if (current) {
            if (current > depth) {
                depth = current;
                eligible = private_mount && !strncmp(type, " - fuse ", sizeof(" - fuse ")-1);
            } else if (current == depth) {
                // An ambiguous stack of mounts is unsafe to cover.
                eligible = 0;
            }
        } else {
            if (target || !private_mount || strncmp(type, " - fuse " SRC " ", sizeof(" - fuse " SRC " ")-1))
                return -1;
            target = 1;
        }
    }
    return eligible && !ferror(stream) ? target : -1;
}
#endif
