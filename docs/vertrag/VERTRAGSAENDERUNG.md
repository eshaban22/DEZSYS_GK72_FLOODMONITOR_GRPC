# Demo: abwärtskompatible Vertragsänderung (v1.0 → v1.1)

**Änderung:** `ListAlertsResponse` bekommt ein neues Feld

```proto
message ListAlertsResponse {
  repeated Measurement alerts = 1;
  google.protobuf.Timestamp generated_at = 2;   // neu in v1.1
}
```

Der Stand vor der Änderung liegt in [flood_monitor_v1.0.proto](flood_monitor_v1.0.proto).

**Warum kompatibel?**
- Neues Feld mit **neuer** Nummer (2). Keine bestehende Nummer, kein Typ und kein Name wurde geändert oder entfernt.
- Ein **alter Client** kennt Feld 2 nicht. Protobuf überspringt unbekannte Felder beim Lesen, die Antwort funktioniert also weiter.
- Ein **alter Server** schickt Feld 2 nicht. Ein neuer Client sieht dann `HasField("generated_at") == False` und zeigt den „Stand“ einfach nicht an.

**Was wäre nicht kompatibel?** Eine Feldnummer ändern oder neu vergeben, den Typ eines Feldes ändern, ein Feld ohne `reserved` löschen (die Nummer könnte später für etwas anderes verwendet werden), ein RPC umbenennen oder das Paket ändern.

## Nachweis

1. Stubs aus der alten Version erzeugen:
   ```bash
   mkdir alt_proto alt_stubs
   cp docs/vertrag/flood_monitor_v1.0.proto alt_proto/flood_monitor.proto
   .venv/Scripts/python -m grpc_tools.protoc -I alt_proto --python_out=alt_stubs --grpc_python_out=alt_stubs alt_proto/flood_monitor.proto
   ```
2. Server v1.1 starten (`./mvnw spring-boot:run`).
3. Alten und neuen Client aufrufen:

```
> python docs/vertrag/alter_client.py alt_stubs
Alter Client (Stubs aus v1.0):
  kennt das Feld generated_at: False
  ListAlerts gegen Server v1.1: Status OK, 2 Alarme: ['ST-001', 'ST-002']
  Das unbekannte Feld 2 wurde beim Lesen einfach uebersprungen.

> python client/floodmonitor_client.py alerts   (neuer Client, Stubs aus v1.1)
Stand: 01.12.2026 16:11:03
Station  Zeit                 Pegel cm Abfluss m3/s Regen mm/h Akku %  Status      Warnstufe
ST-001   01.12.2026 16:10:55     340.0        784.6        0.0     82  ONLINE      WARNING
ST-002   01.12.2026 16:10:55     511.8       1179.6        0.0     82  ONLINE      CRITICAL
```

Originalausgabe: [KOMPATIBILITAET_KONSOLE.txt](KOMPATIBILITAET_KONSOLE.txt). Der Test `listAlerts_returnsWarningAndCriticalWithFilters` prüft zusätzlich, dass `generated_at` gesetzt ist.
