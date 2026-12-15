# Implementierungs-Log GK7.2 (gRPC)

Ausgangspunkt: abgegebener Stand von GK7.1 (Commit `f713203`), frisch geklont in einen eigenen Ordner.

## Meilenstein 1 – Projekt aufsetzen (01.12.2026)

**Gemacht**
- `pom.xml`: Abhängigkeiten `grpc-netty-shaded`, `grpc-protobuf`, `grpc-stub` (1.70.0), `grpc-inprocess` für Tests.
- `protobuf-maven-plugin` + `os-maven-plugin`: `mvnw clean verify` erzeugt die Java-Klassen und gRPC-Stubs aus `src/main/proto` automatisch nach `target/generated-sources/protobuf`. Kein manuelles `protoc`, nichts Generiertes im Repo.
- `src/main/proto/flood_monitor.proto`: Paket `floodmonitor.v1`, alle 6 RPCs, Nachrichten, Enums mit Präfix und Nullwert.
- `GrpcServer`: startet beim Hochfahren der Spring-App einen gRPC-Server auf `grpc.port` (Standard 9090) und stoppt ihn beim Beenden. REST läuft weiter auf 8080.
- `FloodMonitorGrpcService`: erbt von der generierten Basisklasse, noch ohne Methoden, d. h. jede RPC antwortet `UNIMPLEMENTED`.
- Python: `.venv` mit `grpcio`/`grpcio-tools` 1.70.0 (`client/requirements.txt`). Stubs werden mit `grpc_tools.protoc` nach `client/generated` erzeugt (nicht im Repo).

**Entscheidungen**
- Ein Maven-Projekt mit getrennten Paketen statt Multi-Modul (laut Aufgabe erlaubt, weniger Build-Konfiguration).
- gRPC-Server als einfacher `ServerBuilder` in einer Spring-Bean statt `grpc-spring-boot-starter`: gleiches Prinzip wie Michelers HelloWorld, keine Versionsprobleme mit Spring Boot 3.3.
- `is_active` und `limit` sind `optional`, weil „weggelassen“ etwas anderes bedeutet als `false` bzw. `0`.
- Zeitfilter heißen `from_time`/`to_time`, weil `from` in Python ein Schlüsselwort ist.
- Warnstufen-Filter brauchen kein `optional`: `WARNING_LEVEL_UNSPECIFIED` (0) bedeutet „nicht filtern“.

**Probleme**
- Tests starten die ganze Spring-App und damit auch den gRPC-Server. Damit sie nicht mit einem laufenden Server auf 9090 kollidieren, setzen sie `grpc.port=0` (freier Zufallsport).

## Meilenstein 2 – Fachlogik erweitern (01.12.2026)

- `Clock` als Spring-Bean, im Service und Simulator injiziert (statt `Instant.now()`), damit Tests die Zeit steuern können.
- Regel „veraltet“: Messung strikt älter als `warning.max-age-seconds` (900 s) → wirksame Warnstufe `UNKNOWN`, kein Alarm. Gilt für REST und gRPC, weil beide den Service nutzen.
- Simulator: Akku 0 % → `OFFLINE`, danach keine Messungen mehr. Damit das nicht schon nach ca. 30 min passiert, sinkt der Akku nur noch in 5 % der Schritte um 1 %. `simulateOnce()` als öffentlicher Einzelschritt für Tests.
- `DataRepository.addMeasurement()` meldet jede gespeicherte Messung an eine thread-sichere Zuhörerliste. So bekommt jedes Abo dieselben Messungen vom einzigen Simulator.

## Meilenstein 3 – Unary-RPCs, Mapper, Fehler (01.12.2026)

- `GrpcMapper`: Domäne ↔ Protobuf, `Instant` ↔ `Timestamp` mit Nanosekunden, Enums mit Präfix, `UNSPECIFIED` = kein Filter, `UNRECOGNIZED` = `INVALID_ARGUMENT`.
- `GrpcExceptionInterceptor`: fängt Exceptions aus allen RPCs und schließt den Aufruf mit `NOT_FOUND`, `INVALID_ARGUMENT` oder `INTERNAL` (ohne Stacktrace).
- `FloodMonitorGrpcService`: alle 5 Unary-RPCs, nur Lesen der Anfrage → Service → Mapper. Standard-`limit` 100, erlaubt 1–1000.

## Meilenstein 4 – Server-Streaming (01.12.2026)

- `SubscribeMeasurements`: erst prüfen, dann anmelden, dann nur neue Messungen.
- `MeasurementSubscription`: begrenzter Puffer, Senden nur bei `isReady()`, `synchronized`-Zugriff auf den Observer, Abmelden bei Abbruch/Deadline, `RESOURCE_EXHAUSTED` bei vollem Puffer.

## Meilenstein 5 – Python-Client (01.12.2026)

- `client/floodmonitor_client.py`: Befehle `stations`, `station`, `latest`, `history`, `alerts`, `subscribe`. Blockierender Stub mit Deadline für Unary, `grpc.aio`-Stub fürs Abo, ein Channel pro Programmlauf, verständliche Fehlermeldungen.
- Erzeugt seine Stubs selbst aus der `.proto`, wenn sie fehlen oder älter sind.

## Meilenstein 6 – Tests (01.12.2026)

- `FloodMonitorGrpcTest`: 24 Tests über generierte Stubs gegen einen In-Process-Server, steuerbare Uhr (`MutableClock`), Simulator nur manuell. Zusammen mit den REST-Tests 41/41 grün, auch in einer frischen Kopie nur mit den Repo-Dateien (ohne `target/`, ohne generierte Stubs).

## Meilenstein 7 – Vertragsänderung und Doku (01.12.2026)

- v1.1: `ListAlertsResponse.generated_at = 2`. Alter Client (Stubs aus v1.0) funktioniert gegen den neuen Server, siehe [vertrag/VERTRAGSAENDERUNG.md](vertrag/VERTRAGSAENDERUNG.md).
- Architektur, Cheatsheet mit Quellen, REST-Vergleich, Konsolen-Mitschnitt, README.

## Reflexion: Probleme und Lösungen

- **Python-Schlüsselwort `from`:** Ein Feld `from` wäre in Python nur über `getattr` nutzbar. Lösung: `from_time`/`to_time`.
- **„weggelassen“ vs. `false`:** Ohne `optional` hätte `is_active` nicht zwischen „alle“ und „nur inaktive“ unterscheiden können; dasselbe bei `limit = 0`.
- **Gleiche Klassennamen:** Domäne und Protobuf haben beide `Station`, `Measurement` usw. Im Mapper deshalb voll qualifizierte Namen. Unschön zu lesen, aber eindeutig.
- **Port-Konflikt in Tests:** Die REST-Tests starten Spring und damit auch den gRPC-Server. Lösung: `grpc.port=0` in den Tests. Die gRPC-Tests verwenden einen In-Process-Server und gar kein Netzwerk.
- **Stubs im Client nach `.proto`-Änderung:** `grpc_tools.protoc.main` findet `google/protobuf/timestamp.proto` nicht von selbst (anders als `python -m grpc_tools.protoc`). Lösung: Include-Pfad `grpc_tools/_proto` mitgeben. Aufgefallen erst bei der Vertragsänderung, weil die Stubs vorher schon existierten.
- **Langsame Clients testen:** Im Test fordert der Client keine Nachrichten an (`disableAutoRequestWithInitial(0)`), dadurch ist der Server nie „ready“ und der Puffer läuft voll.
- **Akku und OFFLINE:** Mit dem alten Akkuverbrauch (0–1 % pro 10 s) und der neuen OFFLINE-Regel wären beide Stationen nach ca. 28 min verstummt; 15 min später wären alle Messungen veraltet und das Abo stumm. Lösung: Akku sinkt nur in 5 % der Schritte (ca. 4–5 h bis 0 %).
- **Aufräumen nachgewiesen:** Log-Zeile „aktive Abos: n“ beim An- und Abmelden; auf dem echten Server geht der Zähler nach Strg+C und nach abgelaufener Deadline auf 0 (siehe [GRPC_KONSOLE.txt](GRPC_KONSOLE.txt)).
- **Bekannte Grenze:** Der Simulator kennt keine Regel, die den Pegel sinken lässt, und der Akku lädt nie auf (schon in GK7.1). Bei langem Laufen landen daher alle aktiven Stationen bei `CRITICAL`.
