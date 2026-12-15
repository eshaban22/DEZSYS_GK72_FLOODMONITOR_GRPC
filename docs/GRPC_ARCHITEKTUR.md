# Architektur, Datenmodell und Regeln (GK7.2 gRPC)

## Schichten

```
Python-Client (client/floodmonitor_client.py)      Webclient (Browser, aus GK7.1)
        | gRPC, HTTP/2, Port 9090                          | REST, HTTP/1.1, Port 8080
        v                                                  v
GrpcExceptionInterceptor  (Fehler -> gRPC-Status)    GlobalExceptionHandler (Fehler -> HTTP-Status)
        v                                                  v
FloodMonitorGrpcService   (Transport, keine Logik)   StationController (Transport, keine Logik)
        |  GrpcMapper (Domaene <-> Protobuf)               |  Jackson (Domaene <-> JSON/XML)
        +------------------------+-------------------------+
                                 v
                 FloodMonitorService   (Filter, Validierung, Warnstufe, "veraltet")
                 SimulationsService    (genau ein Simulator, @Scheduled)
                                 v
                 DataRepository        (Stationen, Messungen, Zuhoerer fuer Abos)
```

REST und gRPC teilen sich Service, Simulator und Repository. Beide Schnittstellen sind nur „Kellner“, die Logik steht einmal im Service.

| Verantwortung | Paket / Klasse |
|---|---|
| Domänenmodell | `model/` – `Station`, `Location`, `Measurement`, `WarningLevel`, `StationStatus` (unverändert aus GK7.1) |
| Repository | `repository/DataRepository` – Daten im Speicher (`CopyOnWriteArrayList`), Zuhörerliste für neue Messungen |
| Service | `service/FloodMonitorService` (Filter, Validierung, Warnstufe), `service/SimulationsService` |
| gRPC-Vertrag | `src/main/proto/flood_monitor.proto` → generiert nach `target/generated-sources/protobuf` (Paket `tgm.ac.at.floodmonitor.grpc.v1`) |
| Mapper | `grpc/GrpcMapper` |
| gRPC-Implementierung | `grpc/FloodMonitorGrpcService`, `grpc/MeasurementSubscription`, `grpc/GrpcServer` |
| Fehlerbehandlung | `grpc/GrpcExceptionInterceptor` |
| Client | `client/floodmonitor_client.py` |

## Vertrag (`flood_monitor.proto`)

- `syntax = "proto3"`, Paket `floodmonitor.v1`, `java_package = "tgm.ac.at.floodmonitor.grpc.v1"`, `java_multiple_files = true`.
- Zeitstempel als `google.protobuf.Timestamp`.
- 5 Unary-RPCs (`ListStations`, `GetStation`, `GetLatestMeasurement`, `ListMeasurements`, `ListAlerts`) und 1 Server-Streaming-RPC (`SubscribeMeasurements`).

### Filter und Presence

| Request | Feld | Bedeutung, wenn weggelassen |
|---|---|---|
| `ListStationsRequest` | `river` | leer = kein Filter |
| | `optional bool is_active` | **nicht gesetzt = kein Filter**, `false` = nur inaktive. Ohne `optional` wäre beides `false`. |
| | `warning_level` | `UNSPECIFIED` = kein Filter |
| `ListMeasurementsRequest` | `station_id` | Pflicht → sonst `INVALID_ARGUMENT` |
| | `from_time`, `to_time` | `Timestamp` ist eine Nachricht und hat daher immer Presence; nicht gesetzt = offen |
| | `optional int32 limit` | **nicht gesetzt = Standard 100**; gesetzt muss es 1–1000 sein, sonst `INVALID_ARGUMENT` (auch `0`) |
| | `warning_level` | `UNSPECIFIED` = kein Filter |
| `ListAlertsRequest` | `river`, `warning_level` | leer / `UNSPECIFIED` = alle Alarme; `NORMAL`/`UNKNOWN` → `INVALID_ARGUMENT` |
| `SubscribeMeasurementsRequest` | `station_id` | Pflicht |
| | `warning_level` | `UNSPECIFIED` = alle Stufen |

Die Zeitfelder heißen `from_time`/`to_time`, weil `from` in Python ein Schlüsselwort ist (`request.from` wäre ein Syntaxfehler).

## Mapping- und Enum-Konventionen

- Domänenklassen und generierte Klassen bleiben getrennt; nur `GrpcMapper` kennt beide. Da die Namen gleich sind (`Station`, `Measurement` …), stehen die Protobuf-Typen im Mapper voll qualifiziert.
- Enums auf dem Draht haben ein Präfix und einen Nullwert: `WARNING_LEVEL_UNSPECIFIED = 0`, `STATION_STATUS_UNSPECIFIED = 0`. Grund: In proto3 ist 0 der Standardwert, ein vergessenes Feld soll nicht wie eine echte Stufe aussehen. Das Präfix verhindert Namenskonflikte, weil Enum-Werte in Protobuf im umgebenden Namensraum liegen.

| Domäne | Protobuf |
|---|---|
| `NORMAL` / `WARNING` / `CRITICAL` / `UNKNOWN` | `WARNING_LEVEL_NORMAL` / `_WARNING` / `_CRITICAL` / `_UNKNOWN` |
| `null` (nicht berechnet) | `WARNING_LEVEL_UNKNOWN` |
| Filter `null` | `WARNING_LEVEL_UNSPECIFIED` |
| `ONLINE` / `MAINTENANCE` / `OFFLINE` | `STATION_STATUS_ONLINE` / `_MAINTENANCE` / `_OFFLINE` |
| `Instant` | `Timestamp(seconds, nanos)` – Nanosekunden bleiben erhalten |

- `WARNING_LEVEL_UNKNOWN` ist ein Domänenzustand („keine ausreichend aktuelle Messung“), `UNSPECIFIED` heißt „kein Wert angegeben“.
- Unbekannte Enum-Zahlen (`UNRECOGNIZED`) → `INVALID_ARGUMENT`.

## Simulation (wiederverwendet aus GK7.1)

- 3 Stationen, eine davon inaktiv (ST-003). Intervall über `simulation.interval` (ms).
- Neue Werte bauen auf der letzten Messung auf. Regen ≥ 10 mm/h lässt den Pegel um `Regen × 0,8` cm steigen, sonst ±2 cm; Abfluss ≈ 2,3 × Pegel; Pegel nie negativ; Akku 0–100 %.
- Akku sinkt in 5 % der Schritte um 1 %. Akku < 10 % → `MAINTENANCE`; **neu:** Akku 0 % → `OFFLINE`, danach keine Messungen mehr für diese Station.
- Inaktive Stationen bekommen keine Messungen.
- **Es gibt genau einen Simulator.** Jede neue Messung geht über `DataRepository.addMeasurement()`, das sie speichert und danach an alle angemeldeten Abos meldet. Ein Abo startet keinen eigenen Simulator.

## Warnstufe

| Bedingung | Warnstufe |
|---|---|
| Pegel < Warnschwelle | `NORMAL` |
| Warnschwelle ≤ Pegel < kritische Schwelle | `WARNING` |
| Pegel ≥ kritische Schwelle | `CRITICAL` |
| keine Messung oder Messung **veraltet** | `UNKNOWN` |

- Berechnet wird nur auf dem Server (`FloodMonitorService.calculateWarningLevel`), Clients bekommen sie fertig geliefert und können sie nicht setzen.
- **Veraltet:** Eine Messung ist veraltet, wenn sie **strikt älter** als `warning.max-age-seconds` ist (Standard 900 s = 15 min = 90 Simulationsintervalle). Genau 15 min alt ist noch gültig. Geprüft wird gegen eine injizierte `Clock`, damit Tests die Zeit vorstellen können.
- **Alarm** (`ListAlerts`): letzte Messung einer Station mit wirksamer Stufe `WARNING` oder `CRITICAL`, die nicht veraltet ist.
- `GetLatestMeasurement` und `ListMeasurements` liefern die **gespeicherte** Messung mit der Warnstufe, die bei ihrer Entstehung berechnet wurde. Ob sie inzwischen veraltet ist, sieht der Client am Zeitstempel; „veraltet → UNKNOWN“ wirkt bei Stationsfilter und Alarmen.
- Zusätzliche Regeln für Regen oder Anstiegsgeschwindigkeit gibt es bewusst nicht.

## Fehlerbehandlung

Die RPC-Methoden werfen nur Domänen-Exceptions. Der `GrpcExceptionInterceptor` fängt sie zentral und schließt den Aufruf mit dem passenden Status. Nach außen geht nur eine kurze Beschreibung, der Stacktrace landet nur im Server-Log.

| Situation | Exception | gRPC-Status |
|---|---|---|
| Erfolg | – | `OK` |
| station_id fehlt, from > to, limit außerhalb 1–1000, Alarm-Filter NORMAL/UNKNOWN, ungültiger Enum | `InvalidRequestException` | `INVALID_ARGUMENT` |
| Station unbekannt / Station ohne Messung | `StationNotFoundException` / `MeasurementNotFoundException` | `NOT_FOUND` |
| Deadline abgelaufen | (vom Framework) | `DEADLINE_EXCEEDED` |
| Client bricht ab | (vom Framework) | `CANCELLED` |
| Server nicht erreichbar | (vom Framework, im Client) | `UNAVAILABLE` |
| Client liest Stream zu langsam | – | `RESOURCE_EXHAUSTED` |
| unerwarteter Fehler | jede andere Exception | `INTERNAL` („Interner Serverfehler“) |

Authentifizierung ist nicht umgesetzt, daher kommen `UNAUTHENTICATED`/`PERMISSION_DENIED` nicht vor.

## Deadlines, Abbruch und Aufräumen

- **Unary:** Der Python-Client setzt bei jedem Aufruf `timeout=` (Standard 5 s, `--timeout`). Läuft sie ab, kommt `DEADLINE_EXCEEDED` und der Client meldet es verständlich.
- **Abo:** Entweder mit Deadline (`--seconds 30`) oder ohne und mit Strg+C beenden. Beides beendet nur das Abo, nicht den Server.
- **Server-Seite des Abos** (`MeasurementSubscription`):
  1. Die Anfrage wird zuerst geprüft (Station vorhanden, Filter gültig). Erst danach wird das Abo beim Repository angemeldet. Fehler gehen also raus, bevor irgendeine Messung gesendet wird.
  2. Ab der Anmeldung kommen nur neue Messungen, alte werden nicht wiederholt.
  3. Abbruch durch den Client und abgelaufene Deadline lösen den `onCancelHandler` aus: `closed = true`, Puffer leeren, beim Repository abmelden. Danach wird nie wieder `onNext` aufgerufen.
  4. Jeder Zugriff auf den `StreamObserver` passiert in `synchronized`-Methoden, also nie von zwei Threads gleichzeitig (Simulator-Thread und gRPC-Thread).
  5. Ein Stream endet höchstens einmal: Bei vollem Puffer genau ein `onError(RESOURCE_EXHAUSTED)`, nie zusätzlich `onCompleted`.
  6. Beim Herunterfahren wartet `GrpcServer.stop()` bis zu 5 s auf laufende Aufrufe und bricht danach hart ab.

### Strategie für langsame Clients

Gesendet wird nur, wenn `observer.isReady()` true ist, also wenn HTTP/2-Flusskontrolle noch Platz hat. Sonst landen Messungen in einem **begrenzten Puffer** (`ArrayBlockingQueue`, `subscription.queue-capacity`, Standard 100). Kommt wieder Platz, sendet der `onReadyHandler` den Puffer nach. Ist der Puffer voll, wird das Abo mit `RESOURCE_EXHAUSTED` beendet und abgemeldet. Der Simulator wartet dabei nie auf einen Client (`offer` statt `put`), ein langsamer Client bremst also weder den Simulator noch andere Abos.
