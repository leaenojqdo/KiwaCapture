# KiwaCapture

**KiwaCapture** es una aplicación Android nativa (Kotlin + Jetpack Compose) que integra el motor Go existente de grabación y monitorización de transmisiones de Chaturbate y Stripchat mediante `gomobile` (`KiwaCaptureEngine.aar`), distribuida exclusivamente a través de **GitHub Releases**.

## Arquitectura

- **Motor Go (`engine/`, `channel/`, `chaturbate/`, `stripchat/`, `internal/`, `entity/`, `site/`)**: Se conserva intacto para compilación ARM64 vía `gomobile bind` (`-javapkg=com.kiwacapture.engine`). Los paquetes de escritorio (Gin, CLI, plantillas HTML, SSE, Chromium helper) no se incluyen en el APK Android.
- **Integración Android (`app/src/main/java/io/github/leaenojqdo/kiwacapture/`)**:
  - `engine/`: DTOs JSON versionados (`EngineJsonCodec`) y enlace real `GomobileEngineFactory` hacia `com.kiwacapture.engine.engine.Engine` / `com.kiwacapture.engine.Engine`. **No** simula grabaciones si el AAR no está presente.
  - `security/`: `KeystoreSecretStore` (AES-256-GCM en Android Keystore para cookies y `stripchat_pd_key`) y `LogRedactor`.
  - `data/`: Base de datos Room (`channels`, `recordings`) y `SettingsRepository` (DataStore).
  - `storage/`: Staging privado (`filesDir/kiwacapture/staging`), `completed/`, `recovery/`, y `StagingFileExporter` con exportación verificada por tamaño exacto y SHA-256 hacia `Movies/KiwaCapture` (MediaStore) o carpetas personalizadas vía SAF.
  - `service/` & `notifications/`: `EngineCoordinator` (instancia única por proceso, llamadas bloqueantes serializadas en `Dispatchers.IO`) y `RecordingForegroundService` (`specialUse` con notificación persistente y botón `Detener`).
  - `ui/`: Interfaz Frutiger Aero / Glassmorphism ligera con 6 secciones (`Inicio`, `Canales`, `Grabaciones`, `Recuperación`, `Actividad`, `Ajustes`), temas oscuro/claro, iconos adaptativos y tipografías locales.

## Integración del AAR (`KiwaCaptureEngine.aar`)

Coloca el artefacto compilado ARM64 en:

```text
app/libs/KiwaCaptureEngine.aar
```

El archivo `app/build.gradle.kts` lo detecta e incorpora automáticamente cuando existe.

## Secretos de GitHub necesarios para Releases firmadas

El workflow `.github/workflows/android-release.yml` exige una clave de firma estable (nunca usa la clave debug para Release). Configura estos 4 secretos en el repositorio:

- `KIWA_KEYSTORE_BASE64`: archivo `.keystore`/`.jks` codificado en Base64.
- `KIWA_KEYSTORE_PASSWORD`: contraseña del keystore.
- `KIWA_KEY_ALIAS`: alias de la clave de firma.
- `KIWA_KEY_PASSWORD`: contraseña de la clave.

Al publicar un tag `vX.Y.Z`, el workflow ejecuta las pruebas Go y Kotlin, compila el AAR, firma el APK ARM64 y publica `KiwaCapture-vX.Y.Z-arm64.apk` junto con su `.sha256` en GitHub Releases.

## Compatibilidad y limitaciones

- Mínimo: **Android 11 (API 30)**, arquitectura prioritaria **ARM64 (`arm64-v8a`)**.
- Sin Google Play, sin telemetría, sin publicidad y sin desactivar verificación TLS.
- Android 12+ restringe el inicio de servicios foreground desde segundo plano; Android 13+ requiere permiso de notificaciones; los modos de ahorro de batería no eliminan las restricciones del sistema operativo.
- La integración con **KiwaSync** no está activa aún; queda reservada la interfaz `RemoteArchiveUploader` en `domain/sync/`.

## Estado de verificación

- La compilación y las pruebas locales JVM/Robolectric se ejecutan con Gradle (`./gradlew :app:testDebugUnitTest`).
- **Pendiente de prueba física** en dispositivo Android 11 ARM64 con `KiwaCaptureEngine.aar` integrado.
