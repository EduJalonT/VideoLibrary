# Cómo contribuir

Gracias por el interés. Vídeo es un proyecto pequeño y personal, pero las mejoras son bienvenidas.

## Antes de empezar

- Abre un *issue* para contar el fallo o la idea antes de dedicarle mucho trabajo.
- Si es un fallo, indica el modelo del teléfono, la versión de Android, el tipo de archivo (contenedor y
  códecs) y de dónde venía: el teléfono, SMB, DLNA o Chromecast.

## Código

- Java 8 (`--release 8`) contra `android.jar` de la plataforma 34. La versión mínima de Android es 13.
- Sin Gradle: compila con `build.ps1` (ver el README).
- Textos de la interfaz en español, con tildes y signos de apertura (`¿`, `¡`, `«»`).
- Diseño Material 3 Expressive: usa los colores de `res/values/colors.xml` y los estilos de
  `res/values/styles.xml` en vez de valores sueltos.
- Nada sale del teléfono sin que el usuario lo pida. Por ejemplo, TMDb solo se usa con la clave del
  usuario. Ver [docs/PRIVACY.md](docs/PRIVACY.md).

## Lo que nunca se sube

- La carpeta `keystore\` (la clave de firma y su contraseña).
- Contraseñas, claves de API o tokens.
- Capturas o archivos con vídeos personales. Usa contenido libre, como las películas abiertas de Blender.
- La carpeta `build\` y las librerías `libs\*.jar`.

## Pull requests

1. Una rama por cambio, con un nombre que lo describa.
2. Compila y prueba en un dispositivo real. Di qué probaste y qué no.
3. Si cambias algo visible, adjunta una captura.
