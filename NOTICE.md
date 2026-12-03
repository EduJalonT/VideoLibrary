# Avisos de terceros

Vídeo es software MIT (ver [LICENSE](LICENSE)). El APK incluye las librerías siguientes, cada una con
su licencia. No forman parte del repositorio: se descargan aparte (ver el README).

| Librería | Licencia | Proyecto |
|---|---|---|
| AndroidX Media3 (exoplayer, common, extractor, container, decoder, datasource, database) 1.11.1 | Apache License 2.0 | https://github.com/androidx/media |
| AndroidX ExifInterface 1.3.6 | Apache License 2.0 | https://developer.android.com/jetpack/androidx/releases/exifinterface |
| AndroidX Annotation 1.6.0 | Apache License 2.0 | https://developer.android.com/jetpack/androidx/releases/annotation |
| Guava 33.3.1-android y failureaccess 1.0.2 | Apache License 2.0 | https://github.com/google/guava |
| jcifs-ng 2.1.10 | GNU LGPL 2.1 | https://github.com/AgNO3/jcifs-ng |
| Bouncy Castle (bcprov-jdk18on) 1.78.1 | MIT (licencia de Bouncy Castle) | https://www.bouncycastle.org |
| SLF4J API 1.7.36 | MIT | https://www.slf4j.org |

## jcifs-ng (LGPL 2.1)

jcifs-ng se usa sin modificar, como librería. Su código fuente está en el enlace de arriba. Quien
quiera puede sustituirla por otra versión compatible: basta con dejar el `.jar` en `libs\` y
volver a compilar con `build.ps1`.

## Servicios externos

- **TMDb:** los pósters y las sinopsis vienen de The Movie Database. Solo se usan si el usuario pone
  su propia clave. *This product uses the TMDB API but is not endorsed or certified by TMDB.*
- **Cast:** el envío a Chromecast implementa el protocolo Cast v2 directamente y usa el receptor
  multimedia predeterminado del propio dispositivo. No incluye el SDK de Google Cast.

## Capturas

Los vídeos de `docs/screenshots/` son tráilers de *Big Buck Bunny* (2008) y *Sintel* (2010),
© Blender Foundation, con licencia Creative Commons Attribution 3.0.

Chromecast, Google TV y Android son marcas de Google LLC. Plex es marca de Plex, Inc. Samsung y
Galaxy son marcas de Samsung Electronics. Proyecto no afiliado a ninguna de ellas.
