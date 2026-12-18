# GIBER — Multimedia local y control remoto

[English](README.md) · [Arquitectura](docs/ARCHITECTURE.md) · [Seguridad](SECURITY.md) · [Lista de publicación](docs/RELEASE_CHECKLIST.md)

GIBER convierte una tablet Android en un reproductor de videos locales que puedes controlar desde el navegador del teléfono. Está diseñado para una red privada creada por el hotspot nativo de Android, sin cuenta en la nube ni suscripción. La vista de cámara es opcional y requiere autorización explícita en la tablet.

**Versión:** 1.0.0 — primera versión de código fuente. Basada en la candidata v0.9.2 validada en hardware físico, sin funciones nuevas. Otros dispositivos y versiones de Android requieren validación independiente.

## Funciones

- Biblioteca desde memoria interna o microSD, mediante el selector de archivos y carpetas de Android.
- Búsqueda, miniaturas, favoritos, anterior/siguiente, avance, pausa, detener y temporizador.
- Panel web con controles de reproducción y cámara persistentes, volumen multimedia y brillo de la app.
- Vista de cámara frontal/trasera según hardware, sin audio ni grabación.
- HTTPS con CA independiente por instalación, códigos QR privados y revocación de accesos.
- Asistente de configuración, selección de interfaz local, aviso opcional tras el arranque, app de inicio opcional y kiosco de sesión.
- Español, inglés, idioma automático, tema claro/oscuro/automático y nombre personalizado.

La versión no incluye nube, acceso remoto por Internet, reproducción automática del siguiente video, listas, modo aleatorio ni historial.

## Requisitos

- Tablet con Android 13 (API 33) o superior y hotspot nativo con interfaz seleccionable.
- Teléfono iOS o Android que permita conectarse al hotspot y confiar en la CA local.
- Archivos de video propios o autorizados. Los formatos reproducibles dependen de los codecs del dispositivo.
- Para compilar: Android Studio, SDK requerido por Gradle y JDK compatible con el proyecto.

Probado en la tablet Android 15 original y teléfonos iOS y Android. No se garantiza compatibilidad universal; valida el hardware y navegador concretos.

## Compilación

Abre el proyecto en Android Studio, sincroniza Gradle e instala los SDK indicados. También puedes usar el wrapper incluido:

```sh
./gradlew assembleDebug
adb devices
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n com.giber.mediasystem/.MainActivity
```

En Windows usa `gradlew.bat`. Activa depuración USB solo si instalas con ADB. No distribuyas la APK debug como versión de producción.

## Configuración inicial

1. Abre GIBER y sigue el asistente.
2. Activa el hotspot nativo de la tablet, con contraseña privada robusta, y conecta el teléfono.
3. Selecciona la interfaz local: su IP debe coincidir con la puerta de enlace del teléfono. No selecciones la red Wi-Fi de entrada ni VPN.
4. Inicia HTTPS. GIBER crea o reutiliza la identidad privada de esa instalación. Exporta únicamente la CA pública, normalmente `Giber-Local-CA.cer`.
5. Transfiere ese certificado directamente desde tu tablet por un medio de confianza. No instales una CA de origen desconocido.
6. Instala y habilita la confianza en el teléfono (ver abajo). Escanea el QR privado correspondiente a la plataforma.
7. Selecciona la carpeta de videos. GIBER mantiene acceso de lectura; no copia ni borra los archivos originales.
8. Para ver cámaras, habilita expresamente el monitor en la tablet y concede permiso de cámara de Android.

### iPhone

Instala el perfil del certificado desde Configuración y habilita confianza completa en General > Información > Configuración de confianza de certificados. Abre el QR de iOS en Safari o Brave. Usa el hostname local y el puerto 8443; depende de mDNS.

### Android

Instala el archivo como **certificado de CA** en los ajustes de seguridad/credenciales (los nombres cambian según fabricante). Abre el QR de Android en un navegador compatible; usa la IP del hotspot y el puerto 8444. Si cambia la IP, escanea el nuevo QR. Si hay advertencias HTTPS, detente y comprueba certificado, red y dirección; no omitas la advertencia.

La CA corresponde a cada instalación. Elimínala del teléfono cuando dejes de usar esa instalación. No compartas el QR ni la URL completa: incluyen credenciales.

## Solución de problemas

- **No aparece la interfaz local:** comprueba el hotspot y vuelve a seleccionarla; algunos dispositivos pueden no exponer una interfaz compatible.
- **HTTPS inaccesible:** verifica estado del servidor, conexión al hotspot, confianza en CA, QR vigente y puerta de enlace. Para Android, usa conexión por IP; el hostname depende de mDNS.
- **microSD/video no disponible:** confirma que Android detecta la tarjeta, actualiza o vuelve a autorizar la carpeta y prueba un video conocido en memoria interna.
- **Cámara no disponible:** comprueba el permiso de Android y la autorización local; prueba la otra cámara si existe. Verifica que se apaga al dejar de pedir imágenes.
- **Kiosco:** el PIN de sesión protege el panel de la app, no sustituye las protecciones del sistema. Configura por separado la fijación nativa de pantalla y el desbloqueo requerido.

## Privacidad

Usa GIBER solo en una red privada de confianza; no publiques los puertos en Internet. La vista de cámara es un apoyo complementario, no un monitor infantil certificado ni sistema de alertas o sustituto de supervisión directa. Respeta la privacidad ajena. No publiques QR reales, claves, certificados privados ni videos personales.

## Licencia

El código propio de GIBER usa la [licencia MIT](LICENSE). Las dependencias y contenido multimedia mantienen sus términos correspondientes: [revisión de terceros](docs/THIRD_PARTY.md).
