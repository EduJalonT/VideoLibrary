# Red local, DLNA y Chromecast

El teléfono y los equipos tienen que estar en la **misma red Wi-Fi**.

## Carpetas compartidas (SMB)

1. Menú lateral → **Red local (SMB)**. Los equipos de la red aparecen solos al cabo de unos segundos.
2. Si uno no aparece, pulsa **+** y escribe su nombre o IP (por ejemplo `192.168.1.20`).
3. Si pide usuario y contraseña, la app los pregunta. Se guardan cifrados con Android Keystore.
4. Mantén pulsado un equipo para editar su usuario o eliminarlo.

Funciona con Windows, macOS, Linux (Samba) y NAS como WD My Cloud o Synology. Usa SMB 2 o 3.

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
