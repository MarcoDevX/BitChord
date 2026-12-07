# Requisitos del Entorno Android para compilación

## Requisitos del Sistema

### JDK (Java Development Kit)

**Versión requerida:** JDK 17 (especificado en `build.gradle.kts`)

**Distribución recomendada:**
- OpenJDK 17 (distribución Eclipse Temurin)
- O OpenJDK 17 de Oracle

**Instalación manual:**

```bash
# Descargar Eclipse Temurin JDK 17
wget https://github.com/adoptium/temurin17-binaries/releases/download/jdk-17.0.11%2B9/OpenJDK17U-jdk_x64_linux_hotspot_17.0.11_9.tar.gz

# Extraer
tar -xzf OpenJDK17U-jdk_x64_linux_hotspot_17.0.11_9.tar.gz

# Mover a /opt (requiere sudo)
sudo mv jdk-17.0.11+9 /opt/

# Configurar JAVA_HOME
echo 'export JAVA_HOME=/opt/jdk-17.0.11+9' >> ~/.bashrc
echo 'export PATH=$JAVA_HOME/bin:$PATH' >> ~/.bashrc
```

**Verificar instalación:**
```bash
java -version
# Debería mostrar: openjdk version "17.0.11" 2023-04-18
```

## Android SDK

### SDK Manager

**Versión mínima requerida:** API 26 (Android 8.0)
**Versión objetivo:** API 36 (Android 14)
**Versión de compilación:** API 37

**Instalación manual:**

```bash
# Descargar commandlinetools
wget https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip

# Crear directorio SDK
mkdir -p ~/Android/Sdk/cmdline-tools

# Extraer
unzip commandlinetools-linux-11076708_latest.zip -d ~/Android/Sdk/cmdline-tools/latest

# Añadir al PATH
echo 'export ANDROID_HOME=~/Android/Sdk' >> ~/.bashrc
echo 'export ANDROID_SDK_ROOT=~/Android/Sdk' >> ~/.bashrc
echo 'export PATH=$ANDROID_HOME/tools:$ANDROID_HOME/platform-tools:$PATH' >> ~/.bashrc
```

**Instalar paquetes necesarios:**

```bash
sdkmanager --install "platform-tools"
sdkmanager --install "platforms;android-37"
sdkmanager --install "build-tools;37.0.0"
sdkmanager --install "ndk;26.3.11579264"
sdkmanager --install "platforms;android-36"

# Aceptar licencias
sdkmanager --licenses
```

### NDK

**Versión requerida:** 26.1.11579264 (especificada en `CMakeLists.txt`)

```bash
sdkmanager --install "ndk;26.1.11579264"
```

## Gradle

**Versión requerida:** 8.5+ (compatible con Gradle Plugin 8.x)

El wrapper de Gradle (`./gradlew`) ya está configurado en el proyecto. No necesita instalación adicional.

## Herramientas Necesarias

### Build Tools

```bash
sdkmanager --install "build-tools;37.0.0"
```

### CMake

Ya está configurado en `build.gradle.kts`:
```kotlin
externalNativeBuild {
    cmake {
        path = file("src/main/cpp/CMakeLists.txt")
        version = "3.22.1"
    }
}
```

## Pasos de Verificación

### 1. Verificar JDK
```bash
java -version
javac -version
```

### 2. Verificar Android SDK
```bash
adb version
sdkmanager --list_installed
```

### 3. Verificar NDK
```bash
$ANDROID_HOME/ndk/26.1.11579264/ndk-build --version
```

## Compilación del Proyecto

### Desde la línea de comandos

```bash
# Construir debug
./gradlew assembleDevDebug

# Instalar en dispositivo conectado
./gradlew installDevDebug

# Verificar instalación
./gradlew verifyDevInstall
```

### Desde Android Studio

1. Abrir proyecto en Android Studio Hedgehog (2023.1.1) o superior
2. Importar proyecto existente
3. Esperar sincronización de Gradle
4. Seleccionar dispositivo emulador o físico
5. Click en Run

## Configuración Específica para Spotify PoC

### Credenciales (opcionales)

Para probar la integración de Spotify, necesitas:

1. **local.properties** (no versionado):
```properties
SPOTIFY_CLIENT_ID=tu_client_id_registrado
SPOTIFY_REDIRECT_URI=http://com.music.bitchord/callback
```

2. O variables de entorno:
```bash
export SPOTIFY_CLIENT_ID=tu_client_id_registrado
```

### Nota sobre la App Spotify

El SDK requiere que la **app oficial de Spotify** esté instalada en el dispositivo de pruebas.

**Descarga:**
- Google Play Store: Spotify Music
- O desde: https://spotify.com/download

## Solución de Problemas Comunes

### Error: "Could not find java.util.concurrent.FeedbackExecutor"

**Causa:** JDK incorrecto o no configurado

**Solución:** Asegurar que `JAVA_HOME` apunte a JDK 17

### Error: "NDK not configured"

**Causa:** NDK no instalado

**Solución:** Instalar NDK 26.1.11579264 vía SDK Manager

### Error: "compileSdkVersion not found"

**Causa:** Android SDK Platform 37 no instalado

**Solución:** `sdkmanager --install "platforms;android-37"`

### Error de Spotify App Remote

**Causa:** App Spotify no instalada o CLIENT_ID incorrecto

**Solución:**
1. Instalar app Spotify oficial
2. Verificar CLIENT_ID en Spotify Dashboard
3. Asegurar redirect URI coincide exactamente

## Estructura del Proyecto

```
BitChord/
├── app/
│   ├── build.gradle.kts          # Dependencias y configuración
│   └── src/
│       └── main/
│           ├── java/
│           │   └── com/music/bitchord/
│           │       ├── auth/spotify/
│           │       │   └── SpotifyRemoteController.kt
│           │       └── ui/screens/debug/
│           │           └── SpotifyRemoteDebugScreen.kt
│           └── cpp/
│               └── CMakeLists.txt   # NDK
└── README.md
```