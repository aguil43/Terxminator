#!/system/bin/sh
# notas: apunta, lista y busca notas en un archivo de texto, una por línea.

config="$HOME/.config/mksh-utils/config"
NOTAS_ARCHIVO="$HOME/notas.txt"
[ -r "$config" ] && . "$config"

uso() {
    echo "Uso: notas add <texto> | notas list | notas search <texto>"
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
-h | --help | help)
    uso
    ;;
*)
    uso >&2
    exit 2
    ;;
esac
