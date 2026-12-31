# Dahua TV — Visor Local de Cámaras para Google TV / Android TV

Aplicación nativa y liviana para **Google TV** y **Android TV** diseñada para ver en vivo las cámaras de un DVR/XVR Dahua (probada para **DH-XVR5108H-I2**, Firmware V4.x, Safe Baseline V2.1 y otros modelos Dahua compatibles con RTSP).

## Características
- **100% Red Local (LAN):** No requiere abrir puertos, ni nube, ni exponer tu DVR a internet.
- **Ingreso rápido:** Guarda la IP local, usuario y contraseña cifrados localmente en el TV Box (`EncryptedSharedPreferences`) para abrir directo en las cámaras.
- **Vistas de 1, 4, 8 y 16 cámaras:**
  - **1 cámara:** Pantalla completa en **HD (Main-stream)**, con audio opcional.
  - **4 cámaras (2×2):** Con paginación rápida (1–4, 5–8, etc.).
  - **8 cámaras (3×3):** 8 cámaras en proporción 16:9 + 1 recuadro de reloj/estado del DVR.
  - **16 cámaras (4×4):** Todas las cámaras en pantalla simultáneamente.
- **Fluidez en TV Box:** Usa **LibVLC** con RTSP por TCP, Sub-stream automático en grillas (4/8/16), arranque escalonado para no saturar el DVR y reconexión automática si una cámara pierde señal.
- **Nombres reales de cámaras:** Lee automáticamente los nombres configurados en tu DVR (vía HTTP Digest local opcional) o muestra `CH 1`..`CH 16`.
- **Prueba de conexión integrada:** Valida IP, puerto RTSP y credenciales antes de guardar.

---

## Controles con el control remoto normal de TV Box

| Botón del control | En grilla (4 / 8 / 16) | En 1 cámara (pantalla completa) |
|---|---|---|
| **Flechas (▲ ▼ ◀ ▶)** | Mueve el marco cian entre cámaras. Al llegar al borde izquierdo/derecho en varias páginas cambia de página. **▲ desde la fila superior** abre el menú. | **◀ / ▶** cambia a la cámara anterior / siguiente. **▲** abre el menú. |
| **OK / Enter (Centro)** | Abre la cámara seleccionada en pantalla completa (HD). | Abre / cierra la barra superior de menú. |
| **Atrás (Back)** | Abre o cierra la barra superior de menú. | Vuelve a la grilla anterior (4 / 8 / 16). |
| **Menú / Info** | Abre o cierra la barra superior de menú. | Abre o cierra la barra superior de menú. |
| **Canal + / Canal −** | Cambia de página (ej. 1–4 / 5–8). | Cambia de cámara. |
| **Teclas 1 al 9** *(si tiene)* | Salta directo a esa cámara en pantalla completa. | Salta directo a esa cámara. |

---

## Cómo compilar el `.apk` en GitHub e instalarlo con Downloader

> **Seguridad:** El repositorio en GitHub contiene únicamente el código de la app vacía. **Nunca** se guarda tu IP ni tu contraseña en GitHub; esos datos se ingresan únicamente en tu TV Box.

### Paso 1: Subir el proyecto a un repositorio público en GitHub
1. Creá un repositorio **público** nuevo en [github.com/new](https://github.com/new) (por ejemplo: `dahua-tv`), sin README ni `.gitignore`.
2. En esta carpeta, ejecutá en PowerShell (reemplazando `TU_USUARIO` y `dahua-tv`):
   ```powershell
   git init -b main
   git add .
   git commit -m "Initial release Dahua TV"
   git remote add origin https://github.com/TU_USUARIO/dahua-tv.git
   git push -u origin main
   ```

### Paso 2: Esperar la compilación automática (~2–3 minutos)
1. Entrá a tu repositorio en GitHub → pestaña **Actions**.
2. Verás ejecutándose el workflow **Build & Release Dahua TV APK**.
3. Cuando termine en verde (✓), entrá a **Releases** (a la derecha de la página principal del repo): verás el archivo **`DahuaTV.apk`** publicado automáticamente.

### Paso 3: Crear el código numérico corto para Downloader
1. Copiá el enlace fijo de tu última versión:
   ```
   https://github.com/TU_USUARIO/dahua-tv/releases/latest/download/DahuaTV.apk
   ```
2. Entrá a **[https://go.aftvnews.com](https://go.aftvnews.com)**, pegá ese enlace y hacé clic en **Shorten**.
3. Te dará un **código numérico corto** (de 5 o 6 dígitos).

### Paso 4: Instalar en Google TV / Android TV
1. Instalá la app **Downloader** (by AFTVnews) desde Google Play Store en tu TV Box.
2. Abrí **Downloader**, ingresá el **código numérico corto** y presioná **Go**.
3. Se descargará `DahuaTV.apk` y te pedirá instalarlo (la primera vez Android TV te pedirá habilitar *"Instalar apps desconocidas"* para Downloader).
4. Abrí **Dahua TV**, ingresá la **IP local de tu DVR** (ej. `192.168.1.108`), usuario (`admin`), contraseña, tocá **Probar conexión** y luego **Guardar y Ver Cámaras**.

---

## Notas sobre tu Dahua DH-XVR5108H-I2
- Puerto RTSP por defecto: **`554`** (verificá en el menú del DVR: *Red → Puerto → Puerto RTSP* y *Red → RTSP* habilitado).
- Puerto HTTP por defecto: **`80`** (opcional, solo se usa para leer los nombres de las cámaras).
- Si usás Wi-Fi en el TV Box, dejá marcada la opción **Usar RTSP por TCP** (activada por defecto) para evitar cortes o imagen pixelada.
