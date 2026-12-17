/*
 * Minimal setsid(1) for Android releases whose /system/bin has none (Android 5 and 6 ship
 * toolbox without setsid; toybox's arrived in Android 7). Installed as libsetsid.so and used by
 * Setsid.kt only when /system/bin/setsid is missing.
 *
 *   libsetsid.so [-w] program [args...]
 *
 * Always behaves like toybox's `setsid -w`: it forks, the child starts a new session and execs
 * the program, and this process stays behind, waits for it and exits with its status.
 *
 * It must not setsid() itself: Android 5's java.lang.ProcessManager reaps children with
 * waitpid(0, ...), which only sees children in the app's own process group, so a child that left
 * the group is never reaped and Process.waitFor() blocks forever. Setsid.resolveGroup finds the
 * forked child as the session leader whose parent is this process.
 *
 * SIGTERM, SIGINT, SIGHUP and SIGQUIT sent to this process are forwarded to the child's process
 * group, and the child gets SIGKILL if this process dies, so killing either one stops the program.
 */
#include <errno.h>
#include <signal.h>
#include <stdio.h>
#include <string.h>
#include <sys/prctl.h>
#include <sys/wait.h>
#include <unistd.h>

static volatile pid_t child;

static void forward(int sig) {
    if (child > 0) kill(-child, sig);
}

int main(int argc, char **argv) {
    int i = 1;
    if (i < argc && strcmp(argv[i], "-w") == 0) i++;
    if (i >= argc) {
        fprintf(stderr, "usage: setsid [-w] program [args...]\n");
        return 1;
    }

    pid_t parent = getpid();
    pid_t pid = fork();
    if (pid < 0) {
        perror("setsid: fork");
        return 1;
    }
    if (pid == 0) {
        prctl(PR_SET_PDEATHSIG, SIGKILL);
        if (getppid() != parent) _exit(1); /* the parent is already gone */
        if (setsid() < 0) {
            perror("setsid");
            _exit(1);
        }
        execvp(argv[i], argv + i);
        fprintf(stderr, "setsid: %s: %s\n", argv[i], strerror(errno));
        _exit(127);
    }

    child = pid;
    struct sigaction sa;
    memset(&sa, 0, sizeof sa);
    sa.sa_handler = forward;
    sigaction(SIGTERM, &sa, NULL);
    sigaction(SIGINT, &sa, NULL);
    sigaction(SIGHUP, &sa, NULL);
    sigaction(SIGQUIT, &sa, NULL);

    int status;
    while (waitpid(pid, &status, 0) < 0) {
        if (errno != EINTR) {
            perror("setsid: waitpid");
            return 1;
        }
    }
    if (WIFEXITED(status)) return WEXITSTATUS(status);
    if (WIFSIGNALED(status)) return 128 + WTERMSIG(status);
    return 1;
}
