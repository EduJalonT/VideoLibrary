# Problemas conocidos

Versión 8.1.

## Bibliotecas del NAS

- El primer escaneo de una carpeta grande puede tardar varios minutos (SMB lista carpeta a carpeta).
- Por SMB no se conoce la duración: las películas se reconocen solo por el nombre y la carpeta.
- Sin clave de TMDb, la miniatura es un fotograma que se pide al NAS la primera vez (luego queda en caché).

## Reproducción

- **DTS, DTS-HD y Dolby TrueHD:** el audio solo suena si el teléfono trae los decodificadores. En
  muchos teléfonos no los trae, y la app avisa de que el códec no es compatible. El vídeo sí se ve.
- **Vídeos 4K HDR muy pesados por la red:** dependen de la velocidad de la Wi-Fi y del NAS. Por SMB
  pueden tardar unos segundos en empezar.

## Chromecast

- Solo se reproduce lo que admite el propio Chromecast. Algunos MKV con audio DTS o subtítulos PGS no
  se reproducen en la TV.
- Los subtítulos externos `.srt` no se envían todavía a la TV.

## Interfaz

- **Tablet:** el diseño de tablet se ha probado simulando la pantalla de una Galaxy Tab S6 Lite en un
  Galaxy A34, no en una tablet física.
- **Menú lateral:** al desplazarlo, la cabecera pasa por debajo de la barra de estado. Es solo estético.

## Carpetas privadas

- Ocultan los vídeos dentro de la app. **No cifran los archivos:** otras apps (Galería, Mis archivos)
  los siguen viendo.
- Hace falta tener configurado un bloqueo de pantalla (huella, PIN o patrón).

## Descargas

- Sin permiso de notificaciones la descarga funciona, pero no se ve el progreso.

## Actualizaciones

- Las versiones 7.0 y anteriores no traen el actualizador: hay que instalar la 8.0 a mano una vez.
- GitHub limita las consultas sin cuenta a 60 por hora y por IP. Si se supera, la búsqueda falla y se
  reintenta al día siguiente.

## Firma

- Un APK firmado con otra clave no se instala encima del anterior. Hay que desinstalar, y se pierden
  las posiciones y los ajustes. Exporta antes una copia de seguridad.
