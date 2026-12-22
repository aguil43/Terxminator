// El comando `aurx` de la shell local. No decide nada: pasa sus argumentos a la app por el socket
// $AURX_DIR/aurx.sock y muestra lo que responde. El protocolo está descrito en Protocol.kt.
#define _POSIX_C_SOURCE 200809L
#include <errno.h>
#include <limits.h>
#include <signal.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <unistd.h>

#define MAX_FRAME 65536
#define MAX_ANSWER 4096

static int fail(const char *message) {
    fprintf(stderr, "aurx: %s\n", message);
    return 1;
}

static int write_all(int fd, const void *data, size_t size) {
    const char *next = data;
    while (size > 0) {
        ssize_t count = write(fd, next, size);
        if (count < 0) {
            if (errno == EINTR) continue;
            return -1;
        }
        next += count;
        size -= (size_t) count;
    }
    return 0;
}

static int read_all(int fd, void *data, size_t size) {
    char *next = data;
    while (size > 0) {
        ssize_t count = read(fd, next, size);
        if (count < 0 && errno == EINTR) continue;
        if (count <= 0) return -1;
        next += count;
        size -= (size_t) count;
    }
    return 0;
}

static int send_frame(int fd, char type, const void *data, size_t size) {
    unsigned char header[5] = {
        (unsigned char) type,
        (unsigned char) (size >> 24), (unsigned char) (size >> 16),
        (unsigned char) (size >> 8), (unsigned char) size,
    };
    if (write_all(fd, header, sizeof header) != 0) return -1;
    return write_all(fd, data, size);
}

static int connect_to_app(const char *directory) {
    struct sockaddr_un address = {.sun_family = AF_UNIX};
    int length = snprintf(address.sun_path, sizeof address.sun_path, "%s/aurx.sock", directory);
    if (length < 0 || (size_t) length >= sizeof address.sun_path) return -1;
    int fd = socket(AF_UNIX, SOCK_STREAM, 0);
    if (fd < 0) return -1;
    if (connect(fd, (struct sockaddr *) &address, sizeof address) != 0) {
        close(fd);
        return -1;
    }
    return fd;
}

// Si la app cierra antes de leerlo todo, lo que tenga que decir se lee igual después.
static void send_request(int fd, int argc, char **argv) {
    char cwd[PATH_MAX];
    if (getcwd(cwd, sizeof cwd) == NULL) cwd[0] = '\0'; // la carpeta se ha borrado
    const char *terminal = isatty(STDIN_FILENO) && isatty(STDOUT_FILENO) ? "1" : "0";
    if (write_all(fd, "AURX1\n", 6) != 0) return;
    if (send_frame(fd, 'D', cwd, strlen(cwd)) != 0) return;
    if (send_frame(fd, 'T', terminal, 1) != 0) return;
    for (int i = 1; i < argc; i++) {
        if (send_frame(fd, 'A', argv[i], strlen(argv[i])) != 0) return;
    }
    send_frame(fd, 'G', "", 0);
}

// Una línea de stdin, sin el salto; vacía si se acaba la entrada. Byte a byte para no consumir de más.
static size_t read_answer(char *answer) {
    size_t length = 0;
    for (;;) {
        char c;
        ssize_t count = read(STDIN_FILENO, &c, 1);
        if (count < 0 && errno == EINTR) continue;
        if (count <= 0) return count == 0 && length > 0 ? length : 0;
        if (c == '\n') return length;
        if (length < MAX_ANSWER) answer[length++] = c;
    }
}

int main(int argc, char **argv) {
    static char data[MAX_FRAME];
    signal(SIGPIPE, SIG_IGN); // una tubería cerrada se ve como error de escritura

    const char *directory = getenv("AURX_DIR");
    if (directory == NULL || directory[0] == '\0') return fail("falta AURX_DIR: ejecútalo en una shell de Terxminator");
    for (int i = 1; i < argc; i++) {
        if (strlen(argv[i]) > MAX_FRAME) return fail("argumento demasiado largo");
    }
    int fd = connect_to_app(directory);
    if (fd < 0) return fail("Terxminator no responde");
    send_request(fd, argc, argv);

    for (;;) {
        unsigned char header[5];
        if (read_all(fd, header, sizeof header) != 0) break;
        uint32_t size = (uint32_t) header[1] << 24 | (uint32_t) header[2] << 16 |
                        (uint32_t) header[3] << 8 | (uint32_t) header[4];
        if (size > MAX_FRAME || read_all(fd, data, size) != 0) break;
        switch (header[0]) {
            case 'O':
                if (write_all(STDOUT_FILENO, data, size) != 0) return 1;
                break;
            case 'E':
                if (write_all(STDERR_FILENO, data, size) != 0) return 1;
                break;
            case 'Q': {
                char answer[MAX_ANSWER];
                // A stderr, para que se vea aunque la salida esté redirigida.
                if (write_all(STDERR_FILENO, data, size) != 0) return 1;
                size_t length = read_answer(answer);
                if (send_frame(fd, 'R', answer, length) != 0) return fail("Terxminator no responde");
                break;
            }
            case 'X':
                if (size != 1) return fail("Terxminator no responde");
                return (unsigned char) data[0];
            default:
                return fail("respuesta que este cliente no entiende");
        }
    }
    return fail("Terxminator no responde");
}
