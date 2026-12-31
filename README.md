# Terxminator

[![CI](https://github.com/aguil43/Terxminator/actions/workflows/ci.yml/badge.svg?branch=dev)](https://github.com/aguil43/Terxminator/actions/workflows/ci.yml)

Terminal SSH y local, con gestor de archivos SFTP, para tablets Android. El proyecto se desarrolla por fases.

## Estado actual

**Versión 1.5.0: Fase 6, `aurx`, gestor de paquetes firmados, aprobada el 24 de diciembre de 2026.** Consulta,
instala, comprueba y desinstala paquetes de un índice firmado, el que viaja en la app u otro por HTTPS.

La Fase 5 (Neovim local: Neovim 0.13.0 con su runtime completo, parsers de tree-sitter, configuración en
`~/.config/nvim` y el portapapeles de Android) se aprobó el 22 de diciembre de 2026 como versión 1.4.0.

La versión 1.3.1 (desplazarse en programas a pantalla completa, copiar y pegar, copia de seguridad cifrada,
firma propia, integración continua) se aprobó el 21 de diciembre de 2026. La Fase 4 (terminal local y sus archivos) se aprobó el 21 de diciembre de 2026 como versión 1.3.0. La Fase 1 (base de conexión) se aprobó el 17 de diciembre de 2026 como versión 1.0.0; la Fase 2 (ventanas y
uso con Neovim remoto), el 18 de diciembre como 1.1.0, y la Fase 3 (archivos, llaves y teclado en pantalla),
el 20 de diciembre como 1.2.0. Todo se prueba en una tablet
real (HUAWEI SLG-W09, Android 12); los tests de red y de sesión usan un servidor SSH embebido.

| Requisito | Estado |
|---|---|
| Perfiles SSH con contraseña o llave privada | Confirmado en la tablet |
| Shell interactiva con emulador de terminal | Confirmado en la tablet |
| Explorar, subir, descargar y borrar por SFTP, incluidas carpetas | Confirmado en la tablet |
| Crear carpetas, renombrar y decidir ante conflictos al subir | Confirmado en la tablet |
| Eliminar llaves y cambiar su passphrase | Confirmado en la tablet |
| No abrir solo el teclado en pantalla con uno físico | Confirmado en la tablet |
| Reconexión automática | Confirmada en la tablet tras perder WiFi o Tailscale |
| Conservar conexiones al girar o redimensionar | Confirmado en la tablet |
| Conservar conexiones en segundo plano | Confirmado en la tablet; en Huawei requiere un ajuste (ver abajo) |
| Entrada con Microsoft SwiftKey y Neovim remoto | Confirmada en la tablet, acentos incluidos |
| Varias sesiones a la vez, en mosaico | Confirmado en la tablet |
| Barra de teclas (Esc, Ctrl, Alt, Tab, flechas) | Confirmada en la tablet |
| Atajos de teclado físico | Confirmados en la tablet con un Magnetic Keyboard de Huawei |
| Barra lateral plegable y uso en vertical | Confirmado en la tablet |
| Transferencias que siguen al cerrar la pantalla | Implementado; falta probarlo con archivos grandes |
| Shell local de Android en el mosaico, con la misma entrada que SSH | Confirmada en la tablet |
| Importar y exportar archivos de la carpeta personal | Confirmado en la tablet |
| Carpeta personal en el selector de archivos de Android | Implementado; probado con tests de Robolectric |
| Icono de la app | Confirmado en la tablet |
| Deslizar en programas a pantalla completa (Claude Code, Neovim, `less`) | Confirmado en la tablet |
| Copiar y pegar (barra, menú de selección, `Ctrl+Shift+C`/`V`) | Confirmado en la tablet |
| Copia de seguridad cifrada: exportar e importar perfiles, llaves, hosts y `~` | Confirmada en la tablet |
| Firma propia y APK de release | Confirmados en la tablet |
| Integración continua (GitHub Actions) | Tests, lint y compilación en cada push |
| Neovim local (`nvim`, `vi`, `vim`) con runtime, ayuda y tree-sitter | Confirmado en la tablet |
| Portapapeles de Neovim (`"+y`, `"+p`) | Confirmado en la tablet |
| Esc del teclado físico en Neovim | Confirmado en la tablet |
| Cerrar una ventana termina también los procesos de `:terminal` | Confirmado en la tablet |
| Gestor de paquetes `aurx`: consultar, instalar, comprobar y desinstalar paquetes firmados | Confirmado en la tablet |
| `aurx` con un repositorio por HTTPS | Confirmado en la tablet |

## Uso

### Ventanas

Las ventanas forman un mosaico, como en MonadTall de qtile: una principal y una pila con las demás. Se
enfocan al tocarlas y se redimensionan arrastrando la separación entre ellas. En horizontal la principal va
a la izquierda; en vertical, arriba.

El botón `⋯` de la barra inferior muestra las acciones de la ventana enfocada: archivos, principal, maximizar,
minimizar y cerrar. Las que no se ven quedan en una franja encima de la barra.

Cerrar un terminal termina su sesión, y al terminar la shell (`exit`) se cierra su ventana. Si falla la
conexión, la ventana se conserva con el error y un botón para reconectar.

### Terminal local

«Terminal local», en la barra lateral, abre la shell que trae Android (`/system/bin/sh`, mksh) en la
carpeta personal de la app, `~` (`/data/data/dev.terxminator.app/files/home`). Usa la misma barra de teclas,
teclado y atajos que SSH. Lee `~/.profile` al empezar y `~/.mkshrc` en cada shell interactiva; el prompt muestra
`~` y, si el último comando falló, su código.

Al cerrar la ventana, o al salir de la shell, terminan también los procesos que dejó en segundo plano,
incluidos los lanzados con `nohup`.

### Neovim

`nvim` (también `vi` y `vim`) está disponible en la shell local. Es Neovim 0.13.0 con su runtime completo:
`:help`, resaltado de sintaxis, detección del tipo de archivo, los plugins de serie y los parsers de
tree-sitter de C, Lua, Vim, vimdoc, query, Markdown y diff. `EDITOR` y `VISUAL` apuntan a él.

- La configuración va en `~/.config/nvim` (`init.lua` o `init.vim`); los datos, en `~/.local/share/nvim` y
  `~/.local/state/nvim`. Todo está en `~`: se edita desde el panel de archivos y entra en la copia de
  seguridad.
- Los plugins se instalan copiándolos a `~/.local/share/nvim/site/pack/<nombre>/start/` (con «Importar» o
  por SFTP): no hay `git` ni `curl`, así que `vim.pack` no funciona.
- `"+y` copia al portapapeles de Android y `"+p` pega de él, sin configurar nada (OSC 52). En Neovim por
  SSH, `"+y` también copia a la tablet, pero `"+p` no lee el portapapeles: un servidor podría llevarse lo
  copiado. Ahí se pega con `Ctrl+Shift+V`.
- La primera vez tras instalar o actualizar la app, el runtime tarda unos segundos en prepararse.
- `:checkhealth` avisa de que el terminal no dibuja imágenes, de que no hay `curl` ni `git` y de los
  proveedores de Python, Node, Ruby y Perl: es lo esperado.

### Paquetes (`aurx`)

`aurx` instala en `~` paquetes de scripts y archivos de configuración desde un índice firmado. Solo existe en la
shell local. La app trae un repositorio piloto con un paquete, `mksh-utils`, que añade los comandos `notas`
(`add`, `list`, `search`, `del`) y `extraer`.

```sh
aurx search                 # qué hay
aurx inspect mksh-utils     # versión, licencia, tamaño y comandos
aurx install mksh-utils
notas add comprar pan
aurx verify                 # ¿siguen los archivos como se instalaron?
aurx remove mksh-utils
```

| Orden | Qué hace |
|---|---|
| `search [texto]` | Busca en nombres y resúmenes |
| `inspect <paquete>` | Muestra los datos de un paquete |
| `install <paquete>` | Instala, repara o actualiza |
| `list` | Muestra los instalados |
| `remove <paquete>` | Desinstala |
| `verify [paquete]` | Compara los archivos y comandos instalados con lo registrado |

| Opción | Efecto |
|---|---|
| `--index <ruta\|url>` | Usa otro repositorio: un `index.json` de la tablet o `https://…/index.json`. La firma (`index.json.sig`) y los paquetes se buscan junto a él |
| `--key <archivo>` | Confía además en esa llave pública, solo esta vez. Solo una ruta de la tablet |
| `--backup` | Con `install`: respalda sin preguntar tus archivos que haya que reemplazar |
| `--help`, `-h` | Muestra la ayuda |

| Código | Significado |
|---|---|
| 0 | Correcto |
| 1 | Error: no existe lo pedido, paquete o índice no válido, fallo de red o de disco, u otra operación en curso |
| 2 | Orden u opción mal escrita |
| 3 | Algo tuyo o de otro paquete impide el cambio, o se ha cancelado al preguntar |
| 4 | No es de fiar: firma, hash, tamaño del paquete o índice antiguo |
| 5 | `verify` encontró algo cambiado o que falta |

- Antes de reemplazar un archivo tuyo, `aurx` pregunta. El respaldo queda en
  `~/.local/state/aurx/backups/<paquete>/<fecha>-<hora>/<ruta>`, y `remove` lo restaura.
- Actualizar y desinstalar no borran ni reemplazan sin preguntar un archivo que hayas cambiado: `remove` lo
  conserva y lo dice. Un archivo que ya estaba, idéntico al del paquete, también se conserva.
- `Ctrl+C` cancela, también durante una descarga; si el cambio no estaba confirmado, se deshace.
- En una descarga que dure más de un segundo, con un terminal, se ve el porcentaje.

#### Publicar un repositorio

Cada paquete se describe en un `Portfile` (JSON: nombre, versión, revisión, tipo `home_overlay`, resumen,
licencia SPDX, web opcional, archivos `from` → `to` dentro de `~` y comandos). El del piloto está en
`tools/aurx/piloto`.

```sh
cd tools/aurx
python3 -I empaquetar.py piloto/Portfile --salida /tmp/repo --repositorio mio --serial 1 --min-app 7
openssl genpkey -algorithm ed25519 -aes-256-cbc -out ~/aurx-llave.pem   # una sola vez, fuera del repositorio
python3 -I firmar.py /tmp/repo/index.json --llave ~/aurx-llave.pem
```

`empaquetar.py` crea los ZIP reproducibles y el índice; `--generado` fija la fecha. `firmar.py` pide la
contraseña, deja `index.json.sig` junto al índice y escribe la llave pública (`aurx-llave.pub`). La app confía
en las de `TrustedKeys.kt`; otra se indica con `--key`. Para publicarlo, sirve por HTTPS la carpeta entera,
conservando `packages/`. El índice que viaja en la app se genera en `app/src/main/assets/aurx` y su `serial`
debe crecer en cada publicación.

### Desplazarse

En la pantalla normal de la shell, deslizar en vertical recorre el historial del terminal. Los programas a
pantalla completa no tienen historial: si piden el ratón (Claude Code, Neovim con `mouse=a`, tmux con ratón),
deslizar envía la rueda, un paso por cada 3 filas; si no (`less`, `man`), envía flechas. Al soltar deprisa
sigue por inercia. Tocar, la pulsación larga (seleccionar) y el pellizco (zoom) no cambian.

### Copiar y pegar

- **Copiar:** pulsación larga para seleccionar y «Copiar», o `Ctrl` + `Shift` + `C` con algo seleccionado.
- **Pegar:** la tecla «Pegar» de la barra inferior, `Ctrl` + `Shift` + `V`, «⋯» → «Pegar» en el menú de una
  selección, o el pegado del teclado en pantalla. `Ctrl` + `V` sigue llegando a los programas (bloque
  visual en Neovim).

Lo pegado llega como pegado protegido (*bracketed paste*) a los programas que lo piden, como bash, Neovim o
Claude Code: varias líneas no se ejecutan una a una. Donde no lo hay, como la shell local, pegar varias
líneas pide confirmación. El texto pegado se limpia de caracteres de control.

### Copia de seguridad

En `☰` → «Copia de seguridad», «Exportar» guarda en un archivo `.terxbackup` los perfiles con sus
contraseñas, las llaves con sus passphrases, los hosts conocidos y toda `~`, cifrados con una contraseña de
al menos 8 caracteres. Sin ella no se puede abrir. La copia no se puede guardar dentro de `~`.

«Importar» comprueba el archivo entero antes de cambiar nada. Si un perfil ya existe, se reemplaza o se
conserva, según se elija; las llaves no se duplican y los archivos de `~` nunca se sobrescriben (se guardan
como «nombre (1)»). Es la forma de conservar los datos al desinstalar o al cambiar de tablet.

### Barra de teclas

`Ctrl` y `Alt` valen para la siguiente tecla; con una pulsación larga quedan fijos hasta volver a tocarlos.
Se sueltan al cambiar de ventana. `Esc` se envía siempre sin modificadores.

### Teclado en pantalla

Con un teclado físico conectado, el de pantalla no se abre solo en los terminales. La tecla `⌨` de la barra
inferior lo abre y lo cierra. Se puede volver al comportamiento de siempre en `☰` → «Teclado».

### Atajos de teclado físico

| Atajo | Acción |
|---|---|
| `Ctrl` + `Shift` + `Enter` | Terminal nuevo: con el perfil de la ventana enfocada si es SSH; si no, local |
| `Ctrl` + `Shift` + `W` | Cerrar la ventana enfocada, sin confirmación |
| `Ctrl` + `Shift` + `Tab` o `L` | Rotar la disposición: mosaico, mosaico girado, maximizada |
| `Ctrl` + `Shift` + flechas | Cambiar de ventana |
| `Ctrl` + `Shift` + `C` | Copiar la selección del terminal |
| `Ctrl` + `Shift` + `V` | Pegar en el terminal |

### Archivos

La ventana de archivos permite subir, descargar, crear carpetas, renombrar y borrar. Crear y renombrar nunca
reemplazan nada: si el nombre está ocupado, avisan con `Ya existe: <ruta>`.

Si algo de lo que se va a subir ya existe, la app pregunta antes de empezar: omitir los existentes,
sobrescribirlos o cancelar.

En un terminal local la ventana muestra `~`, con «Importar» y «Exportar» en lugar de subir y descargar.
Además, `~` aparece como «Terxminator» en el selector de archivos de Android. Así se sube desde ella o se
descarga en ella en una sesión SSH, y otras apps pueden abrir o guardar ahí, siempre lo que el usuario elija.
En un terminal local el selector no la ofrece, para no copiar `~` dentro de sí misma.

### Llaves

Se importan al crear o editar un perfil. En `☰` → «Llaves» se ve qué perfiles usan cada una, y se puede
cambiar, poner o quitar su passphrase, o eliminarla si ningún perfil la usa. El cambio afecta solo a la copia
guardada en la app, no al archivo original ni al servidor.

## Datos técnicos

| | |
|---|---|
| Lenguaje e interfaz | Kotlin 2.4.21, Jetpack Compose (BOM 2026.12.00), Material 3 |
| Android mínimo | 9 (API 28) |
| `targetSdk` / `compileSdk` | 36 / 37.1 |
| Compilación | Gradle 9.9.4, Android Gradle Plugin 9.5.3, bytecode Java 17 |
| Código nativo | C: la PTY por JNI (ndk-build) y el cliente `aurx` (clang del NDK), NDK 28.2.13676358; solo arm64-v8a |
| Identificador | `dev.terxminator.app`, versión 1.5.0 (`versionCode` 7) |
| Publicación | APK de release reducido con R8 (unos 21 MB, 10 de ellos Neovim), firmado con la llave propia |
| Neovim | 0.13.0 con LuaJIT, compilado con `tools/nvim/build.sh` (reproducible) |

### Librerías principales

Todas las versiones están en `gradle/libs.versions.toml`.

| Librería | Versión | Uso |
|---|---|---|
| `org.connectbot:termlib` | 0.4.0 | Emulador de terminal (libvterm) con componente Compose |
| `com.hierynomus:sshj` | 0.50.0 | Protocolo SSH y SFTP |
| `org.bouncycastle:bcprov` y `bcpkix` | 1.87 | Criptografía que necesita sshj, y la firma Ed25519 de `aurx` |
| `androidx.room` | 2.8.5 | Base de datos local (con KSP 2.3.15) |
| `kotlinx-coroutines` | 1.11.0 | Concurrencia y estado |
| `androidx.documentfile` | 1.1.0 | Acceso a archivos con el selector del sistema |
| `org.apache.sshd` (MINA) | 2.20.1 | Servidor SSH embebido, solo en tests |
| `org.robolectric` | 4.18.1 | Tests de `core/data` y `app`, incluida la interfaz, sin dispositivo |
| `androidx.compose.ui:ui-test` | BOM | Tests de la interfaz con Compose, solo en tests |
| Neovim | 0.13.0 | Editor de la shell local, con LuaJIT, libuv, luv, utf8proc, unibilium y tree-sitter |

## Arquitectura

```
:app ──► :core:pty ──► :core:session ──► :core:ssh
  ├──────────────────────┘      ▲           │
  ├────► :core:aurx ────────────┘           │
  └────► :core:data ────────────────────────┘
```

| Módulo | Tipo | Contenido |
|---|---|---|
| `core/ssh` | Kotlin puro | Conexión, autenticación, claves de host, shell, SFTP y reconexión |
| `core/session` | Kotlin puro | Estado de cada sesión, `SessionManager` y los transportes SSH y local |
| `core/pty` | Android + C | Pseudoterminal: crea el proceso, cambia su tamaño y lo termina |
| `core/data` | Android | Perfiles, llaves y hosts conocidos; cifrado de secretos |
| `core/aurx` | Android + C | Gestor de paquetes: índice, firma, descarga, instalación y el cliente de la shell |
| `app` | Android | Interfaz, ventanas, transferencias, servicio en primer plano y adaptadores |

Clases por las que empezar a leer:

- `SshConnector`: abre y autentica una conexión.
- `SshLink`: la vigila y decide cuándo reintentar.
- `TerminalSession`: une un transporte con el emulador y publica el estado de la sesión. No depende de
  SSH: solo conoce `TerminalTransport`, que implementan `SshTransport` y `LocalTransport`.
- `SshTransport`: el transporte SSH de una sesión. Ofrece además archivos (`RemoteFiles`) y confirmación
  de claves de host (`HostKeyVerifier`).
- `LocalTransport`: el transporte de la shell local, sobre `PtyLauncher` (en Android, `NativePty`).
- `FileAccess`: recorridos y transferencias comunes a `SftpSession` (servidor) y `HomeFiles` (`~`).
- `HomeDocumentsProvider`: `~` en el selector de archivos de Android.
- `OpenSshKeyWriter.kt`: escribe llaves privadas cifradas en el formato de OpenSSH.
- `KeyboardPolicy`: cuándo se abre el teclado en pantalla.
- `Workspace`: disposición de las ventanas, sin dependencias de la interfaz. La dibuja `WindowHost`.
- `TransferManager`: cola de transferencias SFTP, independiente de la pantalla.
- `TermlibBackend`: adaptador que conecta la sesión con termlib.
- `TerminalModes`: sigue en la salida la pantalla alterna, el ratón y el pegado protegido, que termlib no
  atiende. Lo usan `programScroll` (deslizar) y el pegado.
- `BackupRepository` y `BackupFile`: la copia de seguridad y su formato cifrado.
- `LocalTools` y `NvimRuntime`: los enlaces a los programas de la app y el runtime de Neovim.
- `TerminalRequests`: el portapapeles (OSC 52) y las capacidades (XTGETTCAP) que piden los programas.
- `AurxCli`, `AurxEngine` y `AurxPackages`: las órdenes, los repositorios y lo instalado. `HttpsSource` descarga,
  `ConflictPlanner` decide los cambios e `InstallTransaction` los aplica. `aurx.c` y `Protocol.kt` son los dos
  lados del socket, que atiende `AurxServer`.
- `tools/nvim/build.sh`: compila Neovim, sus parsers y su runtime para la app.
- `tools/aurx`: empaqueta (`empaquetar.py`) y firma (`firmar.py`) repositorios; `piloto` son las fuentes del
  paquete que viaja en la app.

Las sesiones, las ventanas y las transferencias pertenecen al proceso (`TerxApp`), no a la pantalla. Al girar la tablet se recrea la
interfaz, pero la conexión y el contenido del terminal siguen vivos. `SessionService` mantiene la app en
primer plano mientras haya sesiones abiertas.

## Cómo se aplicaron las instrucciones

1. **No crear un emulador propio.** Se usa termlib. Se prefirió al de Termux porque este está pensado
   para procesos locales y habría que modificarlo para alimentarlo desde SSH.
2. **Separar red, estado e interfaz.** Cada capa es un módulo. La red y el estado no dependen de Android,
   por lo que se pueden probar en un PC.
3. **Entrada de texto.** termlib ya trata el texto en composición y las pulsaciones duplicadas de algunos
   teclados. Comprobado con SwiftKey.
4. **Conservar conexiones.** Los cambios de tamaño solo se notifican al servidor.

### Decisiones de la Fase 1

- **Claves de host:** la primera conexión pide confirmar la huella SHA-256. Si la clave cambia, se bloquea.
- **Secretos:** contraseñas, llaves y passphrases se cifran con AES-GCM y una clave de Android Keystore.
  No van en la copia de seguridad de Android; solo en la propia de la app, cifrada con la contraseña del
  usuario (versión 1.3.1).
- **Reconexión:** tras un corte de red se reintenta sin límite, con esperas de 1 a 30 segundos, hasta que
  vuelva la red o se cierre la sesión. Al volver una red física se reintenta al momento, también con VPN. Un
  fallo en la primera conexión, de autenticación o de clave de host no se reintenta.
- **Detección de cortes:** señal cada 15 segundos; tras unos 60 segundos sin recibir nada se da por perdida.
- **Llaves:** se comprueban al importarlas, para avisar entonces de una passphrase o un archivo incorrectos.
- **Acentos:** `´` y `¨` se retienen hasta la siguiente pulsación, porque SwiftKey los envía sueltos antes
  de la letra acentuada.
- **Comando inicial por perfil:** al reconectar se abre una shell nueva. Con `tmux new -A -s main` se
  recupera el trabajo anterior.
- **Teclado sin conexión:** lo que se escribe durante un corte se descarta, para no ejecutarlo después.
- **Transferencias:** no sobrescriben archivos sin preguntar. Los enlaces a carpetas se omiten para evitar ciclos y se
  indican al terminar una descarga.
- **`targetSdk` 36:** con 37, Android exige un permiso adicional para conectar con equipos de la red local.
- **Registro:** el botón «Registro» muestra los últimos eventos de red, sesiones y segundo plano. Solo está
  en memoria y se puede copiar; puede incluir nombres de servidores.

### Decisiones de la Fase 2

- **Una conexión SSH por ventana**, sin compartirla entre ventanas del mismo perfil.
- **Transporte desacoplado:** `TerminalSession` no conoce SSH, para admitir sesiones locales más adelante.
- **Mosaico en lugar de cascada:** las ventanas nunca se tapan. La cascada llegó a implementarse y se descartó.
- **Foco:** la barra inferior no usa botones ni menús emergentes, que podrían quitar al terminal su conexión
  con el teclado. Este cambia de ventana al levantar el dedo.
- **Tamaño de la PTY:** los cambios seguidos se agrupan (100 ms) y al arrastrar una separación se envía uno.
- **Acento pendiente:** se descarta ante Esc, flechas o Ctrl+letra, para que no se escriba en Neovim.
- **Atajos con Ctrl+Shift:** las combinaciones con la tecla Windows no llegaban a la app en la tablet de
  pruebas.
- **Transferencias:** una cada vez por sesión. Si la sesión se cierra o reconecta, fallan y lo indican.
- **Formulario de perfil:** el borrador sobrevive al giro solo en memoria, porque contiene secretos.

### Decisiones de la Fase 3

- **Conflictos al subir:** se buscan antes de subir nada. Mientras se espera la respuesta, las demás
  transferencias de la sesión siguen. Un archivo nunca reemplaza a una carpeta ni al revés.
- **Sobrescribir:** se escribe sobre el archivo original, así que un corte lo deja incompleto. El diálogo lo avisa.
- **Passphrase:** la llave se vuelve a cifrar de verdad, en formato OpenSSH (aes256-ctr y bcrypt), y se
  comprueba antes de sustituir la copia guardada. El formato lo escribe la app porque sshj solo lo lee y
  BouncyCastle no lo cifra. No se pide la actual, que ya está guardada.
- **Teclado en pantalla:** solo se oculta su panel. SwiftKey sigue conectado al terminal, y los filtros de
  acentos y de letras dobles no cambian. Como termlib solo toma el foco al mostrarlo, lo pide la app.

### Decisiones de la Fase 4

- **PTY propia en C:** unas 250 líneas por JNI, sin depender de Termux. El mismo `pty.c` se compila también
  para el PC y los tests lo prueban con procesos reales: tamaño, señales, código de salida y procesos que quedan en segundo plano.
- **Un solo camino de entrada:** la shell local es otro `TerminalTransport`. El teclado, los filtros de
  acentos y letras dobles, la barra de teclas y las ventanas son los mismos que en SSH.
- **Shell del sistema:** `/system/bin/sh` como shell de inicio de sesión, con `TERM=xterm-256color` y las
  variables de Android. `HOME` usa la ruta real de la carpeta (`/data/data/…`), no el enlace
  `/data/user/0/…`, para que coincida con lo que ve la shell.
- **Archivos sin permisos nuevos:** nada de acceso a todo el almacenamiento. `~` es privada y se comparte
  solo a través del selector de Android, archivo a archivo o carpeta a carpeta, como elija el usuario. Las
  rutas nunca salen de `~`, y los enlaces simbólicos que apuntan a carpetas o fuera de ella no se muestran.
- **`˜` y `ˆ`:** algunos teclados, como el de Huawei, escriben estos caracteres en lugar de `~` y `^`, que
  la shell sí entiende. Se cambian al enviarlos, también por SSH.

### Decisiones de la versión 1.3.1

- **Deslizar sin historial:** termlib no envía eventos de ratón. La app lee los modos que pide el programa
  (pantalla alterna 1049, ratón 1000/1002/1003, codificación SGR 1006) y reclama el gesto antes que termlib solo
  en esos casos, como hacen xterm o Termux. Se descubrió con Claude Code, que usa los dos.
- **Pegar con `Ctrl+Shift+V`:** `Ctrl+V` es de los programas, como en los terminales de Linux.
- **Copia de seguridad:** scrypt (N = 2^15, r = 8, p = 1) y AES-256-GCM por bloques de 64 KB, numerados y
  con marca de último bloque, sobre un ZIP. Detecta contraseña equivocada, archivos cortados, alterados o
  reordenados. Al importar, `~` se descomprime aparte y los datos se aplican en una transacción solo tras
  comprobar el archivo entero.
- **Firma propia:** la llave de release vive fuera del repositorio (`~/.config/terxminator/`). Cambiar de
  llave obligó a desinstalar una vez la 1.3.0; los datos se pasaron con la copia de seguridad.
- **Solo arm64-v8a:** la arquitectura de la tablet y de casi todas las actuales; prepara Neovim local.
- **R8:** se conservan enteras termlib (JNI), BouncyCastle y sshj (reflexión), y `PtyCalls` (JNI).
- **Integración continua solo de comprobación:** la llave nunca sale del equipo de desarrollo.

### Decisiones de la Fase 5

- **Programas como bibliotecas:** desde Android 10 una app no puede ejecutar archivos de su carpeta de
  datos. Neovim va en el APK como `libnvim.so` y los parsers como `libts_<lengua>.so`; Android los extrae a
  `nativeLibraryDir`, desde donde sí se ejecutan y cargan (`useLegacyPackaging`). `~/.local/bin/nvim` y
  `runtime/parser/*.so` son enlaces a ellos, que se rehacen al abrir cada shell porque esa carpeta cambia al
  actualizar la app.
- **Runtime aparte:** va comprimido en `assets/nvim/runtime.zip` y se extrae una vez por versión, que depende
  de su contenido. Se extrae en una carpeta temporal y se renombra al final: un corte nunca deja un runtime a
  medias. Las rutas del ZIP se validan.
- **Binarios en el repositorio, compilación reproducible:** `tools/nvim/build.sh` compila con el NDK 28.2
  (API 28) y deja los binarios, el runtime y sus sumas (`tools/nvim/SHA256SUMS`). El generador de código de
  Neovim corre en un LuaJIT sin azar y sin ASLR, y el binario no lleva rutas del equipo: dos compilaciones
  dan los mismos bytes. Los tests comprueban las sumas, la arquitectura, la alineación de 16 KB y que solo
  dependen de bibliotecas de Android. Así ni el build normal ni la integración continua compilan Neovim.
- **Locale:** la libc de Android guarda una sola locale para todo, y el `setlocale(LC_NUMERIC, "C")` de
  Neovim le quitaba el UTF-8. El script lo omite en Android, donde los números usan siempre el punto.
- **Portapapeles por OSC 52:** la app responde a la pregunta de Neovim (`XTGETTCAP Ms`) y atiende las
  secuencias. Leer el portapapeles solo se permite a las sesiones locales.
- **Esc del teclado físico:** SwiftKey ve las teclas físicas antes que el terminal, y muchos teclados de
  tableta envían Atrás en lugar de Esc. Ambos llegan al terminal enfocado; el Atrás de la barra de
  navegación y el clic derecho del ratón siguen siendo «volver».
- **Procesos al cerrar:** `:terminal` abre su propia sesión de procesos. Al cerrar la ventana se termina el
  árbol entero de descendientes de la shell, comprobando que cada pid sigue siendo el mismo proceso.
- **Licencias:** Neovim se distribuye bajo Apache 2.0 y la licencia de Vim (`tools/nvim/LICENSE-neovim.txt`);
  LuaJIT, libuv, luv, utf8proc, unibilium y tree-sitter, bajo licencias MIT o similares.

### Decisiones de la Fase 6

- **Cliente por socket y lanzador:** `aurx` es un programa mínimo en C (`libaurx.so`) que pasa sus argumentos a
  la app por un socket Unix en su carpeta privada; la app comprueba que quien conecta es ella misma y hace todo
  el trabajo. Como Android no deja ejecutar scripts de `~`, el comando de un paquete es un enlace en
  `~/.local/bin` al mismo programa, que abre el script con `/system/bin/sh`.
- **Firma propia de los paquetes:** Ed25519, con una llave distinta de la que firma el APK, para poder publicar
  paquetes sin tocar esta. La clave privada no está en el repositorio.
- **Verificar antes de interpretar:** la firma se comprueba sobre los bytes exactos del índice antes de leer su
  JSON; el tamaño y el SHA-256 de cada paquete, antes de abrir el ZIP. El índice de la app no puede retroceder
  de `serial`; los de `--index`, que son para pruebas, no lo comprueban.
- **Programas solo en su tipo de paquete (1.6.0):** `home_overlay` no admite ejecutables ELF; `native_overlay`, solo
  para arm64. Así no engordan el APK. Android no deja ejecutarlos desde `~`, pero sí que los abra `linker64`, y eso
  hace el lanzador; otra versión de Android podría impedirlo. La firma del índice es lo único que los avala.
- **Sin enlaces:** un paquete solo trae archivos normales bajo `~`. Se rechazan los enlaces
  simbólicos y las rutas que salen de `~` o tocan `~/.ssh`, `~/.local/bin` o `~/.local/state/aurx`.
- **Diario y recuperación:** el plan se escribe antes de cambiar nada y el cambio se confirma al renombrar el
  registro. Si algo falla o el proceso muere, se deshace o se termina al volver a usar `aurx` o al abrir una
  shell. Ningún archivo se borra antes de confirmar.
- **HTTPS sin saltarse la firma:** el transporte no sustituye a la firma. Solo se admite HTTPS, también en las
  redirecciones (cinco como mucho), con la verificación de certificados del sistema, sin caché y sin enviar
  datos del equipo (`User-Agent: aurx`). `Ctrl+C` cierra la conexión desde fuera, porque una descarga parada
  retendría la siguiente operación.

### Segundo plano en Huawei

Comprobado en una HUAWEI SLG-W09 con Android 12: el sistema congela la app unos 2 segundos después de
salir de ella y corta sus conexiones (`Software caused connection abort`). Ni el servicio en primer plano
ni la exención de batería de Android lo evitan. Hay que ajustarlo a mano:

1. **Ajustes > Batería > Inicio de aplicaciones**.
2. Desactivar la gestión automática de Terxminator.
3. Activar las tres opciones, incluida «Ejecutar en segundo plano».

La app lo explica al conectar por primera vez en un equipo Huawei u Honor.

### Limitaciones conocidas

- Con teclado físico, SwiftKey a veces devuelve teclas que ya ha escrito y salían dobles. `ImeEchoFilter` las
  descarta; no han vuelto a salir en la tablet. El registro detallado de pulsaciones (`InputTrace`) se
  retiró en la 1.4.0; está en el historial de git si hiciera falta.
- Con el teclado en pantalla abierto y varias ventanas en horizontal, quedan bajas: conviene maximizar.
- sshj 0.50 desactiva algoritmos antiguos como `ssh-rsa`; un servidor muy viejo puede no conectar.
- Las transferencias interrumpidas no se reanudan.
- Las llaves importadas no se pueden exportar desde la app.
- Desde Android 10 no se pueden ejecutar archivos de `~`: `./script.sh` falla, pero `sh script.sh` funciona.
  Por eso los programas de la app van en el APK (ver las decisiones de la Fase 5). Los de un paquete
  `native_overlay` se abren con `linker64`, solo por el nombre de sus comandos.
- La shell local trae las órdenes de Android (toybox), Neovim y `aurx`: no hay `curl`, `git` es un paquete, y Android
  limita a 32 los procesos hijos de la app. `/sdcard` no se ve desde la shell; se usa «Importar» y «Exportar».
- `aurx` solo instala paquetes `home_overlay` y `native_overlay`, sin dependencias entre ellos.
  `aurx-ports`, el repositorio público, aún no sirve paquetes: el único que viaja con la app es el piloto.
- La firma protege del origen de los paquetes, no de un programa malicioso que ya corra en la shell local: se
  ejecuta como la app y puede cambiar `~` y lo que `aurx` tiene registrado.
- La copia `.terxbackup` incluye los archivos de los paquetes, pero no su registro ni sus comandos. Tras
  restaurarla en otra instalación hay que repetir `aurx install`: los archivos idénticos se toman como
  existentes, y un `remove` posterior no los borra; por los que hayas cambiado, pregunta antes de reemplazarlos.
- Neovim no muestra imágenes (el emulador no implementa los protocolos de kitty ni sixel), y los plugins se
  instalan a mano.
- Desinstalar la app borra los perfiles y `~`: antes, exporta una copia de seguridad. Al instalar encima
  se conservan.
- Solo se publica para arm64-v8a.

## Ejecutar el proyecto

1. Instala la versión estable más reciente de Android Studio, compatible con AGP 9.5.
2. Abre esta carpeta, espera a que termine la sincronización e instala el SDK 37.1 si lo solicita.
3. Instala el NDK 28.2.13676358 desde el SDK Manager si no lo hace solo.
4. Ejecuta los tests: clic derecho en la carpeta `src/test` de cualquier módulo → **Run Tests**. Necesitan Linux
   o macOS con `ssh-keygen` y un compilador de C (`cc`), pero no un dispositivo.
5. Conecta una tablet con depuración USB, o crea un emulador, y ejecuta la configuración `app`.

Desde la terminal, con `JAVA_HOME` apuntando a un JDK 17 o posterior y `ANDROID_HOME` al SDK:

```bash
./gradlew test
./gradlew :app:assembleDebug   # app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:installDebug    # con la tablet conectada
./gradlew :app:assembleRelease # app/build/outputs/apk/release/app-release.apk
```

El APK de release se firma con la llave de `~/.config/terxminator/keystore.properties` (o la ruta de la
propiedad `-Pterxminator.signing=…`), con `storeFile`, `storePassword`, `keyAlias` y `keyPassword`. Sin ese
archivo sale sin firmar, como en la integración continua. La llave no está en el repositorio: si se pierde,
las versiones nuevas no se podrán instalar encima de las anteriores.

Neovim no se compila en el build normal: sus binarios y su runtime están en el repositorio. Para cambiar de
versión o de opciones, `tools/nvim/build.sh` lo recompila todo (unos 5 minutos; necesita el NDK, el CMake
3.31.5 del SDK, `gcc`, `make`, `python3` y red) y actualiza `tools/nvim/SHA256SUMS`.

La integración continua (`.github/workflows/ci.yml`) ejecuta los tests, lint y las dos compilaciones en cada
push y pull request a `dev` y `main`.

Si falla `:core:data:kspDebugKotlin` con «Number of loaded files in snapshots differs», es la caché incremental
de KSP: se arregla con `./gradlew :core:data:clean`.
