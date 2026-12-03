# Vídeo

**Tu videoteca y reproductor para Android, en casa y en la red.**

Reproductor y biblioteca de vídeos para teléfonos y tablets con **Android 13 o superior**, con diseño
**Material 3 Expressive**. Ordena los vídeos del teléfono en películas y series. También reproduce lo
que tengas en el NAS por **SMB** o **UPnP/DLNA** (Plex incluido) y lo envía a la TV con **Chromecast**.
Además, puede seguir sonando con la pantalla apagada.

> Versión **8.1**. Probada en un Galaxy A34 5G (Android 14). El diseño de tablet se ha probado
> simulando la pantalla de una Galaxy Tab S6 Lite en el mismo teléfono. Consulta
> [docs/KNOWN-ISSUES.md](docs/KNOWN-ISSUES.md) antes de instalarla.
>
> Se compila sin Gradle, solo con las herramientas del SDK de Android (`build.ps1`).

## Capturas

![Películas: la biblioteca ordenada por título y año](docs/screenshots/peliculas.png)

| Reproductor | Modo audio |
|---|---|
| ![Reproductor con controles, barra de progreso ondulada y botones de pista, subtítulos, velocidad y TV](docs/screenshots/reproductor.png) | ![Modo audio: pantalla negra y el sonido sigue](docs/screenshots/modo-audio.png) |

| Menú lateral | Ajustes |
|---|---|
| ![Menú lateral con Biblioteca, Red y archivos y App](docs/screenshots/menu.png) | ![Ajustes agrupados en tarjetas](docs/screenshots/ajustes.png) |

Los vídeos de las capturas son los tráilers de *Big Buck Bunny* y *Sintel*, de la Blender Foundation
(CC BY 3.0, [peach.blender.org](https://peach.blender.org) y [durian.blender.org](https://durian.blender.org)).

## Qué hace

| Función | Cómo se usa |
|---|---|
| Biblioteca | Menú lateral → **Biblioteca**. Ofrece varias vistas: todos los vídeos (por vídeo o por carpeta), **Películas**, **Series** (agrupadas por temporada), **Recién añadido**, **Recién visto**, **Listas de reproducción** y **Vídeos no indexados**. Las películas y las series se detectan por el nombre del archivo, por ejemplo `Título (2010).mp4` o `Serie S01E02.mkv` |
| Reproductor | Basado en Media3/ExoPlayer. Lee las pistas de audio y los subtítulos que trae el vídeo, también ASS y PGS, y carga solo el `.srt` que tenga el mismo nombre. Admite gestos de brillo, volumen y avance, doble toque para saltar, bloqueo de pantalla, formato de imagen, velocidad, cola de reproducción y ventana flotante (PiP) |
| Reanudar | Recuerda dónde te quedaste, también en los vídeos de red. **Ajustes → Reanudar vídeos**: automáticamente, preguntar o nunca |
| Modo audio | Botón de auriculares en el reproductor. La pantalla queda en negro, el vídeo deja de decodificarse para ahorrar batería y el sonido sigue con la pantalla apagada. Los controles están en la notificación y en la pantalla de bloqueo |
| Segundo plano | **Ajustes → Seguir oyendo en segundo plano**: al salir de la app el audio continúa |
| Enviar a la TV | Botón de enviar en el reproductor. Busca Chromecast y TV con Google TV en la misma Wi-Fi y manda el vídeo, también desde el NAS. Desde el móvil se puede pausar, avanzar y dejar de enviar. Usa el protocolo Cast v2 directamente, sin el SDK de Google |
| Películas y series del NAS | Como en Plex: en **Red local (SMB)** mantén pulsada una carpeta y elige **Añadir a Películas** o **Añadir a Series**, o usa **Buscar bibliotecas en el NAS**, que propone las carpetas llamadas Películas, Movies, Series, TV… La app las recorre en segundo plano y mezcla sus vídeos con los del teléfono, con pósters y reanudar. Entiende `Película (2010).mkv`, `Película (2010)/archivo.mkv` y `Serie/Temporada 1/…`. Se vuelven a escanear al abrir la app (como mucho cada 6 horas) y con **Re-escanear**; se gestionan en **Ajustes → Bibliotecas del NAS**. Si el NAS está apagado, sus vídeos salen atenuados |
| Red local (SMB) | Menú lateral → **Red local (SMB)**. Encuentra los equipos de la red o permite añadirlos por nombre o IP. Las contraseñas se cifran con Android Keystore |
| Servidores (UPnP/DLNA) | Menú lateral → **Servidores (UPnP/DLNA)**. Muestra los servidores DLNA de la red, Plex incluido (con DLNA activado), con sus carátulas. Si uno no aparece, se puede añadir por IP |
| Descargar al teléfono | Mantén pulsado un vídeo del NAS o de un servidor DLNA y elige **⋮ → Descargar al teléfono**. Se guarda en `Películas/Vídeo`, con el progreso y un botón para cancelar en la notificación |
| Carpetas privadas | Pestaña **Carpetas**: mantén pulsada una carpeta y elige **Proteger con huella**. Sus vídeos se ocultan en toda la biblioteca hasta abrirla con la huella o el PIN, y se vuelve a bloquear al salir de la app |
| Pósters y sinopsis | **Ajustes → Pósters y sinopsis** con tu propia clave de [TMDb](https://www.themoviedb.org). Sin clave no se envía nada. Los resultados se guardan para no repetir búsquedas |
| Copia de seguridad | **Ajustes → Copia de seguridad**: exporta y restaura en un archivo JSON las posiciones, el historial, las listas, los accesos directos y los equipos. Las contraseñas y la clave de TMDb no se incluyen. Restaurar añade sin duplicar |
| Gestión de archivos | Al seleccionar vídeos de la biblioteca se pueden renombrar, mover, copiar, compartir, enviar a la papelera, ver sus detalles y marcarlos como vistos o no vistos |
| Actualizaciones | **Ajustes → Actualizaciones**. La app consulta una vez al día las [releases](../../releases) de este repositorio y avisa si hay una versión nueva. Con **Actualizar** descarga el APK y Android pide confirmar la instalación. Se puede desactivar o buscar a mano |
| Tablet | En pantallas grandes la cuadrícula se adapta, el menú lateral queda fijo y los ajustes se centran |

## Instalar

Descarga `Video.apk` de la última [release](../../releases) e instálalo en el teléfono (Android pedirá
permitir instalar apps de esa fuente). O compílalo tú (abajo). Después, la propia app te avisa de las
versiones nuevas.
Ver [docs/GETTING-STARTED.md](docs/GETTING-STARTED.md) para los permisos y la configuración de la red.

## Compilar

Requisitos:

- JDK 17 o superior;
- *build-tools* del SDK de Android (`aapt2`, `d8`, `zipalign`, `apksigner`);
- el `android.jar` de la plataforma 34;
- las librerías de la tabla de abajo, en `libs\`.

```powershell
.\build.ps1 -Jdk <carpeta del JDK> -BuildTools <carpeta de build-tools> -AndroidJar <ruta a android.jar>
```

El APK queda en `build\Videos.apk`.

La clave de firma vive en `keystore\` (`videos.jks` y `password.txt`). Si no existe, `build.ps1` la crea
con una contraseña aleatoria. **Esa carpeta no se sube nunca al repositorio** (está en `.gitignore`).
Un APK firmado con otra clave no se instala encima del anterior.

### Librerías

Van en `libs\` como `.jar`, y de cada AAR se usa su `classes.jar`. No están en el repositorio.

| Librería | Versión | Origen |
|---|---|---|
| androidx.media3: exoplayer, common, extractor, container, decoder, datasource, database | 1.11.1 | Google Maven (AAR) |
| androidx.exifinterface:exifinterface | 1.3.6 | Google Maven (AAR) |
| androidx.annotation:annotation | 1.6.0 | Google Maven |
| com.google.guava:guava · failureaccess | 33.3.1-android · 1.0.2 | Maven Central |
| eu.agno3.jcifs:jcifs-ng | 2.1.10 | Maven Central |
| org.bouncycastle:bcprov-jdk18on | 1.78.1 | Maven Central |
| org.slf4j:slf4j-api | 1.7.36 | Maven Central |

## Estructura

| Carpeta | Contenido |
|---|---|
| `src/com/videolibrary/app/` | La app (Android, Java) |
| `res/` | Diseños, iconos, colores y temas |
| `tools/` | `AddDex.java`, que mete los `.dex` en el APK |
| `docs/` | Documentación y capturas |
| `build.ps1` | Compilación completa: aapt2 → javac → d8 → zipalign → apksigner |

## Documentación

- [Primeros pasos](docs/GETTING-STARTED.md)
- [Red local, DLNA y Chromecast](docs/NETWORK.md)
- [Problemas conocidos](docs/KNOWN-ISSUES.md)
- [Privacidad](docs/PRIVACY.md)
- [Cómo contribuir](CONTRIBUTING.md)

## Licencia y créditos

MIT. Ver [LICENSE](LICENSE) y [NOTICE.md](NOTICE.md) para las licencias de las librerías de terceros.
Proyecto no afiliado a Google, Plex, Samsung ni TMDb. Las marcas pertenecen a sus propietarios.
