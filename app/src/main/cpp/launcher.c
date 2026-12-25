#include <jni.h>
#include <fcntl.h>
#include <signal.h>
#include <errno.h>
#include <sys/prctl.h>
#include <sys/wait.h>
#include <unistd.h>

// 仅启动 APK 中固定的内核。传入的管道和虚拟网卡仍归 Kotlin 所有，子进程复用副本。
JNIEXPORT jint JNICALL Java_dev_zheyue_engine_Child_spawn(
    JNIEnv *env, jobject self, jstring binary, jstring home, jint input, jint output, jint tun) {
    (void)self;
    const char *bin = (*env)->GetStringUTFChars(env, binary, NULL);
    if (!bin) return -1;
    const char *dir = (*env)->GetStringUTFChars(env, home, NULL);
    if (!dir) {
        (*env)->ReleaseStringUTFChars(env, binary, bin);
        return -1;
    }
    pid_t parent = getpid();
    pid_t pid = fork();
    if (pid == 0) {
        // fork 后不触碰 JVM 和分配器。父进程意外退出时同步释放隧道，避免残留网络路由。
        if (prctl(PR_SET_PDEATHSIG, SIGKILL) < 0 || getppid() != parent) _exit(124);
        if (dup2(input, STDIN_FILENO) < 0 || dup2(output, STDOUT_FILENO) < 0 ||
            dup2(output, STDERR_FILENO) < 0) _exit(125);
        if (tun >= 0 && (dup2(tun, 3) < 0 || fcntl(3, F_SETFD, 0) < 0)) _exit(126);
        char *const args[] = {(char*)bin, "-d", (char*)dir, "-f", "-", NULL};
        char *const vars[] = {"PATH=/system/bin", "GOMAXPROCS=2", NULL};
        execve(bin, args, vars);
        _exit(127);
    }
    (*env)->ReleaseStringUTFChars(env, home, dir);
    (*env)->ReleaseStringUTFChars(env, binary, bin);
    return pid;
}

// 只回收本应用创建的子进程；轮询模式 0 表示它还在运行。
JNIEXPORT jint JNICALL Java_dev_zheyue_engine_Child_reap(
    JNIEnv *env, jobject self, jint pid, jboolean block) {
    (void)env; (void)self;
    if (pid <= 0) return -1;
    int status = 0;
    pid_t got;
    do { got = waitpid(pid, &status, block ? 0 : WNOHANG); } while (got < 0 && errno == EINTR);
    if (got <= 0) return got;
    return WIFEXITED(status) ? 1 + WEXITSTATUS(status) : 256 + WTERMSIG(status);
}
