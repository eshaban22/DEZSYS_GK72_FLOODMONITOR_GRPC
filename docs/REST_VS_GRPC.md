# Vergleich: REST (GK7.1) und gRPC (GK7.2) im Flood Monitor

Beide Schnittstellen laufen in derselben Anwendung und nutzen denselben `FloodMonitorService`, Simulator und dasselbe Repository. Der Vergleich bezieht sich daher nur auf die Schnittstelle.

| Aspekt | REST (Port 8080) | gRPC (Port 9090) |
|---|---|---|
| Modell | Ressourcen + HTTP-Verben (`GET /api/v1/stations/ST-001`) | Methodenaufrufe (`GetStation(GetStationRequest)`) |
| Vertrag | optional, nachträglich als OpenAPI aus Annotationen | verpflichtend, zuerst: `flood_monitor.proto` |
| Format | JSON oder XML (Text), Content Negotiation über `Accept` | Protobuf (binär), immer gleich |
| Transport | HTTP/1.1 (Tomcat) | HTTP/2 (Netty) |
| Client-Code | selbst geschrieben (jQuery `$.ajax`, URL bauen, JSON lesen) | generiert (Stub), typsichere Nachrichten |
| Neue Messungen live | Webclient fragt alle paar Sekunden neu an (Polling) | `SubscribeMeasurements`: Server schickt jede neue Messung sofort (Server-Streaming) |
| Fehler | HTTP-Status 400/404/406/415/500 + `ApiError`-JSON (`GlobalExceptionHandler`) | gRPC-Status `INVALID_ARGUMENT`/`NOT_FOUND`/… + Beschreibung (`GrpcExceptionInterceptor`) |
| Optionale Filter | Query-Parameter fehlt = `null` (`?active=true`) | `optional` / `UNSPECIFIED` nötig, sonst `false` = weggelassen |
| Zeitlimit | nicht Teil von HTTP, nur Client-Timeout | Deadline ist Teil des Protokolls und wird zum Server übertragen |
| Browser | direkt nutzbar | nur über gRPC-Web + Proxy |
| Debugging | Browser, `curl`, Swagger UI, lesbar | `grpcurl` oder Client nötig, binär |
| Tests | MockMvc (`StationControllerTest`, 17 Tests) | In-Process-Server + Stubs (`FloodMonitorGrpcTest`, 24 Tests) |
| Versionierung | Pfad `/api/v1` | Paket `floodmonitor.v1` + Regeln für Feldnummern |

## Was im Projekt auffiel

- **Weniger Handarbeit beim Client:** Der Python-Client musste keine URLs bauen und kein JSON parsen; Tippfehler bei Feldnamen fallen beim Erzeugen bzw. sofort auf.
- **Mehr Sorgfalt beim Vertrag:** Bei REST war `active` einfach „fehlt oder nicht“. Bei gRPC musste ich bewusst `optional` verwenden, sonst wäre „alle Stationen“ nicht von „nur inaktive“ unterscheidbar.
- **Streaming ist der größte Gewinn:** Statt alle 10 s die letzte Messung abzufragen (auch wenn nichts Neues da ist), kommt jede neue Messung genau einmal. Dafür musste ich mich um Abbruch, Deadline, Aufräumen und langsame Clients kümmern; bei REST-Polling gibt es diese Probleme nicht.
- **Browser bleibt bei REST:** Der Webclient aus GK7.1 läuft weiter über REST. Für gRPC im Browser bräuchte man gRPC-Web und einen Proxy.

## Leistung

Nicht gemessen. Bei nur 3 Stationen und einer Messung alle 10 s wäre der Unterschied bedeutungslos. Ein fairer Vergleich bräuchte gleich große Nutzdaten, wiederverwendete Verbindungen, Warm-up, viele parallele Aufrufe und Latenz-Perzentile (siehe [GRPC_CHEATSHEET.md](GRPC_CHEATSHEET.md), Frage 13).

**Fazit:** gRPC passt für Dienst-zu-Dienst-Kommunikation und Live-Daten (Abo der Messungen), REST für den Browser und für alles, was Menschen direkt lesen oder testen sollen. Darum laufen hier beide parallel auf derselben Logik.
