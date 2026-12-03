# Vídeo

Reproductor y videoteca para Android (13 o superior) con diseño Material 3 Expressive, pensado para
teléfono y tablet. Se compila sin Gradle, con las herramientas del SDK de Android.

Versión actual: **7.0**

## Funciones

- **Biblioteca:** todos los vídeos, carpetas, películas y series (detectadas por el nombre del archivo),
  recién añadido, recién visto, listas de reproducción y vídeos no indexados.
- **Reproductor** basado en Media3/ExoPlayer:
  - pistas de audio y subtítulos que vienen dentro del vídeo, más subtítulos .srt externos (también ASS y PGS);
  - gestos de brillo, volumen y avance, bloqueo de pantalla, formato de imagen, velocidad;
  - ventana flotante (PiP) y reanudación donde lo dejaste.
- **Modo audio y segundo plano:** el sonido sigue con la pantalla apagada o fuera de la app, con controles
  en la notificación y en la pantalla de bloqueo.
- **Enviar a la TV:** Chromecast y TV con Google TV, sin el SDK de Google (protocolo Cast v2 propio).
- **Red local:**
  - carpetas compartidas SMB, con las contraseñas cifradas mediante Android Keystore;
  - servidores UPnP/DLNA, incluido Plex;
  - accesos directos de red.
- **Descargar al teléfono** vídeos del NAS o de un servidor DLNA (a `Películas/Vídeo`).
- **Carpetas privadas** protegidas con huella o con el PIN del dispositivo.
- **Pósters y sinopsis de TMDb** (opcional, con tu propia clave; sin clave no se envía nada).
- **Copia de seguridad:** exporta y restaura posiciones, historial, listas, accesos y equipos, sin contraseñas.
- **Miniaturas en caché** para los vídeos de red.

## Compilar

Necesitas:

- un JDK 17 o superior;
- las *build-tools* del SDK de Android (`aapt2`, `d8`, `zipalign`, `apksigner`);
- el `android.jar` de la plataforma 34.

```powershell
.\build.ps1 -Jdk <carpeta del JDK> -BuildTools <carpeta de build-tools> -AndroidJar <ruta a android.jar>
```

El APK queda en `build\Videos.apk`.

### Firma

La clave de firma se guarda en `keystore\` (excluida del repositorio):

- `keystore\videos.jks` es la clave;
- `keystore\password.txt` guarda su contraseña.

Si no existen, `build.ps1` crea una clave nueva con una contraseña aleatoria. Un APK firmado con una
clave distinta no se instala encima de uno anterior: guarda esa carpeta.

### Librerías

Van en `libs\` como `.jar` y no están en el repositorio. De cada AAR se usa su `classes.jar`.

| Librería | Versión | Origen |
|---|---|---|
| androidx.media3: exoplayer, common, extractor, container, decoder, datasource, database | 1.11.1 | Google Maven (AAR) |
| androidx.exifinterface:exifinterface | 1.3.6 | Google Maven (AAR) |
| androidx.annotation:annotation | 1.6.0 | Google Maven |
| com.google.guava:guava | 33.3.1-android | Maven Central |
| com.google.guava:failureaccess | 1.0.2 | Maven Central |
| eu.agno3.jcifs:jcifs-ng | 2.1.10 | Maven Central |
| org.bouncycastle:bcprov-jdk18on | 1.78.1 | Maven Central |
| org.slf4j:slf4j-api | 1.7.36 | Maven Central |

## Estructura

| Ruta | Contenido |
|---|---|
| `src/com/videolibrary/app/` | código Java |
| `res/` | diseños, iconos y colores |
| `tools/AddDex.java` | mete los `.dex` en el APK |
| `build.ps1` | compilación completa |
