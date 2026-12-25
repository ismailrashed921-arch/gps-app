# Fake GPS

Clean, professional mock-location app (Flutter, rebuilt from scratch).

- Map (OpenStreetMap, no API key), tap to pick a place
- Saved places, location backup export/import (Settings)
- Floating button (in-app menu + overlay bubble)
- Mock engine: GPS + Network + Passive test providers and
  Google Fused mock mode, foreground service

## Setup on phone
1. Enable Developer options.
2. Developer options -> Select mock location app -> Fake GPS.
3. Open the app, pick a place, tap Start.

## Build
Codemagic workflow `fake-gps-flutter` builds the arm64 APK.
