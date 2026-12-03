# Red local, DLNA y Chromecast

El teléfono y los equipos tienen que estar en la **misma red Wi-Fi**.

## Carpetas compartidas (SMB)

1. Menú lateral → **Red local (SMB)**. Los equipos de la red aparecen solos al cabo de unos segundos.
2. Si uno no aparece, pulsa **+** y escribe su nombre o IP (por ejemplo `192.168.1.20`).
3. Si pide usuario y contraseña, la app los pregunta. Se guardan cifrados con Android Keystore.
4. Mantén pulsado un equipo para editar su usuario o eliminarlo.

Funciona con Windows, macOS, Linux (Samba) y NAS como WD My Cloud o Synology. Usa SMB 2 o 3.

## Películas y series del NAS en la biblioteca

Las carpetas del NAS pueden formar parte de **Películas** y **Series**, como las bibliotecas de Plex:

- **A mano:** en **Red local (SMB)**, mantén pulsada una carpeta y elige **Añadir a Películas** o
  **Añadir a Series**.
- **Automático:** **Red local (SMB) → Buscar bibliotecas en el NAS** (o en Ajustes). Mira los primeros
  niveles de cada recurso compartido de tus equipos guardados y propone las carpetas llamadas Películas,
  Movies, Cine, Series, TV Shows… Marcas las que quieras añadir. No recorre el NAS entero.

La app recorre la carpeta en segundo plano (hasta 8 niveles) y guarda un índice. Se salta las carpetas
`Sample`, `Extras`, `Trailers`, `@eaDir` o `#recycle`, y los vídeos de menos de 20 MB.

Nombres que entiende:

| Biblioteca | Ejemplos |
|---|---|
| Películas | `Avatar (2009).mkv` · `Avatar (2009)/película.mkv` · `Avatar.2009.1080p/…` · sin año: `Inception.mkv` |
| Series | `Breaking Bad/Season 1/S01E02.mkv` · `La Casa de Papel/Temporada 1/Capitulo 3.mp4` · `Serie 1x03.mkv` |

En las series manda el nombre de la carpeta de la serie. Por SMB no se sabe la duración, así que la
miniatura es el póster de TMDb (si tienes clave) o un fotograma del vídeo.

**Mantenimiento:** se vuelve a escanear al abrir la app (como mucho cada 6 horas) y con **Re-escanear**
en el menú lateral. En **Ajustes → Bibliotecas del NAS** ves cada carpeta con su número de vídeos y
la fecha del último escaneo, y puedes re-escanearla, cambiarla de tipo o quitarla (no se borra nada
del NAS). Si el NAS no responde, se conserva el índice y sus vídeos salen atenuados.

## Servidores UPnP/DLNA

1. Menú lateral → **Servidores (UPnP/DLNA)**.
2. Los servidores de la red aparecen solos. Si uno no sale, pulsa **+** y escribe su IP.

### Plex

Plex solo aparece si tiene el servidor DLNA activado:

1. En Plex Web: **Ajustes → (tu servidor) → DLNA**.
2. Marca **Habilitar el servidor DLNA** y guarda.

Las carátulas de Plex se muestran tal cual las sirve el servidor.

## Enviar a la TV (Chromecast)

1. Abre un vídeo y pulsa el botón de enviar, arriba a la derecha.
2. Espera unos segundos a que aparezcan los dispositivos y elige uno.
3. El móvil queda como mando: pausa, avance, posición. Para volver al teléfono: botón de enviar →
   **Dejar de enviar**.

Notas:

- La TV pide el vídeo al teléfono por la red local. Los vídeos del NAS pasan por el teléfono.
- El Chromecast debe poder reproducir el formato: MP4 y WebM funcionan siempre; MKV depende del modelo.
- Para encontrar los dispositivos se usa mDNS (`_googlecast._tcp`). Algunos routers con «aislamiento de
  clientes» o redes de invitados lo bloquean.

## Descargar al teléfono

Mantén pulsado un vídeo del NAS o de un servidor DLNA y elige **⋮ → Descargar al teléfono**. Se guarda
en `Películas/Vídeo` y aparece en la biblioteca al terminar.
