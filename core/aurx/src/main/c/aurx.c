// El comando `aurx` de la shell local. No decide nada: pasa sus argumentos a la app por el socket
// $AURX_DIR/aurx.sock y muestra lo que responde. El protocolo está descrito en Protocol.kt.
//
// Llamado con otro nombre es el lanzador de un comando de paquete: Android no deja ejecutar los scripts de
// la carpeta personal, así que abre con la shell del sistema el de $AURX_DIR/commands/<nombre>. Tampoco
// deja ejecutar los programas, pero sí que los abra su cargador, linker64.
#define _XOPEN_SOURCE 700
#include <errno.h>
#include <fcntl.h>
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
#define MAX_NAME 64
// La cambian los tests al compilar para el PC; no se lee del entorno.
#ifndef AURX_SHELL
#define AURX_SHELL "/system/bin/sh"
#endif
#ifndef AURX_LINKER
#define AURX_LINKER "/system/bin/linker64"
#endif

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

// La regla de nombres de paquetes y comandos (Rules.kt): sin ella, el nombre podría salir de commands/.
static int is_name(const char *name) {
    size_t length = strlen(name);
    if (length == 0 || length > MAX_NAME || strchr("._+-", name[0]) != NULL) return 0;
    return strspn(name, "abcdefghijklmnopqrstuvwxyz0123456789._+-") == length;
}

static int is_program(const char *path) {
    char start[4];
    int fd = open(path, O_RDONLY | O_CLOEXEC);
    if (fd < 0) return 0;
    int found = read_all(fd, start, sizeof start) == 0 && memcmp(start, "\177ELF", sizeof start) == 0;
    close(fd);
    return found;
}

// Sustituye este proceso por la shell o el cargador, sin crear otro. Solo vuelve si no puede.
static int launch(const char *name, int argc, char **argv) {
    if (!is_name(name)) {
        fprintf(stderr, "aurx: «%s» no es el nombre de un comando\n", name);
        return 127;
    }
    const char *directory = getenv("AURX_DIR");
    if (directory == NULL || directory[0] == '\0') {
        fprintf(stderr, "%s: falta AURX_DIR: ejecútalo en una shell de Terxminator\n", name);
        return 127;
    }
    char script[PATH_MAX];
    int length = snprintf(script, sizeof script, "%s/commands/%s", directory, name);
    if (length < 0 || (size_t) length >= sizeof script || access(script, R_OK) != 0) {
        fprintf(stderr, "%s: el comando ya no está instalado (mira «aurx list»)\n", name);
        return 127;
    }
    char **arguments = calloc((size_t) argc + 2, sizeof *arguments);
    if (arguments == NULL) return fail("sin memoria");
    arguments[0] = "sh";
    arguments[1] = script;
    for (int i = 1; i < argc; i++) arguments[i + 1] = argv[i];
    const char *opener = AURX_SHELL;
    char program[PATH_MAX];
    if (is_program(script)) {
        // El programa recibe esta ruta como su nombre: sin enlaces, encuentra los archivos de su paquete.
        if (realpath(script, program) == NULL) {
            fprintf(stderr, "%s: no se pudo abrir: %s\n", name, strerror(errno));
            free(arguments);
            return 126;
        }
        opener = AURX_LINKER;
        arguments[0] = AURX_LINKER;
        arguments[1] = program;
    }
    execv(opener, arguments);
    fprintf(stderr, "%s: no se pudo abrir con %s: %s\n", name, opener, strerror(errno));
    free(arguments);
    return 126;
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
    const char *called = argc > 0 ? argv[0] : "aurx";
    const char *slash = strrchr(called, '/');
    if (slash != NULL) called = slash + 1;
    if (strcmp(called, "aurx") != 0 && strcmp(called, "libaurx.so") != 0) return launch(called, argc, argv);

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
