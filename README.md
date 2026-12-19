# Recorder Intech 4.1.1

## Actualizar desde 4.1
Instala la versión 4.1.1 sobre la 4.1 con la misma firma. Conserva la instalación y sus datos. Si Android rechaza la actualización, comprueba la firma antes de desinstalar o borrar datos.

La activación de WhatsApp espera hasta seis segundos a que el módulo confirme el arranque tras abrir la conexión. Esto evita el cierre prematuro que podía dejar el módulo apagado. Tanto la búsqueda automática como el puerto manual usan la misma comprobación. Si el teléfono acepta la conexión pero el módulo no responde, vuelve a pulsar **Activar módulo de WhatsApp**.

## Antes de actualizar desde 4.0
La versión 4.0 usa una firma de depuración. Android puede rechazar la actualización directa a una versión con otra firma. En 4.0, usa **Compartir** para guardar cada grabación que quieras conservar fuera de la aplicación. Reproduce esas copias y comprueba que están todas antes de desinstalar. Desinstalar o borrar los datos elimina las grabaciones privadas.

En 4.1.1, abre **Copia y restauración de audios → Restaurar** y selecciona los M4A. Se añaden copias privadas sin volver a comprimir el audio. Si repites la importación, tendrás duplicados.

## Acceso y privacidad
Entra con la biometría del teléfono. Cuando sales y vuelves en menos de cinco minutos, la app puede mantener la sesión abierta. Las grabaciones nuevas quedan en el almacenamiento privado de la aplicación. Pide permiso a los participantes antes de grabar.

## Reunión presencial
1. Selecciona **Reunión presencial** y elige un micrófono o deja **Automático**.
2. Pulsa **Probar audio · 10 s**. La prueba termina al alcanzar diez segundos activos, aunque la entrada no entregue datos. Las pausas no cuentan. Si no llegan datos, se descarta la prueba vacía.
3. Inicia la grabación. Si falla la entrada, se muestra un aviso y se reintenta cada tres segundos. Si al reconectar el accesorio Android lo identifica como otra entrada, elígela en **Micrófono**. Silenciarlo voluntariamente detiene los reintentos.
4. La grabación es mono a 48 kbps. **Acortar pausas largas** está desactivado inicialmente para preservar las voces bajas.

## Llamadas de WhatsApp
Se requiere Android 14 o posterior y WhatsApp personal en el perfil principal. La compatibilidad depende del teléfono. La aplicación no cambia los ajustes de depuración. Si no deseas usar la depuración inalámbrica, deja el módulo inactivo. Las reuniones funcionan por separado.

1. Abre **WhatsApp → Gestionar acceso**. Consulta las instrucciones de vinculación del teléfono. Solo utiliza una red Wi-Fi de confianza. No compartas el código de vinculación.
2. Tras vincular el dispositivo, pulsa **Activar módulo de WhatsApp**. Volver a la aplicación o seleccionar WhatsApp no inicia el módulo. Para desconectarlo pulsa **Desactivar módulo**. Si quieres eliminar el vínculo, sigue también las instrucciones de Android.
3. Durante una llamada autorizada, pulsa **Probar audio · 10 s** y comprueba ambos canales antes de grabar una conversación importante. En la grabación normal, el tiempo de espera de una llamada es de hasta cinco minutos.
4. En **Grabaciones → Canales**, escucha la otra voz a la izquierda y el micrófono a la derecha. Tras reiniciar el teléfono o si el módulo se cierra, debes activarlo de nuevo. Apaga la depuración cuando dejes de necesitarla.

## Guardado y recuperación
Cada minuto se cierra un tramo privado. Al terminar, los tramos se unen en un solo M4A sin recomprimir. Reserva espacio libre para el audio y la copia de trabajo. Una hora de audio continuo ocupa unos 22 MB en reunión o 58 MB en llamada. La unión puede necesitar temporalmente el doble de espacio.

Si falla el guardado, deja los datos de la app intactos, libera espacio y vuelve a abrir la grabadora. Al desbloquearla, busca tramos válidos y muestra las grabaciones recuperadas con el nombre **Recuperada**. Un cierre abrupto puede perder el tramo en curso. Si no llegó a cerrarse ningún tramo válido, quizá no sea posible recuperar el audio.

## Copias privadas
En **Copia y restauración de audios → Exportar todo** elige una carpeta de confianza. La aplicación vuelve a leer cada copia para comprobar que coincide con el original. Los M4A exportados quedan fuera del bloqueo biométrico. Conserva los originales hasta verificar que los archivos se reproducen.

## Compilar y comprobar
Usa Java 17, Android SDK 37 y Build Tools 36.0.0. En Windows ejecuta desde la raíz del proyecto

    .\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:lintDebug :app:assembleRelease

En un emulador de prueba aislado ejecuta la tarea de instrumentación. Usa datos sintéticos y el almacenamiento privado de la instalación de prueba.

    .\gradlew.bat :app:connectedDebugAndroidTest

## Firmar una distribución local en Windows
La tarea de distribución genera app/build/outputs/apk/release/app-release-unsigned.apk. La configuración de distribución nunca hereda la clave de depuración. El script publica el APK firmado en esa misma carpeta como Recorder-Intech.apk.

Para firmar con la identidad existente ejecuta

    .\tools\firmar.ps1

Solo al crear la primera identidad de una distribución nueva usa el modificador -Inicializar. El script no sobrescribe una identidad que ya exista. Mantén la clave fuera del repositorio. Se guarda en %LOCALAPPDATA%\RecorderIntech\Firma, con contraseña aleatoria protegida por Windows DPAPI para el usuario actual.

Para actualizaciones futuras conserva esa identidad y la cuenta de Windows. Antes de cambiar de equipo, realiza una copia segura y portable del almacén con su contraseña desde la cuenta original. Copiar solo el archivo DPAPI a otro equipo no garantiza su recuperación. No generes otra identidad para actualizar una instalación existente.

## Componentes
La comunicación con la depuración inalámbrica utiliza la dirección local del propio teléfono. La aplicación incluye una adaptación del componente de vinculación de LibADB Android y Bouncy Castle 1.84. Consulta los avisos y licencias en app/src/main/assets/licenses.
