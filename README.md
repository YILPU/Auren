# Auren

Reproductor de música sin conexión, con diseño minimalista.

- **App web / iPad / PC:** https://yilpu.github.io/Auren/ (instalable desde el navegador)
- **Android:** [descargar la APK](https://yilpu.github.io/Auren/Auren.apk) (Android 8 o superior)

- **Emisoras:** emisoras colombianas en vivo del directorio abierto [Radio Browser](https://www.radio-browser.info/)
- **Podcasts:** los más escuchados en Colombia según Apple Podcasts, con búsqueda y episodios
- **Sincronización:** directa entre dispositivos por WebRTC con [PeerJS](https://peerjs.com/); la música no se guarda en ningún servidor

## Carpetas

- `docs/`: la interfaz y la app web (GitHub Pages sirve esta carpeta)
- `android/`: la app de Android. Usa la misma interfaz, pero el audio lo reproduce el motor nativo de Android con el archivo original
- `android/build.sh`: compila la APK. La clave de firma no está en el repositorio

El identificador interno (`com.yilpu.surco`) se conserva del nombre anterior: cambiarlo haría perder la biblioteca al actualizar.
