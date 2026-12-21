# Reglas de R8 para la compilación de release. Se conservan enteras las librerías que usan reflexión o
# JNI: pesan algo más, pero un fallo aquí solo aparecería en la tablet, al conectar.

# termlib: libvterm llama por JNI a sus callbacks, también a los internos.
-keep class org.connectbot.terminal.** { *; }

# BouncyCastle: el proveedor JCA registra cada algoritmo por el nombre de su clase.
-keep class org.bouncycastle.** { *; }
-dontwarn org.bouncycastle.**

# sshj: crea cifrados, intercambios de claves y firmas por nombre y reflexión.
-keep class net.schmizz.** { *; }
-keep class com.hierynomus.** { *; }
-dontwarn net.schmizz.**
-dontwarn com.hierynomus.**

# slf4j (sin registro): lo busca ServiceLoader.
-keep class org.slf4j.** { *; }
-dontwarn org.slf4j.**

# La PTY propia: pty.c exporta funciones con el nombre de estas clases y métodos.
-keep class dev.terxminator.pty.PtyCalls { *; }
