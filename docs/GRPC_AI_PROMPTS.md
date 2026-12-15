# AI-Prompts GK7.2 (gRPC)

Verwendetes Werkzeug: Claude Code (KI-Assistent). Die Tabelle zeigt, wofür ich ihn eingesetzt habe; den Code bin ich Klasse für Klasse durchgegangen, um ihn im Abgabegespräch erklären und ändern zu können.
Die Prompts zu GK7.1 stehen in [AI_PROMPTS.md](AI_PROMPTS.md).

| # | Datum | Prompt (sinngemäß) | Ergebnis |
|---|---|---|---|
| 1 | 24.11. | Aufgabe GK7.2 aufschlüsseln und einen Plan in Meilensteinen machen | Plan: zuerst alle Punkte für „überwiegend erfüllt“, danach „zur Gänze“ |
| 2 | 01.12. | Meilenstein 1: Projekt aufsetzen, `.proto` schreiben, Code-Generierung in Maven, gRPC-Server auf 9090, Python-Umgebung | `pom.xml`, `flood_monitor.proto`, `GrpcServer`, `FloodMonitorGrpcService`, `client/requirements.txt`, [GRPC_LOG.md](GRPC_LOG.md) |
| 3 | 01.12. | Restliche Aufgabe umsetzen: veraltete Messungen mit steuerbarer Uhr, OFFLINE im Simulator, Zuhörer im Repository | `FloodMonitorService`, `SimulationsService`, `DataRepository`, `FloodmonitorApplication` (Clock) |
| 4 | 01.12. | Unary-RPCs mit Mapper und zentraler Fehlerbehandlung als Interceptor | `FloodMonitorGrpcService`, `GrpcMapper`, `GrpcExceptionInterceptor`, `MeasurementNotFoundException` |
| 5 | 01.12. | Server-Streaming mit begrenztem Puffer, Flusskontrolle, Abbruch und Aufräumen | `MeasurementSubscription` |
| 6 | 01.12. | Python-Kommandozeilen-Client (blockierender Stub + aio-Stub fürs Abo) | `client/floodmonitor_client.py`, [GRPC_KONSOLE.txt](GRPC_KONSOLE.txt) |
| 7 | 01.12. | gRPC-Integrationstests für alle Pflichtfälle mit In-Process-Server | `FloodMonitorGrpcTest`, `MutableClock` |
| 8 | 01.12. | Abwärtskompatible Vertragsänderung vorführen | `generated_at` in `ListAlertsResponse`, [vertrag/](vertrag/VERTRAGSAENDERUNG.md) |
| 9 | 01.12. | Doku: Architektur, Fragen mit Quellen, REST-Vergleich, README, Log | [GRPC_ARCHITEKTUR.md](GRPC_ARCHITEKTUR.md), [GRPC_CHEATSHEET.md](GRPC_CHEATSHEET.md), [REST_VS_GRPC.md](REST_VS_GRPC.md) |
