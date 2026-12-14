# SmartGauge MotorSpeed BY SorSorTee — Android Starter v0.3

## Implemented
- Dark blue racing-style Android UI.
- Honda Garage with a multi-model Honda selector and year / ECU part-number fields.
- BLE scan for nearby devices advertising a name containing `SmartGauge`, GATT connection and service discovery.
- Phone GPS speed display.
- Local `.bin` file selection with file extension check, byte size and SHA-256 digest display.
- ECU Flash remains deliberately disabled. File inspection does not mean the file is compatible with a vehicle.

## Compatibility
The application architecture can store separate Honda vehicle profiles. Actual ECU read/write support must be qualified per exact model year, ECU part number, connector/pinout, electrical interface, protocol, memory layout and checksum. A universal Honda BIN or universal flash sequence must not be assumed.

## Build
Open this folder in Android Studio, use JDK 17 and Android SDK 35, then build the `app` module. This ZIP contains Android source code, not a compiled APK.

## Not yet implemented
- Exact BLE UUIDs and ESP32 command framing (not supplied/verified).
- Live ECU PID decoding (requires verified protocol and scaling).
- ECU read/backup/write/verification/recovery.
- GPS drag timing and route recording.

## Safety
Do not enable ECU writing until the exact ECU protocol is documented and bench-tested. Validate backup/read-back, file size, checksum, stable power, abort/recovery, and vehicle-specific compatibility before flashing. Never flash a moving vehicle.
