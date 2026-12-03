# Privacidad

Vídeo no tiene cuentas, anuncios ni analíticas. No envía nada a ningún servidor del desarrollador.

## Qué se guarda en el teléfono

| Dato | Dónde | Notas |
|---|---|---|
| Posiciones, historial, listas y accesos directos | Base de datos privada de la app | Se borra al desinstalar |
| Usuario y contraseña de los equipos SMB | Base de datos privada | La contraseña va cifrada con AES-256-GCM y una clave de Android Keystore, que no sale del teléfono |
| Miniaturas de vídeos de red | Caché de la app (como mucho 120 MB) | Se puede borrar desde Ajustes de Android → Apps → Vídeo |
| Carpetas protegidas | Ajustes de la app | Solo el identificador de la carpeta |

## Qué sale del teléfono

| Cuándo | A dónde | Qué |
|---|---|---|
| Al explorar la red | Equipos de tu red local | Peticiones SMB, UPnP/DLNA y mDNS |
| Al enviar a la TV | El Chromecast elegido | La dirección local del vídeo y su título |
| Al buscar actualizaciones (una vez al día, desactivable) | api.github.com y github.com | Nada tuyo: solo se pide la última versión publicada y, si aceptas, se descarga el APK |
| Solo con tu clave de TMDb | api.themoviedb.org e image.tmdb.org | El título y el año de tus películas y series |

## Copia de seguridad

La copia de seguridad (JSON) **no incluye contraseñas ni la clave de TMDb**. Sí incluye las rutas de
los vídeos y los nombres de los equipos de tu red: guárdala en un sitio privado.
