# Recorder Intech 4.0

## Qué cambió
La app está pensada para dos usos: **reuniones presenciales** y **llamadas de WhatsApp**. Se entra solo con tu huella. No se conecta a Internet. WhatsApp se vincula una sola vez y después se activa solo.

## Acceso con huella
Al abrir la app se pide tu huella. Si sales a WhatsApp y vuelves en menos de 5 minutos, no se vuelve a pedir. Si el teléfono no tiene una huella registrada, regístrala en Ajustes de Android.

## Reunión presencial
1. Elige **Reunión presencial**.
2. En **Micrófono** deja **Automático** (micrófono del celular) o elige un auricular o un micrófono USB.
3. Toca grabar. No aparece ningún permiso de captura de pantalla.
4. La app nivela el volumen de la voz y graba en mono a 48 kbps (unos 22 MB por hora).
5. **Acortar pausas largas** está apagado por defecto para no perder voces bajas. Actívalo si quieres archivos más cortos.

## WhatsApp: vincular una sola vez
1. En **Ajustes → Acerca del teléfono** toca siete veces **Número de compilación** para activar las opciones de desarrollador.
2. Conéctate a tu Wi-Fi y activa **Depuración inalámbrica**.
3. En Recorder Intech elige **WhatsApp → Vincular (solo la primera vez) → Preparar notificación**.
4. En Ajustes toca **Vincular dispositivo con código de vinculación**. Sin cerrar esa ventana, baja la cortina y responde a la notificación de Recorder Intech con el puerto de esa ventana, un espacio y el código de 6 dígitos (por ejemplo **41235 012345**).
5. Espera **Vínculo creado**. Listo: no tendrás que repetir esto.

## WhatsApp: grabar una llamada
1. Inicia o responde la llamada de WhatsApp.
2. En Recorder Intech elige **WhatsApp** y toca grabar.
3. Si el módulo no está activo, la app lo activa sola: enciende la depuración inalámbrica, busca el puerto dentro del propio teléfono y arranca el módulo. No tienes que escribir ningún puerto.
4. Vuelve a WhatsApp. La app espera la llamada hasta 5 minutos.
5. La voz de la otra persona va al canal izquierdo y tu micrófono al derecho. En **Grabaciones → Canales** puedes escuchar cada una por separado.

El módulo queda activo hasta reiniciar el teléfono. Después de reiniciar se vuelve a activar solo la próxima vez que grabes. Solo necesitas estar conectado a Wi-Fi para que Android permita la depuración inalámbrica.

## Si algo falla
- **No se activa WhatsApp.** Comprueba que estás conectado a Wi-Fi. Si Android pregunta si permites la depuración inalámbrica en esta red, elige **Permitir siempre**. En **Gestionar acceso** puedes escribir el puerto manualmente como último recurso.
- **Android olvidó el vínculo.** En **Gestionar acceso** toca **Eliminar vínculo** y vuelve a vincular una vez.
- **Falta una voz.** Usa WhatsApp personal (no Business) en el perfil principal y prueba sin auriculares Bluetooth.
- **Android cierra la grabadora.** Quita las restricciones de batería de Recorder Intech.

## Almacenamiento
Las grabaciones se guardan dentro de la app. Desinstalar o borrar los datos las elimina: comparte una copia de las que quieras conservar. Puedes recortar, acortar silencios, reproducir y compartir desde **Grabaciones**.

## Sin Internet
La app no envía nada a Internet. Android exige el permiso de red incluso para conectarse a la depuración inalámbrica del propio teléfono, y la app solo lo usa con la dirección local 127.0.0.1.

## Compilación
Abre esta carpeta en Android Studio o ejecuta `gradlew.bat assembleRelease` en Windows con Java 17 y el SDK de Android 37. El APK se genera en `app/build/outputs/apk/release/`. La firma es la de depuración de la computadora que compila: si instalaste una versión firmada en otra computadora, Android no permitirá actualizarla encima.

Incluye una adaptación del componente de vinculación de LibADB Android y Bouncy Castle 1.84. Los avisos y licencias están en app/src/main/assets/licenses.
