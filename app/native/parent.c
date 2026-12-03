// A killed Android process cannot run onDestroy. Terminate its inference worker in-kernel.
#include <signal.h>
#include <stdlib.h>
#include <sys/prctl.h>
#include <unistd.h>

__attribute__((constructor)) static void tie_to_parent(void) {
    const char *expected = getenv("RICO_PARENT_PID");
    if (expected == NULL) return;  // Standalone command-line diagnostics.
    char *end;
    long pid = strtol(expected, &end, 10);
    if (*end != '\0' || pid <= 1 || prctl(PR_SET_PDEATHSIG, SIGKILL) || getppid() != pid)
        _exit(125);
}

#include <stdio.h>
#include <sys/resource.h>

__attribute__((destructor)) static void save_peak_rss(void) {
    struct rusage usage;
    if (!getenv("RICO_PARENT_PID") || getrusage(RUSAGE_SELF, &usage) != 0) return;
    FILE *file = fopen("peak-rss-kib", "w");
    if (file) {
        fprintf(file, "%ld\n", usage.ru_maxrss);
        fclose(file);
    }
}
