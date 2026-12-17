// Synthetic mountinfo records, plus optional stdin mode for read-only checks.
#include "../native/mountinfo.h"
#define EMULATED "101 21 0:9 / /storage/emulated rw,nosuid,nodev master:1 - fuse /dev/fuse rw\n"
#define USER "102 101 0:9 /0 /storage/emulated/0 rw,nosuid,nodev master:2 - fuse /dev/fuse rw\n"
#define SHARED "102 101 0:9 /0 /storage/emulated/0 rw shared:6 - fuse /dev/fuse rw\n"
#define WRONG "102 101 0:9 /0 /storage/emulated/0 rw - ext4 /dev/disk rw\n"
#define NETWORK "103 101 0:7 / /storage/emulated/0/AstraNetwork ro - fuse AstraNetwork rw\n"
#define OCCUPIED "103 101 0:8 / /storage/emulated/0/AstraNetwork rw - fuse other rw\n"
#define FAKE "103 101 0:8 /storage/emulated/0/AstraNetwork /other rw - fuse AstraNetwork rw\n"
#define UNRELATED "90 2 0:3 / /system ro shared:7 - ext4 /dev/disk ro\n"

int main(int argc, char **argv) {
    if (argc == 2 && !strcmp(argv[1], "--stdin")) {
        printf("%d\n", network_target(stdin));
        return 0;
    }
    const struct {const char *input; int want;} tests[] = {
        {EMULATED, 0}, {USER, 0}, {EMULATED USER, 0}, {EMULATED SHARED, -1},
        {EMULATED WRONG, -1}, {USER EMULATED, 0}, {UNRELATED EMULATED NETWORK, 1},
        {USER NETWORK, 1}, {EMULATED OCCUPIED, -1}, {USER FAKE, 0}, {EMULATED USER USER, -1},
        {NETWORK, -1}, {EMULATED NETWORK NETWORK, -1}, {EMULATED "truncated", -1},
        {EMULATED "broken\n", -1}, {UNRELATED, -1}
    };
    size_t n = sizeof tests / sizeof tests[0];
    for (size_t i=0; i<n; i++) {
        FILE *stream = tmpfile();
        if (!stream || fputs(tests[i].input, stream) < 0) return 2;
        rewind(stream);
        int got = network_target(stream);
        fclose(stream);
        if (got != tests[i].want) {
            fprintf(stderr, "Mount case %zu expected %d, got %d\n", i, tests[i].want, got);
            return 1;
        }
    }
    printf("Passed %zu mount layout checks.\n", n);
    return 0;
}
