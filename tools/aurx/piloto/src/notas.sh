#!/system/bin/sh
# notas: apunta, lista, busca y borra notas en un archivo de texto, una por línea.

config="$HOME/.config/mksh-utils/config"
NOTAS_ARCHIVO="$HOME/notas.txt"
[ -r "$config" ] && . "$config"

uso() {
    echo "Uso: notas add <texto> | notas list | notas search <texto> | notas del <número>"
}

orden=${1:-list}
[ $# -gt 0 ] && shift

case $orden in
add)
    [ $# -gt 0 ] || { uso >&2; exit 2; }
    printf '%s  %s\n' "$(date '+%Y-%m-%d %H:%M')" "$*" >> "$NOTAS_ARCHIVO" || exit 1
    ;;
list)
    [ -s "$NOTAS_ARCHIVO" ] || { echo "No hay notas."; exit 0; }
    grep -n '' "$NOTAS_ARCHIVO"
    ;;
search)
    [ $# -gt 0 ] || { uso >&2; exit 2; }
    [ -s "$NOTAS_ARCHIVO" ] && grep -i -n -F -e "$*" "$NOTAS_ARCHIVO" || echo "Sin coincidencias."
    ;;
del)
    [ $# -eq 1 ] || { uso >&2; exit 2; }
    case $1 in
    '' | 0* | *[!0-9]*) echo "notas: $1 no es un número de nota" >&2; exit 2 ;;
    esac
    # Se busca como texto: la shell de Android solo cuenta hasta 32 bits.
    nota=$(grep -n '' "$NOTAS_ARCHIVO" 2>/dev/null | grep "^$1:")
    [ -n "$nota" ] || { echo "notas: no existe la nota $1 (mira notas list)" >&2; exit 1; }
    # Si es un enlace, se cambia el archivo al que apunta.
    archivo=$(readlink -f "$NOTAS_ARCHIVO") || exit 1
    temporal=$(mktemp "$archivo.XXXXXX") || exit 1
    trap 'rm -f "$temporal"' EXIT
    trap 'exit 1' HUP INT TERM
    # cp -p conserva los permisos. La copia solo sustituye al original si le falta exactamente esa línea.
    cp -p "$archivo" "$temporal" &&
        sed "${1}d" "$archivo" > "$temporal" &&
        [ $(($(wc -c < "$temporal") + $(sed -n "${1}p" "$archivo" | wc -c))) -eq $(($(wc -c < "$archivo"))) ] &&
        mv "$temporal" "$archivo" ||
        { echo "notas: no se pudo borrar; las notas no han cambiado" >&2; exit 1; }
    printf 'Borrada: %s\n' "$nota"
    ;;
-h | --help | help)
    uso
    ;;
*)
    uso >&2
    exit 2
    ;;
esac
