# Primeros pasos

## 1. Instalar

1. Descarga `Video.apk` de la última release en el teléfono o la tablet (Android 13 o superior).
2. Ábrelo. Android pedirá permitir instalar apps desde esa fuente (el navegador o Mis archivos).
3. Si ya tenías una versión anterior firmada con la misma clave, se instala encima y conserva tus datos.

## 2. Permisos

| Permiso | Para qué | ¿Obligatorio? |
|---|---|---|
| Fotos y vídeos | Ver los vídeos del teléfono en la biblioteca | Sí, para la biblioteca |
| Acceso a todos los archivos | Explorador de almacenamiento y subtítulos `.srt` automáticos. Se activa en **Ajustes → Acceso a todos los archivos** | No |
| Notificaciones | Controles del modo audio y progreso de las descargas | Recomendado |
| Dispositivos cercanos / Wi-Fi | Encontrar equipos SMB, servidores DLNA y Chromecast en la red | Solo para la red |

## 3. Primer uso

- **Biblioteca:** al abrir la app verás todos tus vídeos. Cambia entre **Vídeos** y **Carpetas** con el
  selector de arriba, y ordena por fecha, título o tamaño.
- **Reproducir:** toca un vídeo y la reproducción empieza sola. Desliza a la izquierda para el brillo y a
  la derecha para el volumen; toca dos veces para saltar.
- **Modo audio:** en el reproductor, botón de auriculares. Ya puedes apagar la pantalla.
- **Red:** menú lateral → **Red local (SMB)** o **Servidores (UPnP/DLNA)**. Ver [NETWORK.md](NETWORK.md).

## 4. Ajustes recomendados

- **Reanudar vídeos:** «Automáticamente» (por defecto) o «Preguntar».
- **Reproducción continua:** pasa al siguiente vídeo de la carpeta o la lista.
- **Pósters y sinopsis:** opcional, con tu clave de TMDb.
- **Copia de seguridad:** exporta una copia de vez en cuando (Ajustes → Exportar copia).

## Actualizar

Desde la versión 8.0 la app se actualiza sola desde GitHub:

1. Al abrirla (una vez al día) busca la última release. También puedes ir a **Ajustes → Buscar
   actualizaciones**.
2. Si hay una versión nueva, pulsa **Actualizar**. Se descarga el APK con una barra de progreso.
3. La primera vez Android pide permitir que Vídeo instale apps: activa el interruptor (en Samsung,
   **Conceder permiso**; en otros, **Permitir de esta fuente**) y vuelve. La actualización sigue sola.
4. Confirma la instalación. Puede aparecer Google Play Protect, porque la app no viene de Play Store:
   **Analizar app** la envía a Google para revisarla; en **Más detalles** está **Instalar sin analizar**.
   Los datos se conservan.

Solo se instala un APK firmado con la misma clave que la app que ya tienes. A mano también vale: instala
el APK nuevo encima del anterior.
