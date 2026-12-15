# Cheatsheet GK7.2 gRPC – Fragen mit Antworten und Quellen

Alle Quell-Links wurden am 01.12.2026 auf Erreichbarkeit geprüft; die Antworten sind aus diesen offiziellen Seiten zusammengefasst und am eigenen Projekt erklärt. Bezüge auf dieses Projekt stehen jeweils dabei.

## 1. Was ist gRPC, und wie unterscheidet sich das Kommunikationsmodell von REST?
gRPC ist ein Open-Source-Framework für **Remote Procedure Calls**: Der Client ruft über einen generierten Stub eine Methode auf (`stub.GetStation(req)`), als wäre sie lokal; der Server implementiert dieselbe Methode. Grundlage ist ein **Vertrag** (`.proto`), Transport ist HTTP/2, Format ist binäres Protobuf.
REST (GK7.1) ist **ressourcenorientiert**: URLs für Ressourcen (`/api/v1/stations/ST-001`), HTTP-Verben für Aktionen, Text-Formate (JSON/XML) per Content Negotiation, kein verpflichtender Vertrag.
Quelle: https://grpc.io/docs/what-is-grpc/introduction/, https://grpc.io/docs/what-is-grpc/core-concepts/

## 2. Welche Rolle spielt HTTP/2?
HTTP/2 ist der Transport von gRPC. Es bringt **Multiplexing** (viele Aufrufe gleichzeitig über eine TCP-Verbindung als eigene Streams), **binäre Frames**, Header-Kompression und **Flusskontrolle**. Server-Streaming ist einfach ein HTTP/2-Stream, über den mehrere Nachrichten kommen. Der gRPC-Status steht in den HTTP/2-**Trailern** (`grpc-status`, `grpc-message`).
Im Projekt: `grpc-netty-shaded` liefert den HTTP/2-Transport; `isReady()` im Abo nutzt die Flusskontrolle.
Quelle: https://github.com/grpc/grpc/blob/master/doc/PROTOCOL-HTTP2.md, https://grpc.io/docs/guides/flow-control/

## 3. Was sind Protocol Buffers, wofür ist die `.proto`-Datei?
Protocol Buffers sind ein sprachneutrales, binäres Serialisierungsformat von Google. Die `.proto`-Datei ist die **Schnittstellenbeschreibung** (IDL): `message` für Datenstrukturen mit nummerierten Feldern, `enum`, `service` mit `rpc`-Methoden. Aus ihr erzeugt der Compiler `protoc` Code für jede Sprache.
Im Projekt: `src/main/proto/flood_monitor.proto`.
Quelle: https://protobuf.dev/overview/, https://protobuf.dev/programming-guides/proto3/

## 4. Was wird in Java generiert, was programmiert man selbst?
**Generiert** (beim Build nach `target/generated-sources/protobuf`): alle Nachrichtenklassen mit Buildern (`Station`, `ListStationsRequest` …), die Enums und `FloodMonitorServiceGrpc` mit der abstrakten Basisklasse `FloodMonitorServiceImplBase` und den Client-Stubs (blockierend, asynchron, Future).
**Selbst geschrieben:** die Service-Implementierung (`FloodMonitorGrpcService extends ...ImplBase`), Server-Start (`GrpcServer`), Mapper, Interceptor, Abo-Verwaltung, Fachlogik und Tests.
Quelle: https://grpc.io/docs/languages/java/generated-code/, https://grpc.io/docs/languages/java/basics/

## 5. Unary, Server-Streaming, Client-Streaming, bidirektional?
| Art | Anfrage | Antwort | Beispiel im Projekt |
|---|---|---|---|
| Unary | 1 | 1 | `GetStation` |
| Server-Streaming | 1 | viele (`stream`) | `SubscribeMeasurements` |
| Client-Streaming | viele | 1 | (nicht umgesetzt) z. B. Station lädt viele Messungen hoch, bekommt eine Quittung |
| Bidirektional | viele | viele, unabhängig | (nicht umgesetzt) z. B. Live-Chat, Steuerbefehle |
Quelle: https://grpc.io/docs/what-is-grpc/core-concepts/

## 6. Warum müssen Feldnummern stabil bleiben?
Auf dem Draht steht **nur die Feldnummer** (plus Typ), nicht der Name. Ändert man eine Nummer oder vergibt eine alte neu, liest ein Client mit altem Vertrag die Bytes als falsches Feld. Gelöschte Felder deshalb mit `reserved` sperren. Neue Felder mit neuen Nummern sind abwärtskompatibel, siehe [vertrag/VERTRAGSAENDERUNG.md](vertrag/VERTRAGSAENDERUNG.md).
Quelle: https://protobuf.dev/programming-guides/proto3/ (Assigning Field Numbers, Updating A Message Type), https://protobuf.dev/programming-guides/dos-donts/

## 7. Weggelassenes Skalarfeld vs. Feld mit Standardwert? Wie stellt man Presence dar?
Bei normalen proto3-Skalarfeldern werden Standardwerte (`0`, `false`, `""`) **gar nicht gesendet**. Der Empfänger kann „weggelassen“ und „explizit Standardwert“ nicht unterscheiden. Lösungen: das Schlüsselwort **`optional`** (erzeugt `hasX()`), Nachrichtenfelder (haben immer Presence, z. B. `Timestamp`), Wrapper-Typen (`google.protobuf.BoolValue`) oder bei Enums ein `UNSPECIFIED = 0`.
Im Projekt: `optional bool is_active` (weggelassen = kein Filter, `false` = nur inaktive), `optional int32 limit` (weggelassen = 100, `0` = Fehler).
Quelle: https://protobuf.dev/programming-guides/field_presence/

## 8. gRPC-Statuscodes vs. HTTP-Statuscodes?
gRPC hat **17 eigene Codes** (`OK`, `INVALID_ARGUMENT`, `NOT_FOUND`, `DEADLINE_EXCEEDED`, `UNAVAILABLE`, `RESOURCE_EXHAUSTED` …). Sie stehen im Trailer `grpc-status`; der HTTP-Status ist bei einer normal beantworteten gRPC-Anfrage immer **200**, auch bei Fehlern. HTTP-Codes sind dreistellig, nach Klassen gruppiert (2xx, 4xx, 5xx) und hängen an der HTTP-Antwort selbst. Grobe Entsprechung: `INVALID_ARGUMENT` ≈ 400, `NOT_FOUND` ≈ 404, `UNAUTHENTICATED` ≈ 401, `PERMISSION_DENIED` ≈ 403, `UNAVAILABLE` ≈ 503, `INTERNAL` ≈ 500.
Quelle: https://grpc.io/docs/guides/status-codes/, https://github.com/grpc/grpc/blob/master/doc/statuscodes.md, https://developer.mozilla.org/en-US/docs/Web/HTTP/Status

## 9. Deadlines und Abbruch – warum wichtig bei langen Streams?
Eine **Deadline** ist der Zeitpunkt, bis zu dem der Client eine Antwort will. Danach endet der Aufruf mit `DEADLINE_EXCEEDED`, auf beiden Seiten. **Cancellation** heißt: der Client bricht den Aufruf aktiv ab, der Server sieht `CANCELLED`. Ohne beides würde ein Stream bei einem verschwundenen Client ewig weiterlaufen und Speicher, Threads und Puffer belegen.
Im Projekt: Unary-Aufrufe im Client immer mit `timeout`; das Abo mit `--seconds` oder Strg+C; auf dem Server meldet der `onCancelHandler` das Abo ab (Tests `subscribe_clientCancel_removesSubscription`, `subscribe_deadline_returnsDeadlineExceededAndCleansUp`).
Quelle: https://grpc.io/docs/guides/deadlines/, https://grpc.io/docs/guides/cancellation/

## 10. Aufgaben von Channel, Stub und Server-Interceptor?
- **Channel:** die (wiederverwendbare) Verbindung zu einem Server: Adresse, HTTP/2-Verbindung, Wiederverbinden, Lastverteilung. Teuer zu erstellen, daher einer pro Programm (im Client: einer für Unary, einer `aio` fürs Abo).
- **Stub:** generierter Client-Proxy auf einem Channel. Er serialisiert die Anfrage, ruft die Methode auf und deserialisiert die Antwort (blockierend, asynchron oder Future).
- **Server-Interceptor:** Code, der um jeden Aufruf herum läuft, bevor er die Service-Methode erreicht (Logging, Authentifizierung, Fehlerbehandlung). Im Projekt: `GrpcExceptionInterceptor` macht aus Exceptions Statuscodes.
Quelle: https://grpc.io/docs/what-is-grpc/core-concepts/, https://grpc.io/docs/guides/interceptors/

## 11. Warum kann Browser-JavaScript gRPC nicht wie einen REST-Endpunkt aufrufen?
Browser-APIs (`fetch`, `XMLHttpRequest`) geben JavaScript keine Kontrolle über HTTP/2-Frames und keinen Zugriff auf **Trailer**, in denen gRPC den Status schickt; auch das genaue HTTP/2-Protokoll lässt sich nicht erzwingen. Deshalb braucht man **gRPC-Web** (eigenes Protokoll) und einen Proxy (z. B. Envoy), der zwischen gRPC-Web und echtem gRPC übersetzt – oder man behält wie hier einen REST-Adapter für den Webclient.
Quelle: https://grpc.io/docs/platforms/web/, https://github.com/grpc/grpc-web

## 12. Was muss sich ändern, wenn eine neue RPC dazukommt?
1. `rpc` und neue Request-/Response-Nachrichten in `flood_monitor.proto` ergänzen (neue Namen, keine bestehenden Nummern ändern).
2. `mvnw clean verify` – Java-Code wird neu generiert.
3. Methode in `FloodMonitorGrpcService` überschreiben (sonst antwortet sie `UNIMPLEMENTED`), Logik in den Service, ggf. den Mapper erweitern, neue Fehler im Interceptor zuordnen.
4. Integrationstest über den Stub schreiben.
5. Python-Stubs neu erzeugen (der Client macht das automatisch, wenn die `.proto` neuer ist) und einen Befehl im Client ergänzen.
6. Doku/README aktualisieren.

## 13. Ist gRPC immer schneller oder passender als REST?
Nein. gRPC ist oft schneller bei **vielen kleinen Aufrufen zwischen Diensten** (binär, kleinere Nachrichten, eine HTTP/2-Verbindung für alles) und bei **Streaming**. REST/JSON ist besser für **Browser**, öffentliche APIs, einfaches Debugging (lesbar, `curl`), HTTP-Caching und lockere Kopplung ohne gemeinsamen Vertrag.
Messen muss man unter gleichen Bedingungen: Nachrichtengröße, Anzahl gleichzeitiger Aufrufe, wiederverwendete Verbindungen (Warm-up, kein neuer Channel pro Aufruf), Serialisierungszeit, Netz (Latenz, Bandbreite), TLS, Messgröße (Latenz-Perzentile p50/p99 vs. Durchsatz). Bei wenigen, großen oder seltenen Anfragen ist der Unterschied oft vernachlässigbar.
Quelle: https://grpc.io/docs/guides/performance/, https://grpc.io/docs/what-is-grpc/introduction/

---

## Kurzreferenz

```bash
.\mvnw.cmd clean verify                 # generieren + 41 Tests
.\mvnw.cmd spring-boot:run                  # gRPC 9090, REST 8080
.venv/Scripts/python client/floodmonitor_client.py stations --active false
.venv/Scripts/python client/floodmonitor_client.py subscribe ST-001 --level critical
```

| Begriff | Merksatz |
|---|---|
| `.proto` | Vertrag, Feldnummer = Etikett auf dem Draht |
| ImplBase | generiert, ich überschreibe die Methoden |
| Stub | generierter Client-Proxy |
| `optional` | macht „weggelassen“ von `false`/`0` unterscheidbar |
| `UNSPECIFIED = 0` | Enum-Standardwert, bei uns „nicht filtern“ |
| Interceptor | zentrale Fehler → Status (wie `@RestControllerAdvice`) |
| `isReady` + begrenzter Puffer | langsamer Client → `RESOURCE_EXHAUSTED` |
| veraltet | letzte Messung > 15 min alt → `UNKNOWN`, kein Alarm |
