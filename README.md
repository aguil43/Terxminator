# Terxminator

Terminal SSH y gestor de archivos SFTP para tablets Android. El proyecto se desarrolla por fases.

## Estado actual

**Versión 1.0.0: Fase 1 (base de conexión) concluida y aprobada** el 17 de diciembre de 2026, tras probarla
en una tablet real (HUAWEI SLG-W09, Android 12). Los tests de red y de sesión pasan con un servidor SSH
embebido.

| Requisito | Estado |
|---|---|
| Perfiles SSH con contraseña o llave privada | Confirmado en la tablet |
| Shell interactiva con emulador de terminal | Confirmado en la tablet |
| Explorar, subir, descargar y borrar por SFTP, incluidas carpetas | Confirmado en la tablet |
| Reconexión automática | Confirmada en la tablet tras perder WiFi o Tailscale |
| Conservar conexiones al girar o redimensionar | Confirmado en la tablet |
| Conservar conexiones en segundo plano | Confirmado en la tablet; en Huawei requiere un ajuste (ver abajo) |
| Entrada con Microsoft SwiftKey | Confirmada en la tablet, acentos incluidos |
| Varias sesiones abiertas | Confirmado en la tablet con dos; se muestra una cada vez |
| Ventanas en cascada | Pendiente |
| Barra de teclas (Esc, Ctrl, Tab, flechas) | Pendiente |

## Datos técnicos

| | |
|---|---|
| Lenguaje e interfaz | Kotlin 2.4.21, Jetpack Compose (BOM 2026.12.00), Material 3 |
| Android mínimo | 9 (API 28) |
| `targetSdk` / `compileSdk` | 36 / 37.1 |
| Compilación | Gradle 9.9.4, Android Gradle Plugin 9.5.3, bytecode Java 17 |
| Identificador | `dev.terxminator.app`, versión 1.0.0 |

### Librerías principales

Todas las versiones están en `gradle/libs.versions.toml`.

| Librería | Versión | Uso |
|---|---|---|
| `org.connectbot:termlib` | 0.4.0 | Emulador de terminal (libvterm) con componente Compose |
| `com.hierynomus:sshj` | 0.50.0 | Protocolo SSH y SFTP |
| `org.bouncycastle:bcprov` y `bcpkix` | 1.87 | Criptografía que necesita sshj |
| `androidx.room` | 2.8.5 | Base de datos local (con KSP 2.3.15) |
| `kotlinx-coroutines` | 1.11.0 | Concurrencia y estado |
| `androidx.documentfile` | 1.1.0 | Acceso a archivos con el selector del sistema |
| `org.apache.sshd` (MINA) | 2.20.1 | Servidor SSH embebido, solo en tests |

## Arquitectura

```
:app ──► :core:session ──► :core:ssh
  └────► :core:data ─────────┘
```

| Módulo | Tipo | Contenido |
|---|---|---|
| `core/ssh` | Kotlin puro | Conexión, autenticación, claves de host, shell, SFTP y reconexión |
| `core/session` | Kotlin puro | Estado de cada sesión, `SessionManager` y el transporte SSH de las sesiones |
| `core/data` | Android | Perfiles, llaves y hosts conocidos; cifrado de secretos |
| `app` | Android | Interfaz, servicio en primer plano y adaptadores |

Clases por las que empezar a leer:

- `SshConnector`: abre y autentica una conexión.
- `SshLink`: la vigila y decide cuándo reintentar.
- `TerminalSession`: une un transporte con el emulador y publica el estado de la sesión. No depende de
  SSH: solo conoce `TerminalTransport`, para admitir sesiones locales más adelante.
- `SshTransport`: el transporte SSH de una sesión. Ofrece además archivos (`RemoteFiles`) y confirmación
  de claves de host (`HostKeyVerifier`).
- `SftpSession`: operaciones y transferencias de archivos.
- `TermlibBackend`: adaptador que conecta la sesión con termlib.

Las sesiones pertenecen al proceso (`TerxApp`), no a la pantalla. Al girar la tablet se recrea la
interfaz, pero la conexión y el contenido del terminal siguen vivos. `SessionService` mantiene la app en
primer plano mientras haya sesiones abiertas.

## Cómo se aplicaron las instrucciones

1. **No crear un emulador propio.** Se usa termlib. Se prefirió al de Termux porque este está pensado
   para procesos locales y habría que modificarlo para alimentarlo desde SSH.
2. **Separar red, estado e interfaz.** Cada capa es un módulo. La red y el estado no dependen de Android,
   por lo que se pueden probar en un PC.
3. **Entrada de texto.** termlib ya trata el texto en composición y las pulsaciones duplicadas de algunos
   teclados. Queda comprobarlo con SwiftKey. La barra de teclas no forma parte de esta fase.
4. **Conservar conexiones.** Los cambios de tamaño solo se notifican al servidor.

### Decisiones añadidas en esta fase

- **Claves de host:** la primera conexión pide confirmar la huella SHA-256. Si la clave cambia, se bloquea.
- **Secretos:** contraseñas, llaves y passphrases se cifran con AES-GCM y una clave de Android Keystore.
  No se incluyen en copias de seguridad.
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
- **Transferencias:** no sobrescriben archivos. Los enlaces a carpetas se omiten para evitar ciclos y se
  indican al terminar una descarga.
- **`targetSdk` 36:** con 37, Android exige un permiso adicional para conectar con equipos de la red local.
- **Interfaz mínima:** sirve para probar la fase y se sustituirá por las ventanas en cascada.

- **Registro:** el botón «Registro» muestra los últimos eventos de red, sesiones y segundo plano. Solo está
  en memoria y se puede copiar; puede incluir nombres de servidores.

### Segundo plano en Huawei

Comprobado en una HUAWEI SLG-W09 con Android 12: el sistema congela la app unos 2 segundos después de
salir de ella y corta sus conexiones (`Software caused connection abort`). Ni el servicio en primer plano
ni la exención de batería de Android lo evitan. Hay que ajustarlo a mano:

1. **Ajustes > Batería > Inicio de aplicaciones**.
2. Desactivar la gestión automática de Terxminator.
3. Activar las tres opciones, incluida «Ejecutar en segundo plano».

La app lo explica al conectar por primera vez en un equipo Huawei u Honor.

### Limitaciones conocidas

- En vertical, el contenido se sale del borde. Se tratará cuando la barra lateral se pueda cerrar.
- sshj 0.50 desactiva algoritmos antiguos como `ssh-rsa`; un servidor muy viejo puede no conectar.
- El formulario de perfil se cierra al girar la tablet.
- Las transferencias se cancelan si se cierra la pantalla de la app.
- No se pueden borrar llaves importadas desde la interfaz.
- Crear carpetas y renombrar existen en `SftpSession`, pero no en la interfaz.

## Decisiones pendientes

- Conexión SSH independiente por ventana (implementación actual) o compartida entre ventanas del mismo
  perfil. Se decidirá antes de la Fase 2.

## Ejecutar el proyecto

1. Instala la versión estable más reciente de Android Studio, compatible con AGP 9.5.
2. Abre esta carpeta, espera a que termine la sincronización e instala el SDK 37.1 si lo solicita.
3. Ejecuta los tests de red: clic derecho en `core/ssh/src/test` → **Run Tests**. Necesitan Linux o macOS,
   pero no un dispositivo.
4. Conecta una tablet con depuración USB, o crea un emulador, y ejecuta la configuración `app`.

Desde la terminal, con `JAVA_HOME` apuntando a un JDK 17 o posterior y `ANDROID_HOME` al SDK:

```bash
./gradlew :core:ssh:test
./gradlew :app:assembleDebug   # app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:installDebug    # con la tablet conectada
```
