# Hilux HMI

Launcher Android personalizado para el radio de una Toyota Hilux SRV 2016 (pantalla genérica RK3326),
más una app de celular que le envía la inclinación.

**Stack:** Kotlin + Jetpack Compose · Filament (3D) · Blender (modelo glTF) · GitHub Releases (actualizaciones).

## Módulos
| Módulo | Qué es |
|---|---|
| `app/` | **Hilux HMI**: launcher del radio. Tablero, Hilux 3D, GPS, cajón de apps, diagnóstico. |
| `phone/` | **Hilux Link**: app del celular. Envía cabeceo y balanceo al radio por el hotspot (TCP 5005). |
| `updater/` | Actualización desde GitHub Releases, compartida por ambas apps. |
| `tools/blender/` | Script que genera el modelo `hilux.glb` y render de vista previa. |
| `tools/release.ps1` | Publica una versión nueva (compila, etiqueta, crea el Release con los dos APK). |
| `tools/serve-apk.ps1` | Sirve un APK por WiFi para instalarlo desde el navegador. |

## Radio verificado (por ADB)
Android 11 · 2 GB RAM · 32 GB · Mali-G31 (GLES 3.2) · 1280×800 @160 dpi · firmware iMotor.
Tiene GPS propio y no tiene IMU ni caja CAN: velocidad/rumbo/altitud salen del GPS, la inclinación del
celular y RPM/combustible/temperatura están simulados (etiqueta **SIM**) hasta conectar OBD-II.

## Datos y su origen
| Dato | Fuente |
|---|---|
| Velocidad, rumbo, altitud | GPS del radio |
| Cabeceo, balanceo | Hilux Link (celular en soporte, calibrado en plano) |
| RPM, combustible, temperatura | Simulado → OBD-II (ELM327 o ESP32 + CAN) pendiente |

## Compilar
Requiere JDK 17-21 para Gradle (`org.gradle.java.home` en `~/.gradle/gradle.properties`).
```
gradlew.bat :app:assembleDebug :phone:assembleDebug
```

## Publicar una actualización
```
powershell -ExecutionPolicy Bypass -File tools\release.ps1 -Version 0.3.0 -Notes "Qué cambió"
```
El radio la detecta solo (aviso "Actualizar" arriba a la derecha) y el celular al abrir Hilux Link.
Las apps se firman con `keystore/hilux.jks`, que **no está en el repositorio**: sin esa llave no se
pueden publicar actualizaciones que se instalen encima.
