# Prueba corta de aurx en la tablet (Fase 6)

> De la 1.5.0, con el paquete piloto dentro del APK. Desde la 1.6.0 `aurx` usa `aurx-ports` y no hay piloto.

Unos 10 minutos, con el teclado magnético conectado. Se hace con cada APK que toque `aurx`, el paquete piloto o
la shell local. El APK debe llevar el índice del piloto **firmado** (`index.json.sig`). Si algo falla, anotar el
paso y abrir **Registro** (panel lateral, junto a «Sesiones») antes de cerrar la app.

## 1. Instalación

1. Instalar el APK encima de la versión anterior (no desinstalar). Si había notas, hacer antes
   `cp ~/notas.txt ~/notas.copia`.
2. Abrir una shell local **nueva**.
3. `ls -l ~/.local/bin/aurx` → apunta a `…/lib/arm64/libaurx.so`. `aurx --help` muestra las órdenes.

## 2. Piloto 1.0.1

1. `aurx search` → `mksh-utils 1.0.1-1`.
2. `aurx install mksh-utils`. Si estaba la 1.0.0, dice `1.0.0-1 → 1.0.1-1`; si se había cambiado
   `~/.config/mksh-utils/config`, pregunta antes de reemplazarlo.
3. `aurx verify` → todo «correcto».
4. `cat ~/notas.txt` → las notas de antes siguen.

## 3. Borrar una nota

1. `notas add uno`, `notas add dos`, `notas add tres`; `notas list` y anotar los números.
2. `notas del <número de «dos»>` → muestra la nota borrada; `notas list` conserva las demás.
3. `notas del 999`, `notas del x` y `notas del` → avisan y no cambian nada.
4. `ls ~/notas.txt*` → solo `notas.txt`, sin restos temporales.

## 4. Repositorio por HTTPS

Hace falta publicar en un servidor con certificado válido la carpeta `app/src/main/assets/aurx` firmada
(`index.json`, `index.json.sig` y `packages/`).

1. `aurx search --index https://…/index.json` y `aurx inspect mksh-utils --index https://…/index.json`.
2. `aurx remove mksh-utils` y `aurx install mksh-utils --index https://…/index.json`; `aurx verify`.
3. `aurx search --index http://…/index.json` → error de uso, sin conectar.
4. Con una dirección que no exista → «No se pudo descargar…», sin trazas.
5. En modo avión → mensaje de que no se encuentra o no se puede conectar con el servidor.

## 5. Cancelar una descarga

Con un servidor que envíe despacio, o cortando el WiFi a mitad de una descarga:

1. `Ctrl+C` mientras `aurx install …` está parado → vuelve el prompt al momento.
2. Enseguida, `aurx list` responde (no «Hay otra operación de aurx en curso»).
3. Probar también `Ctrl+C` sin WiFi nada más lanzar la orden.
4. Si la descarga tarda más de un segundo, se ve «Descargando …: N %» en una sola línea, que desaparece al
   terminar o fallar.

## 6. Desinstalar

1. `aurx remove mksh-utils` → `notas` ya no existe y `~/notas.txt` sigue.
2. `aurx list` → no hay ningún paquete instalado.

## 7. Letras dobles

Durante toda la prueba, escribir con el teclado magnético y con SwiftKey: ninguna letra debe salir doble.
