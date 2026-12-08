# Unity Spark für Android Tablets

Inoffizielle Android-Wrapper-App für den **Unity Spark** Web-Editor (`spark.unity.com/editor/`), entwickelt für Android-Tablets wie das **Xiaomi Pad 7**.

Unity Spark blockiert standardmäßig mobile und Tablet-Browser. Diese App startet den Editor direkt im Vollbild-Querformat mit Desktop-Profil, sauberem Login-Handling und Tablet-Skalierung.

## Features

- **Desktop-Modus ohne Mobile-Block**: Sendet Desktop-Chrome User-Agent (passend zur installierten Android-System-WebView-Version), `UserAgentMetadata` (`Windows`, `mobile=false`) sowie Document-Start-Patches (`navigator.platform`, `navigator.userAgentData`, `matchMedia`).
- **Vollbild & Querformat**: Erzwingt Querformat (`sensorLandscape`), blendet Systemleisten aus (Immersive Mode) und hält das Display aktiv.
- **Flexible Tablet-Skalierung**: Standardmäßig `Nativ` (1:1 Unity Canvas/DPR), jederzeit umschaltbar (`1280px`, `1440px`, `1680px`, `Nativ`).
- **Unity-ID & OAuth-Login**: Volle Cookie-Persistenz und integriertes Popup-Fenster für Logins.
- **Datei-Upload & Exporte**: Unterstützt Datei-Auswahl sowie direkte Downloads (`http/https`, `blob:`, `data:`) in `Downloads/UnitySpark/`.
- **Kontrollmenü (`⚙`)**: Verschiebbarer Button am oberen Rand mit Live-WebGPU/WebGL2-Diagnose, Unity-Fehlerkonsole (inkl. Kopier-Button), `WASM32`/`WASM64`-Engine-Umschalter und Cache-Verwaltung.

---

## Download & Installation

1. Neueste `UnitySpark-*.apk` unter **[Releases](https://github.com/Pikaswelt/unity-spark-android/releases)** herunterladen.
2. APK auf dem Gerät installieren („Aus dieser Quelle installieren“ einmalig erlauben).
3. **Android System WebView** im Google Play Store auf die neueste Version aktualisieren (wichtig für WebGPU).

---

## Unterstützte Geräte

### Verifiziert (getestet)

| Gerät | System / Chip | Status |
| --- | --- | --- |
| **Xiaomi Pad 7** | Android 15 (HyperOS 2), Snapdragon 7+ Gen 3 (Adreno 732), 3200×2136 (3:2) | ✅ Getestet & läuft |

### Kompatible Geräte (gleiche Hardware-/WebGPU-Basis)

Die APK ist nicht an ein einzelnes Modell gebunden und läuft auf weiteren Android-Geräten, sofern die Mindestanforderungen erfüllt sind:

| Kategorie | Beispiele | Hinweis |
| --- | --- | --- |
| **Android-Tablets (Snapdragon / Mali)** | Xiaomi Pad 6 / 6S Pro / 7 Pro, Samsung Galaxy Tab S8 / S9 / S10 Serie, OnePlus Pad / Pad 2, Lenovo Legion Tab / Tab P12, Google Pixel Tablet | Beste Darstellung bei `1440px` oder `1680px` |
| **Android-Foldables** | Samsung Galaxy Z Fold 4 / 5 / 6, OnePlus Open, Google Pixel Fold / 9 Pro Fold, Xiaomi Mix Fold | Aufgeklappt im Querformat optimal nutzbar |
| **Android-Smartphones** | Moderne Android-12+-Smartphones mit Snapdragon (Adreno) oder neuerer Mali-GPU | Läuft im Querformat; im `⚙`-Menü auf `1280px` oder `Nativ` stellen |
| **Chromebooks (Android-Apps)** | Chromebooks mit Android 12+ Subsystem & WebGPU-Support | Alternativ direkt im Desktop-Chrome nutzbar |

### Mindestanforderungen (Android)

- **Android-Version**: Android 12 oder neuer empfohlen *(APK installiert ab Android 8 / API 26, aber WebGPU im Android System WebView benötigt Android 12+)*
- **Browser-Engine**: Aktuelles **Android System WebView** (Play Store)
- **GPU**: WebGPU-fähige GPU (Qualcomm Adreno, neuere ARM Mali oder Imagination)
- **Arbeitsspeicher**: Mindestens **6–8 GB RAM** empfohlen *(Unity Spark lädt eine ~335 MB große WASM-Engine; bei knapperem RAM im `⚙`-Menü auf **WASM32** umschalten)*

---

## Geplante Geräte & Plattformen

| Plattform / Gerät | Status | Details |
| --- | --- | --- |
| **iPadOS 26+ (iPad Air / Pro / Mini)** | 🗓️ Geplant | Technisch möglich seit Apple mit **iPadOS 26 / Safari 26** nativ **WebGPU über Metal** auch in `WKWebView` freigeschaltet hat. Geplant als eigene Swift-`WKWebView`-App mit Desktop-User-Agent & Document-Start-Script (Verteilung via TestFlight / Sideloading / AltStore). |
| **iOS 26+ (iPhone)** | 🗓️ Geplant | Gleiche `WKWebView` + Metal-WebGPU-Basis wie iPadOS 26+, zusätzlich angepasste Touch-Steuerung für kleinere Bildschirme. |
| **Android-Smartphones (Touch- & Hochformat-Optimierung)** | 🗓️ Geplant | Optionaler Touch-Rechtsklick-Modus, kompaktere Skalierung und verbessertes Zoom-/Pan-Handling auf kleinen Displays. |
| **Samsung DeX & Android Desktop-Modus / Externe Monitore** | 🗓️ Geplant | Freie Fenstergröße, verbesserte Maus-/Pointer-Lock- und Tastatur-Shortcut-Unterstützung. |
| **Android-Tablets mit 4 GB RAM** | 🗓️ Geplant | Automatischer Start im speicherschonenden `WASM32`-Modus. |

---

## Tipps bei Problemen

- **Editor lädt nicht / WebGPU-Fehler**: Oben auf `⚙` tippen und den Live-Status prüfen. Im Play Store **Android System WebView** aktualisieren und App neu starten.
- **Absturz beim Laden der Engine**: Im `⚙`-Menü unter **Engine-Modus** auf **WASM32 (RAM-sparend)** wechseln.
- **UI zu klein oder zu groß**: Im `⚙`-Menü unter **Desktop-Skalierung** zwischen `1280px`, `1440px`, `1680px` und `Nativ` wechseln.

---

## Selbst bauen

```bash
export SPARK_KEYSTORE_FILE=/pfad/zum/keystore.jks
export SPARK_KEYSTORE_PASS="..."
export SPARK_KEY_ALIAS="unityspark"
export SPARK_KEY_PASS="..."

./gradlew assembleRelease
# oder mit lokalem Gradle:
gradle assembleRelease
```

---

## Hinweis

Dies ist ein inoffizielles Community-Projekt und steht in keiner Verbindung zu Unity Technologies. **Unity** und **Unity Spark** sind Marken von Unity Technologies.
