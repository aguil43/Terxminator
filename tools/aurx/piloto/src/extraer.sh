#!/system/bin/sh
# extraer: descomprime un tar o un zip en una carpeta nueva, sin pisar nada.

fallo() {
    echo "extraer: $*" >&2
    exit 1
}

[ $# -eq 1 ] || { echo "Uso: extraer <archivo>" >&2; exit 2; }
archivo=$1
[ -f "$archivo" ] || fallo "no existe el archivo $archivo"
# Un nombre que empiece por - se tomaría por una opción.
case $archivo in
/*) ;;
*) archivo=./$archivo ;;
esac
nombre=${archivo##*/}

case $nombre in
*.tar.gz | *.tar.bz2 | *.tar.xz) carpeta=${nombre%.tar.*} ;;
*.tar | *.tgz | *.zip) carpeta=${nombre%.*} ;;
*) fallo "no sé extraer $nombre (tar, tar.gz, tgz, tar.bz2, tar.xz o zip)" ;;
esac
[ -n "$carpeta" ] && [ "$carpeta" != . ] && [ "$carpeta" != .. ] || carpeta=extraido
[ -e "./$carpeta" ] && fallo "ya existe $carpeta; muévelo o bórralo antes"
mkdir "./$carpeta" || fallo "no se pudo crear $carpeta"

case $nombre in
*.zip) unzip -q "$archivo" -d "./$carpeta" ;;
*.tar.gz | *.tgz) tar -xzf "$archivo" -C "./$carpeta" ;;
*.tar.bz2) tar -xjf "$archivo" -C "./$carpeta" ;;
*.tar.xz) tar -xJf "$archivo" -C "./$carpeta" ;;
*) tar -xf "$archivo" -C "./$carpeta" ;;
esac || {
    rmdir "./$carpeta" 2>/dev/null
    fallo "no se pudo extraer $nombre; puede estar dañado"
}
echo "Extraído en $carpeta/"
