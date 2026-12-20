// Terminales locales (PTY). Solo llamadas al sistema; las decisiones están en NativePty.kt.
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <poll.h>
#include <signal.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <sys/eventfd.h>
#include <sys/ioctl.h>
#include <sys/resource.h>
#include <sys/wait.h>
#include <termios.h>
#include <unistd.h>

#define JNI(type, name) JNIEXPORT type JNICALL Java_dev_terxminator_pty_PtyCalls_##name

// Valores compartidos con PtyCalls en NativePty.kt.
#define READ_END (-1)
#define READ_WOKEN (-2)

static void free_strings(char **strings) {
    if (strings == NULL) return;
    for (char **s = strings; *s != NULL; s++) free(*s);
    free(strings);
}

/** Copia de un byte[][] como vector de cadenas terminado en NULL. */
static char **copy_strings(JNIEnv *env, jobjectArray array) {
    jsize count = (*env)->GetArrayLength(env, array);
    char **result = calloc((size_t) count + 1, sizeof(char *));
    if (result == NULL) return NULL;
    for (jsize i = 0; i < count; i++) {
        jbyteArray bytes = (*env)->GetObjectArrayElement(env, array, i);
        jsize length = (*env)->GetArrayLength(env, bytes);
        result[i] = calloc((size_t) length + 1, 1);
        if (result[i] == NULL) {
            free_strings(result);
            return NULL;
        }
        (*env)->GetByteArrayRegion(env, bytes, 0, length, (jbyte *) result[i]);
        (*env)->DeleteLocalRef(env, bytes);
    }
    return result;
}

/**
 * Entre fork y exec solo valen funciones async-signal-safe: otro hilo pudo dejar tomado un cerrojo,
 * p. ej. el de malloc. Por eso todo lo que se usa aquí llega ya preparado.
 */
static _Noreturn void run_child(const char *terminal, const char *path, char **argv, char **envp,
                                const char *cwd, int max_fd, int report) {
    // La máquina virtual bloquea e ignora señales, y exec lo conservaría.
    for (int s = 1; s < NSIG; s++) signal(s, SIG_DFL);
    sigset_t none;
    sigemptyset(&none);
    sigprocmask(SIG_SETMASK, &none, NULL);

    setsid();
    int slave = open(terminal, O_RDWR);
    if (slave < 0 || ioctl(slave, TIOCSCTTY, 0) < 0) goto failed;
    for (int fd = 0; fd <= 2; fd++) {
        if (dup2(slave, fd) < 0) goto failed;
    }
    // Nada de la app (base de datos, conexiones) debe llegar a la shell.
    for (int fd = 3; fd < max_fd; fd++) fcntl(fd, F_SETFD, FD_CLOEXEC);
    if (chdir(cwd) < 0) goto failed;
    execve(path, argv, envp);
failed:;
    int error = errno;
    while (write(report, &error, sizeof error) < 0 && errno == EINTR) {}
    _exit(127);
}

/** Devuelve 0 y rellena result con {pid, master, wake}, o devuelve errno. */
JNI(jint, start)(JNIEnv *env, jclass cls, jbyteArray jpath, jobjectArray jargv, jobjectArray jenv,
                 jbyteArray jcwd, jint cols, jint rows, jintArray result) {
    (void) cls;
    int error = 0, master = -1, wake = -1;
    int report[2] = {-1, -1};
    char terminal[64];
    char *path = NULL, *cwd = NULL;
    char **argv = copy_strings(env, jargv), **envp = copy_strings(env, jenv);
    jsize path_length = (*env)->GetArrayLength(env, jpath), cwd_length = (*env)->GetArrayLength(env, jcwd);
    path = calloc((size_t) path_length + 1, 1);
    cwd = calloc((size_t) cwd_length + 1, 1);
    if (argv == NULL || envp == NULL || path == NULL || cwd == NULL) {
        error = ENOMEM;
        goto done;
    }
    (*env)->GetByteArrayRegion(env, jpath, 0, path_length, (jbyte *) path);
    (*env)->GetByteArrayRegion(env, jcwd, 0, cwd_length, (jbyte *) cwd);

    master = posix_openpt(O_RDWR | O_NOCTTY | O_CLOEXEC);
    if (master < 0 || grantpt(master) < 0 || unlockpt(master) < 0) goto failed;
    if ((error = ptsname_r(master, terminal, sizeof terminal)) != 0) goto done;
    if (fcntl(master, F_SETFL, O_NONBLOCK) < 0) goto failed;

    struct termios modes;
    if (tcgetattr(master, &modes) == 0) {
        modes.c_iflag |= IUTF8; // borrar una ñ quita el carácter entero
        tcsetattr(master, TCSANOW, &modes);
    }
    struct winsize size = {.ws_row = (unsigned short) rows, .ws_col = (unsigned short) cols};
    ioctl(master, TIOCSWINSZ, &size);

    wake = eventfd(0, EFD_CLOEXEC | EFD_NONBLOCK);
    if (wake < 0 || pipe2(report, O_CLOEXEC) < 0) goto failed;

    struct rlimit limit;
    int max_fd = 65536;
    if (getrlimit(RLIMIT_NOFILE, &limit) == 0 && limit.rlim_cur < (rlim_t) max_fd) max_fd = (int) limit.rlim_cur;

    // Señales bloqueadas: en el hijo no debe ejecutarse ningún manejador de la máquina virtual.
    sigset_t all, previous;
    sigfillset(&all);
    pthread_sigmask(SIG_SETMASK, &all, &previous);
    pid_t pid = fork();
    if (pid == 0) run_child(terminal, path, argv, envp, cwd, max_fd, report[1]);
    int fork_error = errno;
    pthread_sigmask(SIG_SETMASK, &previous, NULL);
    if (pid < 0) {
        error = fork_error;
        goto done;
    }

    // Se cierra sin escribir nada cuando exec funciona.
    close(report[1]);
    report[1] = -1;
    ssize_t got;
    while ((got = read(report[0], &error, sizeof error)) < 0 && errno == EINTR) {}
    if (got > 0) {
        while (waitpid(pid, NULL, 0) < 0 && errno == EINTR) {}
        goto done;
    }
    error = 0;
    jint values[3] = {pid, master, wake};
    (*env)->SetIntArrayRegion(env, result, 0, 3, values);
    goto done;

failed:
    error = errno;
done:
    if (report[0] >= 0) close(report[0]);
    if (report[1] >= 0) close(report[1]);
    if (error != 0) {
        if (master >= 0) close(master);
        if (wake >= 0) close(wake);
    }
    free(path);
    free(cwd);
    free_strings(argv);
    free_strings(envp);
    return error;
}

/**
 * Espera salida. READ_END si ya nadie tiene abierto el terminal; READ_WOKEN si wake está activado y
 * no queda nada por leer.
 */
JNI(jint, read)(JNIEnv *env, jclass cls, jint master, jint wake, jbyteArray buffer) {
    (void) cls;
    char data[16384];
    jsize capacity = (*env)->GetArrayLength(env, buffer);
    size_t wanted = (size_t) capacity < sizeof data ? (size_t) capacity : sizeof data;
    for (;;) {
        ssize_t count = read(master, data, wanted);
        if (count > 0) {
            (*env)->SetByteArrayRegion(env, buffer, 0, (jsize) count, (jbyte *) data);
            return (jint) count;
        }
        if (count == 0) return READ_END;
        if (errno == EINTR) continue;
        if (errno != EAGAIN) return READ_END; // EIO
        struct pollfd fds[2] = {{.fd = master, .events = POLLIN}, {.fd = wake, .events = POLLIN}};
        if (poll(fds, 2, -1) < 0 && errno != EINTR) return READ_END;
        if (fds[1].revents != 0 && fds[0].revents == 0) return READ_WOKEN;
    }
}

/** Escribe todo, salvo que el terminal se cierre o se active wake. */
JNI(void, write)(JNIEnv *env, jclass cls, jint master, jint wake, jbyteArray bytes) {
    (void) cls;
    jsize length = (*env)->GetArrayLength(env, bytes);
    char data[4096];
    jsize done = 0;
    while (done < length) {
        jsize size = length - done < (jsize) sizeof data ? length - done : (jsize) sizeof data;
        (*env)->GetByteArrayRegion(env, bytes, done, size, (jbyte *) data);
        ssize_t count = write(master, data, (size_t) size);
        if (count >= 0) {
            done += (jsize) count;
            continue;
        }
        if (errno == EINTR) continue;
        if (errno != EAGAIN) return;
        struct pollfd fds[2] = {{.fd = master, .events = POLLOUT}, {.fd = wake, .events = POLLIN}};
        if (poll(fds, 2, -1) < 0 && errno != EINTR) return;
        if (fds[1].revents != 0) return;
    }
}

/** El kernel avisa con SIGWINCH al programa en primer plano. */
JNI(void, resize)(JNIEnv *env, jclass cls, jint master, jint cols, jint rows) {
    (void) env, (void) cls;
    struct winsize size = {.ws_row = (unsigned short) rows, .ws_col = (unsigned short) cols};
    ioctl(master, TIOCSWINSZ, &size);
}

/** Espera a que termine sin recogerlo: hasta reap, su pid no se reutiliza. */
JNI(void, awaitExit)(JNIEnv *env, jclass cls, jint pid) {
    (void) env, (void) cls;
    siginfo_t info;
    while (waitid(P_PID, (id_t) pid, &info, WEXITED | WNOWAIT) < 0 && errno == EINTR) {}
}

/** Código de salida, o 128 + señal como hacen las shells. */
JNI(jint, reap)(JNIEnv *env, jclass cls, jint pid) {
    (void) env, (void) cls;
    int status;
    while (waitpid(pid, &status, 0) < 0) {
        if (errno != EINTR) return -1;
    }
    return WIFSIGNALED(status) ? 128 + WTERMSIG(status) : WEXITSTATUS(status);
}

/** pid negativo: todo el grupo. */
JNI(void, signal)(JNIEnv *env, jclass cls, jint pid, jint number) {
    (void) env, (void) cls;
    kill(pid, number);
}

JNI(void, wake)(JNIEnv *env, jclass cls, jint wake) {
    (void) env, (void) cls;
    uint64_t one = 1;
    while (write(wake, &one, sizeof one) < 0 && errno == EINTR) {}
}

JNI(void, close)(JNIEnv *env, jclass cls, jint fd) {
    (void) env, (void) cls;
    close(fd);
}

JNI(jstring, describe)(JNIEnv *env, jclass cls, jint error) {
    (void) cls;
    return (*env)->NewStringUTF(env, strerror(error));
}
