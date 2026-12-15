"""Demo abwaertskompatible Vertragsaenderung: ein Client mit Stubs aus v1.0 ruft den Server v1.1 auf.

Aufruf (Stubs vorher aus flood_monitor_v1.0.proto in einen eigenen Ordner erzeugen):
  python docs/vertrag/alter_client.py <ordner-mit-alten-stubs>
"""
import sys

import grpc

sys.path.insert(0, sys.argv[1])
import flood_monitor_pb2 as pb  # noqa: E402  (Stubs aus v1.0)
import flood_monitor_pb2_grpc as rpc  # noqa: E402

print("Alter Client (Stubs aus v1.0):")
print("  kennt das Feld generated_at:", "generated_at" in pb.ListAlertsResponse.DESCRIPTOR.fields_by_name)
with grpc.insecure_channel("localhost:9090") as channel:
    res = rpc.FloodMonitorServiceStub(channel).ListAlerts(pb.ListAlertsRequest(), timeout=5)
    print("  ListAlerts gegen Server v1.1: Status OK,", len(res.alerts), "Alarme:",
          [a.station_id for a in res.alerts])
    print("  Das unbekannte Feld 2 wurde beim Lesen einfach uebersprungen.")
