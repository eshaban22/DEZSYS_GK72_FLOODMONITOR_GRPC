# FloodMonitor — Hochwasser-Frühwarnsystem (DEZSYS_GK72 gRPC)

Erweiterung der REST-Lösung aus GK7.1 um eine **gRPC-Schnittstelle** (Java-Server, Python-Client).
Simulation, Repository und Warnstufen-Berechnung werden wiederverwendet, REST läuft parallel weiter.

> Kurs: MidEng GK7.2 — gRPC Framework
> Stack: Java 17, Spring Boot 3.3, Maven, gRPC 1.70, Protocol Buffers 3, Python 3.10

## Dokumentation

| Inhalt | Datei |
|---|---|
| Architektur, Datenmodell, Mapping/Enums, Simulations- und Warnregeln, Fehler, Deadlines/Abbruch/Aufräumen, langsame Clients | [docs/GRPC_ARCHITEKTUR.md](docs/GRPC_ARCHITEKTUR.md) |
| Cheatsheet: Antworten auf die 13 Fragen mit Quellen | [docs/GRPC_CHEATSHEET.md](docs/GRPC_CHEATSHEET.md) |
| Vergleich mit der REST-Lösung | [docs/REST_VS_GRPC.md](docs/REST_VS_GRPC.md) |
| Abwärtskompatible Vertragsänderung (v1.0 → v1.1) | [docs/vertrag/VERTRAGSAENDERUNG.md](docs/vertrag/VERTRAGSAENDERUNG.md) |
| Konsolen-Mitschnitt des Python-Clients | [docs/GRPC_KONSOLE.txt](docs/GRPC_KONSOLE.txt) |
| Implementierungs-Log und Reflexion | [docs/GRPC_LOG.md](docs/GRPC_LOG.md) |
| AI-Prompts | [docs/GRPC_AI_PROMPTS.md](docs/GRPC_AI_PROMPTS.md) |

## Voraussetzungen

> Hinweis für Demos: Der Pegel steigt in der Simulation nur (bekannte Grenze aus GK7.1). Nach längerer Laufzeit sind alle aktiven Stationen `CRITICAL`. Für eine Vorführung den Server frisch starten.

- JDK 17 (`JAVA_HOME` gesetzt). Maven muss nicht installiert sein, der Wrapper `mvnw` lädt es.
- Python 3.10 oder neuer.
- Kein manuelles `protoc`: Maven erzeugt den Java-Code beim Build, der Python-Client erzeugt seine Stubs beim ersten Start selbst.

## Server starten

```bash
.\mvnw.cmd clean verify        # Windows/PowerShell; erzeugt Code aus der .proto, 41 Tests
.\mvnw.cmd spring-boot:run     # gRPC auf 9090, REST + Webclient auf 8080
# Linux/macOS/Git Bash: ./mvnw clean verify und ./mvnw spring-boot:run
```

Konfiguration in `src/main/resources/application.properties` (keine Zugangsdaten nötig):

```properties
grpc.port=9090                      # gRPC-Port
simulation.interval=10000           # neue Messung alle 10 s
warning.max-age-seconds=900         # aelter = veraltet -> Warnstufe UNKNOWN
subscription.queue-capacity=100     # Puffer je Abo, voll -> RESOURCE_EXHAUSTED
```

Jeder Wert lässt sich beim Start überschreiben, z. B. `.\mvnw.cmd spring-boot:run -Dspring-boot.run.arguments="--grpc.port=9191 --simulation.interval=3000"`.

## Client starten (separat, zweites Terminal)

```bash
py -3.10 -m venv .venv                                   # einmalig
.venv/Scripts/python -m pip install -r client/requirements.txt   # einmalig
.venv/Scripts/python client/floodmonitor_client.py --help
```

Server-Adresse: `--host`/`--port` oder die Umgebungsvariablen `FLOODMONITOR_HOST`/`FLOODMONITOR_PORT` (Standard `localhost:9090`). Unary-Deadline: `--timeout` (Standard 5 s).

| Befehl | RPC |
|---|---|
| `stations [--river Donau] [--active true\|false] [--level critical]` | `ListStations` |
| `station ST-001` | `GetStation` |
| `latest ST-001` | `GetLatestMeasurement` |
| `history ST-002 [--from 2026-12-01T10:00] [--to ...] [--limit 5] [--level warning]` | `ListMeasurements` |
| `alerts [--river Donau] [--level critical]` | `ListAlerts` |
| `subscribe ST-001 [--level critical] [--seconds 30]` | `SubscribeMeasurements` (Strg+C beendet nur das Abo) |

### Beispiele (Auszug aus [docs/GRPC_KONSOLE.txt](docs/GRPC_KONSOLE.txt))

```
> python client/floodmonitor_client.py stations --active false
ST-003  Station Innsbruck Inn  (Fluss: Inn, inaktiv)
    Ort: 47.2692, 11.4041   Pegel normal/Warnung/kritisch: 150/280/420 cm

> python client/floodmonitor_client.py station ST-999
Fehler NOT_FOUND: Station ST-999 wurde nicht gefunden

> python client/floodmonitor_client.py history ST-001 --limit 0
Fehler INVALID_ARGUMENT: Ungueltiges limit: erlaubt ist 1 bis 1000

> python client/floodmonitor_client.py subscribe ST-001 --seconds 25
Abo fuer ST-001 gestartet, warte auf neue Messungen (Strg+C beendet) ...
Station  Zeit                 Pegel cm Abfluss m3/s Regen mm/h Akku %  Status      Warnstufe
ST-001   01.12.2026 16:11:25     358.4        826.1       22.8     80  ONLINE      WARNING
ST-001   01.12.2026 16:11:35     377.5        872.6       23.9     80  ONLINE      WARNING
ST-001   01.12.2026 16:11:45     376.6        869.6        0.0     79  ONLINE      WARNING
Abo beendet: Zeit von 25.0 s abgelaufen.
```

### Inspektion mit grpcurl (optional)

Der Server hat keine Reflection; `grpcurl` liest den Vertrag direkt aus der `.proto`:

```bash
grpcurl -plaintext -import-path src/main/proto -proto flood_monitor.proto list
grpcurl -plaintext -import-path src/main/proto -proto flood_monitor.proto \
  -d '{"station_id":"ST-001"}' localhost:9090 floodmonitor.v1.FloodMonitorService/GetStation
grpcurl -plaintext -import-path src/main/proto -proto flood_monitor.proto \
  -d '{"station_id":"ST-002","limit":3}' localhost:9090 floodmonitor.v1.FloodMonitorService/ListMeasurements
```

## In IntelliJ

1. **File → Open** → Ordner `floodmonitor-grpc` (die `pom.xml` darin) → als Maven-Projekt öffnen. Unter **File → Project Structure → SDK** das **JDK 17** wählen (nicht 24/25).
2. Rechts **Maven** → `Lifecycle` → Doppelklick auf **`compile`**. Danach kennt IntelliJ die generierten Klassen (`target/generated-sources/protobuf` wird automatisch als Quellordner eingebunden; sonst Maven-Fenster → **Reload All Maven Projects**).
3. Server: `FloodmonitorApplication` öffnen → grüner Pfeil → **Run**. Im Log: `gRPC-Server laeuft auf Port 9090`.
4. Tests: Rechtsklick auf `src/test/java` → **Run 'All Tests'** (41 Tests).
5. Client im IntelliJ-Terminal (**View → Tool Windows → Terminal**):
   ```powershell
   .venv\Scripts\python client\floodmonitor_client.py stations
   .venv\Scripts\python client\floodmonitor_client.py subscribe ST-001
   ```
   Das Abo mit **Strg+C** beenden, der Server läuft weiter.

## Tests

`src/test/java/tgm/ac/at/floodmonitor/grpc/FloodMonitorGrpcTest.java`: 24 Integrationstests über die generierten Stubs gegen einen In-Process-Server (echter Service, Interceptor, Mapper, Repository), mit steuerbarer Uhr und ohne automatischen Simulator. Sie decken alle Pflichtfälle ab: Stationen abrufen, `NOT_FOUND`, letzte Messung, Zeitraum, `from > to`, `is_active` weggelassen vs. `false`, Warnstufen-Grenzen, veraltete Messungen, Standard-`limit` und ungültige Werte, leere Liste, Abo mit mehreren Messungen, Filter im Abo, Abbruch mit Aufräumen, `DEADLINE_EXCEEDED` (absichtlich verzögerter Unary-Aufruf und Abo mit Deadline), langsamer Client (`RESOURCE_EXHAUSTED`), Mapping von Zeitstempeln und Enums. Dazu die 17 REST-Tests aus GK7.1.

---

# Teil GK7.1: REST

## Schnellstart

```bash
# Voraussetzung: Java 17 (JAVA_HOME setzen, falls noetig)
./mvnw spring-boot:run
```

Danach:

| Was | URL |
|---|---|
| **Webclient** | http://localhost:8080/index.html |
| **Swagger UI (OpenAPI)** | http://localhost:8080/swagger-ui.html |
| OpenAPI JSON | http://localhost:8080/v3/api-docs |
| REST-Basis | http://localhost:8080/api/v1 |

Konfiguration (`src/main/resources/application.properties`):

```properties
simulation.interval=10000   # Simulationsintervall in ms
simulation.enabled=true     # false -> keine Simulation (z. B. fuer Tests)
```

## Architektur (Punkt 8)

```
src/main/java/tgm/ac/at/floodmonitor/
├── model/                  # Datenklassen und Enums
│   ├── Station.java          (id, name, river, location, water levels, isActive)
│   ├── Location.java         (latitude, longitude)
│   ├── Measurement.java      (Messwert mit java.time.Instant)
│   ├── StationStatistics.java(Statistik-Auswertung)
│   ├── WarningLevel.java     (NORMAL, WARNING, CRITICAL, UNKNOWN)
│   └── StationStatus.java    (ONLINE, MAINTENANCE, OFFLINE)
├── repository/
│   └── DataRepository.java   # In-Memory-Daten: 3 Stationen + Seed-Messungen
├── service/
│   ├── FloodMonitorService.java # Geschaeftslogik: Filter, Validierung, Statistik, Warnstufen
│   └── SimulationsService.java  # Simulation der Messwerte (Punkt 2)
├── controller/
│   └── StationController.java   # Nur HTTP-Anbindung, keine Geschaeftslogik
├── exception/
│   ├── GlobalExceptionHandler.java (@RestControllerAdvice)
│   ├── ApiError.java             # Einheitliches Fehlerformat
│   ├── StationNotFoundException.java
│   └── InvalidRequestException.java
└── FloodmonitorApplication.java
static/                     # Webclient (Punkt 7): index.html, css/style.css, js/app.js
```

## REST-Endpunkte (Punkt 4)

| Methode | Endpunkt | Beschreibung |
|---|---|---|
| GET | `/api/v1/stations` | Alle Stationen (Filter: `river`, `isActive`, `warningLevel`) |
| GET | `/api/v1/stations/{stationId}` | Einzelne Station |
| GET | `/api/v1/stations/{stationId}/measurements/latest` | Aktueller Messwert |
| GET | `/api/v1/stations/{stationId}/measurements` | Historie (Filter: `from`, `to`, `limit`, `warningLevel`) |
| GET | `/api/v1/stations/{stationId}/statistics` | Statistik (min/max/avg, Summen, Anzahl) |
| GET | `/api/v1/alerts` | Aktuelle Warnungen (Filter: `warningLevel`, `river`) |

## Content Negotiation (Punkt 5)

Der Client waehlt das Format ueber den `Accept`-Header. Ohne Header wird JSON geliefert,
bei nicht unterstuetzten Formaten antwortet die API mit **406 Not Acceptable**.

```bash
# JSON (Standard)
curl http://localhost:8080/api/v1/stations/ST-001/measurements/latest

# XML
curl -H "Accept: application/xml" http://localhost:8080/api/v1/stations/ST-001/measurements/latest

# 406
curl -H "Accept: application/pdf" -i http://localhost:8080/api/v1/stations
```

JSON-Beispiel:

```json
{
  "stationId": "ST-001",
  "timestamp": "2026-05-01T10:15:00Z",
  "waterLevel": 318.4,
  "flowRate": 742.6,
  "rainfall": 12.7,
  "temperature": 14.3,
  "batteryLevel": 87,
  "status": "ONLINE",
  "warningLevel": "WARNING"
}
```

XML-Beispiel:

```xml
<?xml version="1.0" encoding="UTF-8"?>
<measurement>
  <stationId>ST-001</stationId>
  <timestamp>2026-05-01T10:15:00Z</timestamp>
  <waterLevel>318.4</waterLevel>
  <flowRate>742.6</flowRate>
  <rainfall>12.7</rainfall>
  <temperature>14.3</temperature>
  <batteryLevel>87</batteryLevel>
  <status>ONLINE</status>
  <warningLevel>WARNING</warningLevel>
</measurement>
```

## Fehlerbehandlung (Punkt 6)

Zentrale Behandlung ueber `@RestControllerAdvice`. Alle Fehler haben dasselbe Format
(JSON oder XML, je nach Accept-Header) und enthalten **keine Stacktraces**:

```json
{
  "timestamp": "2026-05-01T10:20:00Z",
  "status": 404,
  "error": "Not Found",
  "message": "Station ST-999 wurde nicht gefunden",
  "path": "/api/v1/stations/ST-999"
}
```

| Fall | Status |
|---|---|
| Erfolgreiche Anfrage | 200 OK |
| Station bekannt, aber keine Messung | 204 No Content |
| Ungueltiger Zeitraum / limit / Parameter | 400 Bad Request |
| Station nicht gefunden | 404 Not Found |
| Methode nicht erlaubt | 405 Method Not Allowed |
| Format nicht unterstuetzt | 406 Not Acceptable |
| Medientyp nicht unterstuetzt | 415 Unsupported Media Type |
| Unerwarteter Fehler | 500 (ohne Stacktrace) |

## Tests (Punkt 9)

```bash
./mvnw test
```

17 Tests decken alle geforderten Faelle ab (Stationen JSON/XML, existierende/unbekannte
Station, aktueller Messwert, Zeitraum-Filter, ungueltiger Zeitraum, alle drei Warnstufen,
406, maximales Limit). Die Simulation ist in Tests ueber `simulation.enabled=false`
deaktiviert; die Seed-Messungen im Repository sind deterministisch, damit Tests nie
zufaellig fehlschlagen.

## Webclient (Punkt 7)

Der Client unter http://localhost:8080/index.html kann:

- Stationen laden und auswaehlen,
- den aktuellen Messwert jeder aktiven Station anzeigen,
- historische Messwerte tabellarisch darstellen,
- nach Zeitraum (von/bis) und Warnstufe filtern,
- zwischen **JSON und XML** umschalten (XML wird clientseitig geparst),
- Daten **periodisch aktualisieren** (5/10/30 s, abschaltbar),
- Ladezustaende und verstaendliche Fehlermeldungen anzeigen.

Warnstufen-Farben: NORMAL **gruen**, WARNING **orange**, CRITICAL **rot**, UNKNOWN **grau**.

## Dokumentation

- [docs/AUFGABE.md](docs/AUFGABE.md) — Aufgabenstellung als Checkliste
- [docs/SIMULATION.md](docs/SIMULATION.md) — Simulations- und Warnstufenregeln (Punkt 2+3)
- [docs/ARCHITEKTUR.md](docs/ARCHITEKTUR.md) — Architektur- und Datenmodellbeschreibung
- [docs/AI_PROMPTS.md](docs/AI_PROMPTS.md) — Dokumentation der AI-Prompts
- Swagger UI: http://localhost:8080/swagger-ui.html (Punkt 10)
