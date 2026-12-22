# Prueba corta de Neovim en la tablet (Fase 5)

Unos 10 minutos, con el teclado magnético conectado. Se hace con cada APK que toque Neovim, la shell
local o la entrada de teclado. Si algo falla, anotar el paso y abrir **Registro** (panel lateral, junto a «Sesiones»)
antes de cerrar la app (el registro solo vive en memoria).

## 1. Instalación y runtime

1. Instalar el APK encima de la versión anterior (no desinstalar).
2. Abrir una shell local **nueva**.
3. `ls -l ~/.local/bin` → `nvim`, `vi` y `vim` apuntan a `…/lib/arm64/libnvim.so`.
4. `nvim --version` → `NVIM v0.13.0`.
5. `echo $VIMRUNTIME` → `…/files/nvim/0.13.0-<versión>/runtime`.
6. Tras actualizar a un APK con otro runtime, el número de versión cambia y la carpeta anterior ya no
   existe (`ls ~/../nvim`).

## 2. Edición y teclado

1. `nvim prueba.lua`: escribir algo de Lua; debe colorearse.
2. **Esc** sale del modo insert (también Ctrl+[). Probar Esc de la barra inferior y del teclado físico.
3. Ctrl+W, Ctrl+O, Alt+letra en modo insert; flechas y Ctrl+flechas.
4. Acentos y ñ con el teclado magnético y con SwiftKey: `camión`, `pingüino`, `año`. Sin letras dobles.
5. El cursor es un bloque en modo normal y una barra en modo insert.
6. `:wq` y `cat prueba.lua`.

## 3. Ventanas y tamaño

1. Con Neovim abierto, girar la tablet y cambiar el mosaico (Ctrl+Shift+L): Neovim se redibuja al tamaño
   nuevo, sin líneas cortadas.
2. Deslizar o usar la rueda del ratón en un archivo largo: desplaza el texto.

## 4. Runtime y salud

1. `:help` y `:help motion`: se abren con colores; Ctrl+] sigue un enlace.
2. `:checkhealth`: sin errores de `vim.treesitter`, del runtime ni de la locale. Son esperables:
   *Graphics protocol* (el terminal no dibuja imágenes), `curl` y `git` (no hay en Android) y los
   proveedores de Python, Node, Ruby y Perl.
3. `~/.config/nvim/init.lua` con `vim.o.number = true`: al abrir Neovim salen los números de línea.

## 5. Portapapeles

1. En Neovim, `"+yy` en una línea; pegarla en otra app (o en la shell con Ctrl+Shift+V).
2. Copiar un texto en otra app; en Neovim, `"+p` lo pega al momento.
3. En una sesión SSH con Neovim: `"+yy` copia a la tablet; `"+p` no lee el portapapeles (pega nada, sin
   esperar). Para pegar ahí, Ctrl+Shift+V.

## 6. Procesos al cerrar

1. En Neovim, `:terminal` y dentro `sleep 1000 &`; anotar los pids con `ps -A -o pid,ppid,sid,args`
   desde otra shell local.
2. Cerrar la ventana de Neovim (Ctrl+Shift+W).
3. En la otra shell, `ps -A -o pid,args`: en unos 2 s no queda ni Neovim, ni la shell de `:terminal`, ni el
   `sleep`.

## 7. Letras dobles

Durante toda la prueba, escribir con el teclado magnético y con SwiftKey: ninguna letra debe salir doble.
El diagnóstico detallado (`InputTrace`) se retiró en la versión 1.4.0, tras confirmarse el arreglo; si
volvieran, se puede recuperar del historial de git (commit anterior a la 1.4.0).
