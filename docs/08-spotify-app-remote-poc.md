# Spotify App Remote PoC - Documentación Técnica

## Visión General

Este documento describe la implementación del Proof of Concept (PoC) para la integración del Spotify App Remote SDK en BitChord.

## Arquitectura

### Componentes Principales

1. **`SpotifyRemoteController.kt`** - Controlador central que maneja:
   - Conexión con la app oficial de Spotify
   - Control de reproducción (play, pause, skip, seek)
   - Suscripción a cambios de PlayerState
   - Estado de conexión mediante `StateFlow`

2. **`SpotifyRemoteDebugScreen.kt`** - Pantalla de debug con UI de Compose Material3 que permite:
   - Visualizar estado de conexión
   - Control de reproducción manual
   - Mostrar información de pista actual

3. **`SpotifyRemoteController` API**:
   ```kotlin
   // Conexión
   controller.connect(lifecycleOwner)
   controller.disconnect()

   // Control
   controller.play("spotify:track:...")
   controller.pause()
   controller.play() // reanudar
   controller.skipToNext()
   controller.skipToPrevious()
   controller.setVolume(0..100)
   controller.seekTo(positionMs)
   controller.togglePlayPause()

   // Estado
   controller.connectionState.collectAsStateWithLifecycle()
   controller.playbackInfo.collectAsStateWithLifecycle()
   ```

## Dependencias

### Estado de Verificación de Dependencias

✅ **VERIFICADO**: La dependencia Spotify App Remote v0.8.0 **NO está en Maven Central**. Se ha descargado el AAR oficial de GitHub.

### Dependencias Finalizadas (Implementadas)

```kotlin
// build.gradle.kts - Dependencias Spotify App Remote (líneas 504-516)
// ---- Spotify App Remote (Proof of Concept) ----
// https://developer.spotify.com/documentation/android
//
// Spotify App Remote SDK v0.8.0 is NOT available on Maven Central as of December 2026.
// Use the official AAR file from:
// https://github.com/spotify/android-sdk/releases/tag/v0.8.0-appremote_v2.1.0-auth
// Downloaded from: https://raw.githubusercontent.com/spotify/android-sdk/v0.8.0-appremote_v2.1.0-auth/app-remote-lib/spotify-app-remote-release-0.8.0.aar
// License: Apache 2.0
implementation(files("libs/spotify-app-remote-release-0.8.0.aar"))
implementation("com.spotify.android:auth:2.1.0")
implementation("com.google.code.gson:gson:2.10.1")  // Requerido por App Remote SDK
```

### Archivo AAR Descargado

- **Ubicación**: `app/libs/spotify-app-remote-release-0.8.0.aar` (132,749 bytes)
- **URL original**: https://raw.githubusercontent.com/spotify/android-sdk/v0.8.0-appremote_v2.1.0-auth/app-remote-lib/spotify-app-remote-release-0.8.0.aar
- **Package**: `com.spotify.android.appremote`
- **License**: Apache 2.0 (ver AndroidManifest.xml dentro del AAR)

### BuildConfig Fields

```kotlin
buildConfigField("String", "SPOTIFY_CLIENT_ID", "...")
buildConfigField("String", "SPOTIFY_REDIRECT_URI", "...")
buildConfigField("boolean", "SHOW_SPOTIFY_DEBUG_SCREEN", "true")  // Solo debug
buildConfigField("String", "BUILD_TYPE", "...")
```

### Dependencia Gson (Requerida y Agregada)

✅ **AGREGADO**: `com.google.code.gson:gson:2.10.1` ya está declarado en build.gradle.kts línea 516.

**Verificado**: La dependencia existe en el archivo `app/build.gradle.kts`.

## Políticas de Spotify

### Permisos Requeridos

- `app-remote-control` o `app-remote-control:playback-control`

### Restricciones Importantes

1. **NO sustituir** la experiencia principal de Spotify
2. **NO mezclar** audio de diferentes servicios
3. **NO permitir** reproducción comercial
4. **Requiere** la app Spotify oficial instalada en el dispositivo

## Uso

### 1. Configurar credenciales

Crear `local.properties` (no versionado, está en `.gitignore`):
```
SPOTIFY_CLIENT_ID=tu_client_id_aqui
SPOTIFY_REDIRECT_URI=http://com.music.bitchord/callback
```

### 2. Registrar la aplicación en Spotify Dashboard

1. Visitar: https://developer.spotify.com/dashboard
2. Crear una nueva aplicación
3. Agregar paquete: `com.music.bitchord` (dev) o `com.dev.bitchord`
4. Configurar redirect URI exacto

### 3. Integrar en la UI

```kotlin
val controller = remember { SpotifyRemoteController(context) }

if (BuildConfig.DEBUG && BuildConfig.SHOW_SPOTIFY_DEBUG_SCREEN) {
    SpotifyRemoteDebugScreen(controller) { /* navigate up */ }
}
```

## Flujo de Autenticación

```
1. User inicia conexión
2. SpotifyAppRemote.connect() -> muestra vista de auth integrada
3. User autoriza permisos (app-remote-control)
4. onConnected() -> sesión activa
5. Suscripción a PlayerState activada
```

## Consideraciones Técnicas

### Diferencias con YouTube Music

| Aspecto | YouTube Music | Spotify App Remote |
|---------|---------------|-------------------|
| Control | Directo (Kotlin) | Indirecto (SDK) |
| Audio | Vía ExoPlayer | Vía app Spotify |
| Autenticación | OAuth propio | Auth SDK |
| Instalación | No requerida | Requerida |

### Límites del SDK

- No hay acceso al audio directo
- Control limitado al Player API
- Latencia en actualización de estado
- Sólo dispositivos con Spotify instalado

## Estado Actual

✅ **Conexión implementada**
✅ **Control de playback implementado**
✅ **Suscripción a PlayerState implementada**
✅ **Pantalla de debug implementada**
✅ **Memory leaks corregidos** (cancelación de suscripciones)
✅ **Debug check verificado** (BuildConfig.DEBUG && SHOW_SPOTIFY_DEBUG_SCREEN)
✅ **AAR descargado y documentado**
✅ **Gson agregado como dependencia**
⏳ Test de compilación pendiente (requiere JDK/Android SDK)
⏳ Test en dispositivo físico pendiente (requiere app Spotify instalada)

## Correcciones Realizadas

### 1. Dependencia Spotify App Remote (build.gradle.kts)

```kotlin
// ANTES (NO VERIFICADO):
implementation("com.spotify.android:spotify-app-remote:0.8.0")  // ❌ No existe en Maven Central

// DESPUÉS (VERIFICADO):
implementation(files("libs/spotify-app-remote-release-0.8.0.aar"))  // ✅ AAR oficial
implementation("com.spotify.android:auth:2.1.0")
implementation("com.google.code.gson:gson:2.10.1")  // ✅ Agregado, requerido por SDK
```

### 2. Cancelación de Suscripciones (SpotifyRemoteController.kt)

```kotlin
// AGREGADO:
private var _playerStateSubscription: Subscription? = null  // Línea 107

// En setupPlayerStateSubscription():
_playerStateSubscription = remote.playerApi.subscribeToPlayerState()
    .setEventCallback { /* ... */ }

// En disconnect():
fun disconnect() {
    _playerStateSubscription?.cancel()  // ✅ Cancelar suscripción
    _playerStateSubscription = null
    // ... resto del código
}
```

### 3. Verificación Debug Screen (SpotifyRemoteDebugScreen.kt)

```kotlin
// ANTES:
if (BuildConfig.SHOW_SPOTIFY_DEBUG_SCREEN) { /* ... */ }

// DESPUÉS:
if (BuildConfig.DEBUG && BuildConfig.SHOW_SPOTIFY_DEBUG_SCREEN) { /* ... */ }
```

### 4. Documentación de Credenciales

✅ Verificado que `local.properties` está en `.gitignore` - las credenciales no se subirán al repositorio.