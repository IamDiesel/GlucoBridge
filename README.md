# GlucoBridge

Schlanke **Android- & Wear-OS-App**, die den **eigenen** Glukosewert anzeigt und auf die Pixel Watch bringt.

> Forschungs- & Lernprojekt zu Interoperabilität und Kryptographie. **Kein Medizinprodukt.**
> Nutzung nur mit **eigenen** Daten. Weder dieses Repo noch der Forschungsbericht liefern eine
> Anleitung zur Nachbildung herstellerspezifischer Komponenten.

## Motivation

Der eigene Glukosewert ist heute über eine **offene REST-/Follower-API** abrufbar (von vielen Apps
und öffentlichen Repos genutzt) — die aber jederzeit eingeschränkt oder abgeschaltet werden kann.
Damit der Zugriff auf die **eigenen** Werte erhalten bleibt, nutzt GlucoBridge zusätzlich die
**verschlüsselte App-Schnittstelle (ALE)** als robusten Standardpfad.

Als reiner **Cloud-Follower** greift die App **weder den Sensor noch die Original-App** an — der
klinische LibreLinkUp-/LibreView-Fluss (z. B. für die behandelnde Ärztin/den Arzt) bleibt intakt.
Genau diese Lücke — Interoperabilität **ohne** Entkopplung von der offiziellen App — schließt das Projekt.

## Hinweise (bitte lesen)

- **Kein Medizinprodukt** — nicht für Diagnose, Therapie oder Dosierung. Maßgeblich sind das
  offizielle Messsystem und ärztlicher Rat. Das gilt auch für Trendpfeil, Vorschau, Extremlinie und Alarme.
- **Nur eigene Daten / eigenes Konto.** Alles bleibt **lokal** (Session Keystore-verschlüsselt,
  kein Upload; keine Passwörter/Token in Logs).
- **Keine herstellerspezifischen Artefakte im Repo** (git-ignoriert), **keine** Reproduktions-Anleitung.
- **Der öffentliche Stand berechnet keine Insulindosen.** Das Tagebuch dokumentiert Mahlzeiten und
  Insulin; eine Dosis-Rechnung ist hier nicht enthalten (nur eine leere Schnittstelle).
- **Marken** gehören ihren Inhabern; keine Verbindung/Billigung. Nutzung „wie besehen" (as-is), auf eigenes Risiko.

## Funktionen

- Login (verschlüsselt & persistent), aktueller Wert + Trendpfeil + Zonenfarbe + Alter.
- **Eigener Trendpfeil** aus den Live-Werten, Empfindlichkeit einstellbar (getrennt für Anstieg und Abfall).
- **Vorschau für 5, 10 und 15 Minuten** als Fächer, gelernt aus dem eigenen gespeicherten Verlauf,
  dazu eine **Extremlinie** bei fallendem Pfeil (siehe „Trend, Vorschau und Extremlinie").
- Interaktiver Verlaufsgraph (Cursor, Verschieben, Zoom, Grid, Zielband, mehrere Tage); im Hochformat
  zusätzlich ein eigener Vorschau-Ausschnitt mit beschrifteten Punkten.
- Persistenter Verlauf (Room) mit einstellbarer Aufbewahrung und Löschknopf.
- Einstellungen in Reitern: Allgemein (Zielbereich, Einheit, Datenquelle, optionale Systemfarben / Material You mit Dark-Mode-angepassten Zonenfarben), Trend, Abruf, Uhr, Alarm, Export.
- Abruf im Hintergrund (Dienst mit dauerhafter Benachrichtigung, Autostart), Wert in Statusleiste und
  auf dem Sperrbildschirm; optionale Akkuspar-Modi – getrennt für den Abruf vom Server und den Push zur Uhr.
- Alarme für Unter- und Überzucker, einzeln schaltbar für Handy und Uhr; dazu ein Alarm, wenn in
  riskanter Lage keine Werte mehr kommen.
- **Sensorstörungen:** vom Server nachträglich korrigierte Werte und kurze Einbrüche mit sofortiger
  Erholung werden bereinigt, mögliche Fehlalarme gekennzeichnet und nachträglich bearbeitbar; bei
  ausbleibenden Werten überbrückt die Vorschau (siehe „Sensorstörungen, Fehlalarme und Wertelücken").
- Pixel Watch: App mit Verlaufskurve (Cursor per Tippen oder Krone, auch auf die Vorschau mit dezentem haptischen Tick auf Vorhersagewerten, Zeitraum
  6/3/1 h, Start- und Endzeit), Tile (Kachel) mit Mini-Kurve, Complication (Zifferblatt) – via
  Wearable Data Layer; Tile & Complication öffnen beim Antippen die Watch-App.
- **Tagebuch** (eigener Bereich über die untere Leiste, getrennt vom Glukose-Teil): Mahlzeiten mit
  Positionen und Kohlenhydraten, Bolus und Basal eintragen;
  Start „Neu“ als der eine Einstieg zum Eintragen: vier Wege zur Mahlzeit (Foto, Gericht, Strichcode,
  Suchen), darunter Bolus, Basal, Bewegung und Notiz, dazu die Favoriten zur Tageszeit bzw. die zuletzt
  gegessenen Mahlzeiten; die entstehende Mahlzeit sammelt sich in einem Blatt, das sich zum Weitersuchen
  zuklappen lässt; „Heute“ zeigt einen Tag als Verlauf (Glukosekurve mit den Einträgen als Marken) oder
  als Liste; Lebensmittel und Gerichte tragen Marken (Morgens, Mittags,
  Abends, Snacks, Getränke) und werden unter „Lebensmittel“ verwaltet;
  Favoriten und eine eigene Datenbank aller verwendeten Lebensmittel; alles nachträglich bearbeitbar;
  eigene Einstellungen (Tageszeiten, Insuline). Daten bleiben lokal (Dateien im App-Speicher).
  - Lebensmittel per Strichcode (Kamera, über den Code-Scanner der Play-Dienste – ohne Kamera-Berechtigung)
    oder Suchtext bei [Open Food Facts](https://openfoodfacts.org) sowie optional über **USDA FoodData Central**
    (Grundnahrungsmittel Foundation / SR Legacy; verfügbare KH = Gesamt-KH minus Ballaststoffe; optionaler eigener
    API-Key lokal verschlüsselt gespeichert) nachschlagen. Online-Suchtreffer werden unbegrenzt lokal gecacht;
    bei Wiederverwendung eines online bezogenen Lebensmittels nach 3 Monaten prüft die App auf Aktualität
    (ohne Internetverbindung bleiben die gespeicherten Werte nutzbar). Abgefragt wird nur auf Tippen; gesendet
    wird nur der Strichcode bzw. der Suchtext. Neben Kohlenhydraten werden – soweit vorhanden oder selbst gepflegt –
    weitere Nährwerte (*davon Zucker*, *Ballaststoffe*, *Fett*, *Eiweiß*, *Energie*) gespeichert und angezeigt.
    Lebensmitteldaten: Open Food Facts (ODbL), von Freiwilligen gepflegt – Angaben mit der Packung vergleichen.
    Dazu ein Knopf „Bei Google nachsehen“: öffnet nur den Browser mit dem Suchtext, übernommen wird
    nichts.
  - Übernahme vorhandener Einträge aus einem Snaq-Bericht (.xlsx) oder einem LibreView-Export (.csv, nur
    die selbst eingetragenen Kohlenhydrate und Insulingaben): erst Vorschau, dann speichern; doppelte
    Einträge zwischen den Quellen werden zusammengeführt, Unklares wird gezeigt statt geraten.
  - Foto zur Mahlzeit (Kamera-App des Geräts, die App braucht keine Kamera-Berechtigung; auch mehrere Fotos je
    Mahlzeit möglich, gespeichert im privaten Speicher und in der Detailansicht sichtbar). Auf Geräten mit
    Gemini Nano erkennt die App die Lebensmittel auf dem Foto direkt auf dem Gerät (ML Kit GenAI Prompt API,
    Beta) – das Bild verlässt das Gerät nicht. Erkannt werden Namen, grobe Mengen und der Zustand
    (roh/gegart); jede Position bekommt ihren Wert selbsttätig aus der eigenen Datenbank oder den lokalen
    Referenztabellen und bleibt änderbar. Korrekturen bei der Zuordnung lernt die App lokal als persönliche
    Foto-Aliase. Findet sich dort nichts Sicheres, steht der Schätzwert des Modells in der Position – rot
    gekennzeichnet, mit eigenem Anteil in der Summe: Schätzungen sind zu prüfen. Abschaltbar beim Bauen:
    `glucobridge.photo=false` in `gradle.properties`.
  - Offline-Referenzdatenbanken für Unverpacktes und DACH-Produkte: der **Bundeslebensmittelschlüssel (BLS 4.0)**
    sowie die **Schweizer Nährwertdatenbank (BLV)**. Die App lädt den jeweiligen Datensatz auf Tippen – oder liest
    eine selbst geladene Datei ein – und legt Namen und Hauptnährwerte lokal ab (Duplikate zum BLS werden
    vereint); danach ohne Internet durchsuchbar, unabhängig von Schreibweise und Mehrzahl („Brokkoli“ findet
    „Broccoli“). Beide Datensätze liegen nicht im Repo und stecken nicht in der App. Quellen: Max
    Rubner-Institut (2025): Bundeslebensmittelschlüssel (BLS), Version 4.0. Karlsruhe.
    DOI: 10.25826/Data20251217-134202-0. Lizenz: CC BY 4.0; sowie Bundesamt für Lebensmittelsicherheit und
    Veterinärwesen (BLV): Schweizer Nährwertdatenbank.
  - **Roh ↔ Gekocht-Umrechnung & Zwischenwiegen:** pro Lebensmittel speicherbare Umrechnung zwischen rohem und
    gegartem Zustand – aus selbst gewogenen Roh-/Kochgewichten, Packungsangaben (Open Food Facts),
    Offline-Referenzregeln oder optionaler On-Device-KI-Schätzung. Im Zutaten-Dialog schaltet `Roh ↔ Gekocht`
    die KH- und Nährwertberechnung direkt um und merkt sich den bevorzugten Zustand je Lebensmittel; über
    `Nur Rohgewicht merken` lassen sich mehrere parallel kochende Zutaten zwischenspeichern und auf „Neu“
    in der Karte „Rohgewicht gemerkt“ per „Fertigwiegen“ direkt in den Zustand „Gekocht“ übernehmen. Gespeicherte
    Garfaktoren und Gewichte sind jederzeit unter „Lebensmittel“ bearbeit- oder löschbar.
  - Freie Notizen mit Zeit; Mahlzeiten und Insulin als Marken im Glukose-Diagramm (abschaltbar, auch am
    Cursor); Export von Tagebuch (CSV, Nightscout-Behandlungen als JSON) und Lebensmittel-Datenbank (CSV inkl.
    Garfaktoren und Nährwerten) sowie **Komplett-Backup aller Datenbanken als ZIP** (Lebensmittel inkl.
    Garfaktoren, Gerichte, Tagebuch, Foto-Zuordnungen, Referenztabellen & Online-Cache) inklusive
    deduplizierendem Wiederherstellungs-Import mit Vorschau.
  - Auswertung (reine Rückschau und Orientierungshilfe, keine Therapie- oder Dosierungsempfehlung):
    - **Überblick:** Time-in-Range (TIR), GMI, CV % und 24-h-AGP-Profil.
    - **Mahlzeiten:** Erfahrungskurven mit einstellbarer Mindestzahl ruhiger Fälle (Standard 3), Selbstprüfung,
      Liste unerklärter Anstiege sowie **Detailansicht je Mahlzeit** mit interaktivem 6-h-Verlaufsgraph (Cursor
      und Tooltips, Markierungen für weitere Mahlzeiten/Boli), Spritz-Ess-Abstand, Anstieg/Maximum/Nadir,
      Abbaudauer, Resorptions-/GI-Einschätzung, Nährwertaufschlüsselung und Fotos.
    - **Bolus:** isolierte Korrekturen, SEA-Vergleich, 3-h-Bilanz je Tageszeit und rechnerische
      Empfindlichkeits-Orientierung.
    - **Basal:** ruhige Nacht-/Schlafdrift im Vergleich zu Sport & Alkohol sowie Basaldosis-Vergleich.
    - **Bewegung / Sport:** Auswertung je Sportart (währenddessen & 6-h-Nachwirkung, mit und ohne aktiven Bolus).
    - **Ausnahmen:** Alkohol (inkl. Erkennung aus Lebensmitteln), Krankheit, Stress und Sensorwechsel im
      Vergleich zu ruhigen Tagen.
- Versuch: Die Uhr meldet Zustand (ruhig / Training / schläft), Puls und Schritte ans Handy; der Reiter
  „Uhr" schreibt mit, was wann ankommt. Daraus entstehen Bewegungs-Einträge im Tagebuch (Training, Schlaf,
  zügiges Gehen aus dem Schrittzähler), sichtbar in der Tagesliste und als Balken im Glukose-Diagramm.
  Vorschau und Alarme nutzen das noch nicht.
- Export der eigenen Werte: CSV, FHIR-JSON, Nightscout (Datei + Upload) und
  Health Connect (Google Health) — pro Ziel opt-in, Zeitraum frei wählbar.

## Trend, Vorschau und Extremlinie

Alles in diesem Abschnitt wird lokal auf dem Handy berechnet; die Uhr zeigt nur an.
**Es sind Orientierungshilfen, keine Grundlage für Therapie- oder Dosierungsentscheidungen.**

- **Trendpfeil:** Steigung über die Live-Werte der letzten 20 Minuten, neuere Werte zählen stärker.
  Nötig sind mindestens drei Werte über zehn Minuten; bei wenigen Werten ist der Pfeil blass, sonst
  fehlt er. Fünf Stufen; die Grenzen sind im Reiter „Trend" wählbar – einfach (vier Stufen plus
  „Abfälle früher anzeigen") oder erweitert (vier Grenzen einzeln). Alternativ lässt sich der Pfeil
  der Datenquelle anzeigen.
- **Vorschau (Fächer):** Zur aktuellen Lage (Tempo, Glukose-Niveau, Tempoänderung, Abweichung des
  letzten Werts, Tageszeit) sucht die App die ähnlichsten Situationen im eigenen Verlauf der letzten 90 Tage
  und liest ab, wo der Wert damals 5, 10 und 15 Minuten später stand. Die Mitte ist der Median, die
  Ränder umfassen 8 oder 9 von 10 Fällen. Solange zu wenig eigener Verlauf vorliegt (etwa eine
  Woche), gelten feste Startwerte. Es gibt kein physiologisches Modell und keine Eingaben zu
  Mahlzeiten, Insulin oder Bewegung.
- **Extremlinie:** erscheint bei fallendem Pfeil und zeigt den schnellsten üblichen Abfall –
  gelernt aus dem eigenen Verlauf (wählbare Seltenheit) oder als festes Tempo. Dazu „frühestens in
  … min unter" der Tief-Grenze. Hintergrund: Bei seltenen, echten schnellen Abfällen fällt der Wert
  meist unten aus dem Fächer; die Extremlinie ist dafür die vorsichtigere Abschätzung.
- **Selbstkontrolle:** Der Reiter „Trend" zeigt, wie oft der Wert zuletzt tatsächlich im Fächer lag.
- **Abruf:** Fällt der Pfeil und ist die Tief-Grenze im Extremfall in 20 Minuten erreichbar, kann
  die App jede Minute abrufen (Reiter „Abruf", abschaltbar).
- **Diagnose Sensor-Pfeil:** Der Reiter „Trend" zählt, welchen Pfeil die Datenquelle tatsächlich liefert.

## Sensorstörungen, Fehlalarme und Wertelücken

Ein Sensor liefert nicht nur Stoffwechsel: Druck auf den Sensor (z. B. im Liegen) lässt den Wert kurz
einbrechen, und in schnellen Phasen meldet er manchmal minutenlang gar nichts. Grundsatz der App:
**Alarme werden nie automatisch unterdrückt, der aktuelle Wert ist immer der gemessene.** Bereinigt
wird nur, was zurückliegt – und jede Kennzeichnung ist ein Hinweis, kein Befund.

- **Korrektur durch den Server:** Liefert der Server für eine Zeit später einen Verlauf, der dem
  damaligen Live-Wert um mindestens 15 mg/dL widerspricht, gilt der Verlaufswert – für Diagramm,
  Vorschau-Ausschnitt, Kennzahlen, Pfeil, Vorschau und das Lernen. Die ersetzten Messwerte bleiben im
  Vorschau-Ausschnitt als hohle Punkte sichtbar.
- **Einbruch mit sofortiger Erholung:** Fällt der Wert binnen Minuten um mindestens 20 mg/dL und ist
  binnen 20 Minuten wieder am Vorniveau, lassen Pfeil und Vorschau den Einbruch aus – schon bevor
  der Server korrigiert. Greift erst nach der Erholung, nie während des Abfalls.
- **Kennzeichnung:** Ein sehr schneller Abfall wird in Anzeige und Alarmtext als „kann echt sein
  oder Druck auf dem Sensor – im Zweifel blutig messen" markiert. Alarmiert wird trotzdem.
- **Rückfrage und Nachbearbeitung:** Nach einem Tief, das vermutlich ein Fehlalarm war, fragt die
  Hauptansicht mit Vorschau (gemessen gegen korrigiert) nach: *Fehlalarm* oder *war echt*. „War
  echt" stellt die Messwerte wieder her. Unter „Tief-Ereignisse bearbeiten" lassen sich alle Tiefs
  der letzten 14 Tage nachträglich einordnen – auch solche, die der Server nicht korrigiert hat.
- **Keine neuen Werte:** Stellt ein Abruf fest, dass seit mindestens 3 Minuten nichts Neues kam,
  zeigt die App den letzten Wert mit Alter, den Grund (Sensor meldet nichts / keine Verbindung) und
  bis 15 Minuten eine Schätzung aus der Vorschau samt Extremfall. War die Lage riskant (fallend mit
  der Tief-Grenze in Reichweite oder schon im Tief), ruft sie jede Minute ab und alarmiert nach
  5 Minuten auf Handy und Uhr („Keine Werte seit … min – bitte blutig messen"; abschaltbar,
  längstens eine Stunde). Nach der Lücke wird der Verlauf sofort nachgeladen.
- **Export:** enthält immer die gemessenen Werte, nicht die bereinigten.

Schalter dazu im Reiter „Alarm". Die Bereinigung lässt sich abschalten.

Die Logik liegt IP-frei in `:domain` (`Trend.kt`, `Sensor.kt`) und ist mit Unit-Tests abgedeckt:

```bash
./gradlew :domain:test
```

## Datenquellen

- **REST (offen/community):** funktioniert heute, potenziell abschaltbar.
- **ALE (verschlüsselt):** robuster Standardpfad; Implementierung in der **git-ignorierten** Zone
  `:data:source-ale` (nicht im Repo). Der Build ist **absent-safe** → ohne die Zone läuft die App
  über REST. Die Quelle ist in den Einstellungen wählbar.

## Export & Interoperabilität

Optionaler Export der eigenen Werte an weitere Ziele — je Ziel in einem eigenen
Einstellungen-Tab an-/abschaltbar, opt-in und lokal ausgelöst.

- **Health Connect (Google Health):** schreibt `BloodGlucoseRecord` automatisch im Poll-Takt
  (`specimenSource = interstitial fluid`, lokaler `zoneOffset` für sauberes Tages-Bucketing).
  Andere Health-Connect-Apps können die Werte danach lesen. Ersetzt den offiziellen
  LibreLinkUp-/LibreView-Fluss nicht.
- **Nightscout:** Datei-Export und Upload (automatisch + „Zeitraum jetzt hochladen").
- **CSV:** Datei-Export für Tabellen/Auswertung.
- **FHIR-JSON:** Datei-Export im FHIR-Format für Interop mit Gesundheits-Ökosystemen.

Alle Exporte betreffen ausschließlich die eigenen Daten und bleiben unter eigener Kontrolle.

## ALE-Zone: lokal bereitzustellende Dateien

Für den ALE-Betrieb müssen folgende herstellerspezifische Artefakte lokal in der git-ignorierten
Zone liegen (bewusst **nicht** Teil des Repos):

| Datei | Beschreibung | Ablageort in der App |
|---|---|---|
| `libb11bb8.so` | native White-Box-Krypto-Bibliothek (arm64-v8a) | `data/source-ale/src/main/jniLibs/arm64-v8a/` |
| `libc++_shared.so` | Laufzeit-Abhängigkeit von `libb11bb8.so` | `data/source-ale/src/main/jniLibs/arm64-v8a/` |
| `cdfe1.bin` | statischer, exportierter Blob (Quellmaterial „data1") | `data/source-ale/src/main/assets/ale/` |
| `cdfe2.bin` | statischer, exportierter Blob (Quellmaterial „data2") | `data/source-ale/src/main/assets/ale/` |
| `glucoale.c` | JNI-Glue zur White-Box (build-spezifische **Offsets**, Key-Ladder, kp-Parser). Als Vorlage liegt `docs/ale/glucoale_dummy.c` im Repo – **nach `glucoale.c` umbenennen/kopieren** und die selbst ermittelten Werte eintragen. | `data/source-ale/src/main/cpp/` |

Alle genannten Artefakte sind an eine App-/Bibliotheksversion gebunden und müssen nach einem
brechenden Update für die **eigene** Installation erneut ermittelt und eingetragen werden.
*Es wird bewusst keine Anleitung zur Beschaffung/Erzeugung dieser Artefakte bereitgestellt –
weder hier noch im Forschungsbericht.*

### Vorlage `docs/ale/glucoale_dummy.c`

Im Repo liegt nur eine **strukturerhaltende Dummy-Fassung** der JNI-Glue. Sie zeigt den Aufbau
der ALE-Anbindung, enthält aber **keinerlei reale Werte oder Algorithmen** und liefert nur
Fehlschläge (die App fällt dann auf REST zurück). Für den eigenen ALE-Betrieb die Datei nach
`data/source-ale/src/main/cpp/glucoale.c` kopieren/umbenennen und die mit `[DUMMY]` bzw.
`[DUMMY-STUB]` markierten Stellen selbst füllen. Als **Dummy** hinterlegt sind:

- **VMA-Offsets** (`OFF_*`) – Platzhalter `0x000000`
- **Erfolgs-Returncode** (`SKB_OK`) – Platzhalter
- **Key-Ladder-Parameter** (`U1_K*`, `U2_K*`) – Platzhalter `0`
- **Name des exportierten White-Box-Symbols** – Platzhalter-String
- **ABI-Signaturen der White-Box-Funktionen** – auf generische Zeiger neutralisiert
- **kp-Bündel-Parser** (Formatlogik) – als Stub entfernt
- **Provisioning-Ablauf** (Key-Ladder-Sequenz) – als Stub entfernt

Die native Bibliothek (`*.so`) und die statischen Blobs (`cdfe1/cdfe2`) sind ohnehin nicht Teil
des Repos (siehe Tabelle oben).

## IP-Trennung

Die stabile SPI (`:core:glucose-api`) ist IP-frei. Schutz: `.gitignore` deckt die IP-Zone ab; ein
Pre-Commit-Guard bricht bei verbotenen Pfaden/Inhalten ab. Aktivierung:

```bash
git config core.hooksPath .githooks
```

## Architektur

Multi-Modul, Clean Architecture / MVVM, manuelle Constructor-DI, Coroutines/Flow.

```
:app              App (UI/Compose, DI, Room, verschl. Session, Wear-Push, Service, Export/Health-Connect)
:wear             Wear-OS-App (Compose, Tile, Complication, Data-Layer-Empfang)
:core:model       Domänenmodelle
:core:glucose-api SPI: GlucoseSource (stabile, IP-freie Grenze)
:domain           Ports (Repository/Session/History/Settings), Zustandsmodell, Abruf-/Push-/Alarm-Regeln,
                  Trendpfeil + Vorschau, Sensorstörungen + Wertelücken, Tagebuch-Modelle + Speicherformat,
                  Übernahme (Snaq, LibreView), erweiterte Auswertung (AGP, Bolus, Basal, Bewegung, Ausnahmen),
                  Roh-↔-Gekocht-Umrechnung, Diagramm-Marken, Tagebuch-/Lebensmittel-Export
                  (reines Kotlin, getestet)
:data:source-rest offene REST-Quelle
:data:repository  Quellenauswahl + Repository-Implementierung, Tagebuch-Bestand (Dateien), xlsx-Leser,
                  Referenzdatenbanken (BLS/Schweizer DB), Foto-Aliase, Backup-Merge
:data:source-ale  (git-ignoriert) — NICHT im Repo
```

## Build & Ausführung

- **Android Studio** (aktuell), JDK 11, Android SDK (compileSdk 37), minSdk 26 (App) / 30 (Wear).
- Ohne die git-ignorierte ALE-Zone baut die App ohne NDK über REST.
- **Handy:** Run-Konfiguration `app`. **Uhr:** Run-Konfiguration `wear` (gekoppelte/WLAN-Debug-Uhr).

## Forschungsbericht

Öffentlich, in einem **separaten Repository** geführt — bewusste Trennung von Code und Bericht;
ebenfalls ohne Anleitungscharakter.

> 🔗 **Forschungsbericht:** [GitHub](https://github.com/IamDiesel/librelinkup-ale-writeup.git)

## Lizenz / rechtlicher Rahmen

Persönliches Forschungs- & Lernprojekt. Keine Weitergabe herstellerspezifischer Artefakte. Nutzung
im Rahmen der geltenden Rechtslage und der jeweiligen Nutzungsbedingungen.
