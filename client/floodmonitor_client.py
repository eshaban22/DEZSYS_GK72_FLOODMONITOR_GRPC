"""Kommandozeilen-Client fuer den Flood Monitor (gRPC).

Spricht direkt mit dem gRPC-Server, nicht ueber REST.
- Unary-Aufrufe: generierter, blockierender Stub mit Deadline (--timeout).
- Live-Abo: generierter Stub auf einem asyncio-Channel (grpc.aio); Ende mit Strg+C oder --seconds.

Beispiele (aus dem Projektordner):
  .venv/Scripts/python client/floodmonitor_client.py stations --active true
  .venv/Scripts/python client/floodmonitor_client.py station ST-001
  .venv/Scripts/python client/floodmonitor_client.py latest ST-001
  .venv/Scripts/python client/floodmonitor_client.py history ST-002 --limit 5 --level critical
  .venv/Scripts/python client/floodmonitor_client.py alerts --river Donau
  .venv/Scripts/python client/floodmonitor_client.py subscribe ST-001 --seconds 30
"""
import argparse
import asyncio
import os
import sys
from datetime import datetime, timezone
from pathlib import Path

import grpc
from google.protobuf.timestamp_pb2 import Timestamp

HERE = Path(__file__).resolve().parent
GENERATED = HERE / "generated"
PROTO_DIR = HERE.parent / "src" / "main" / "proto"


def _load_stubs():
    """Erzeugt die Python-Stubs aus der .proto, falls sie fehlen oder aelter als die .proto sind."""
    proto = PROTO_DIR / "flood_monitor.proto"
    target = GENERATED / "flood_monitor_pb2.py"
    if not target.exists() or target.stat().st_mtime < proto.stat().st_mtime:
        import grpc_tools
        from grpc_tools import protoc
        GENERATED.mkdir(exist_ok=True)
        well_known = Path(grpc_tools.__file__).parent / "_proto"  # google/protobuf/timestamp.proto
        rc = protoc.main(["protoc", f"-I{PROTO_DIR}", f"-I{well_known}", f"--python_out={GENERATED}",
                          f"--grpc_python_out={GENERATED}", str(proto)])
        if rc != 0:
            sys.exit("Stubs konnten nicht erzeugt werden")
    sys.path.insert(0, str(GENERATED))


_load_stubs()
import flood_monitor_pb2 as pb  # noqa: E402
import flood_monitor_pb2_grpc as pb_grpc  # noqa: E402

LEVELS = {"normal": pb.WARNING_LEVEL_NORMAL, "warning": pb.WARNING_LEVEL_WARNING,
          "critical": pb.WARNING_LEVEL_CRITICAL, "unknown": pb.WARNING_LEVEL_UNKNOWN}


# ---------- Ausgabe ----------

def level_name(value):
    return pb.WarningLevel.Name(value).removeprefix("WARNING_LEVEL_")


def status_name(value):
    return pb.StationStatus.Name(value).removeprefix("STATION_STATUS_")


def fmt_time(ts):
    return ts.ToDatetime(tzinfo=timezone.utc).astimezone().strftime("%d.%m.%Y %H:%M:%S")


MEASUREMENT_HEADER = (f"{'Station':<8} {'Zeit':<19} {'Pegel cm':>9} {'Abfluss m3/s':>12} "
                      f"{'Regen mm/h':>10} {'Akku %':>6}  {'Status':<11} Warnstufe")


def fmt_measurement(m):
    return (f"{m.station_id:<8} {fmt_time(m.timestamp):<19} {m.water_level:>9.1f} {m.flow_rate:>12.1f} "
            f"{m.rainfall:>10.1f} {m.battery_level:>6}  {status_name(m.status):<11} {level_name(m.warning_level)}")


def print_station(s):
    print(f"{s.id}  {s.name}  (Fluss: {s.river}, {'aktiv' if s.is_active else 'inaktiv'})")
    print(f"    Ort: {s.location.latitude:.4f}, {s.location.longitude:.4f}   "
          f"Pegel normal/Warnung/kritisch: {s.normal_water_level:.0f}/{s.warning_water_level:.0f}/"
          f"{s.critical_water_level:.0f} cm")


def print_measurements(items):
    if not items:
        print("Keine Messungen gefunden.")
        return
    print(MEASUREMENT_HEADER)
    for m in items:
        print(fmt_measurement(m))


def to_timestamp(text):
    """ISO-Zeit ohne Zeitzone gilt als lokale Zeit."""
    dt = datetime.fromisoformat(text)
    if dt.tzinfo is None:
        dt = dt.astimezone()
    ts = Timestamp()
    ts.FromDatetime(dt.astimezone(timezone.utc))
    return ts


# ---------- Befehle ----------

def cmd_stations(stub, a):
    req = pb.ListStationsRequest(river=a.river or "", warning_level=LEVELS.get(a.level, 0))
    if a.active is not None:
        req.is_active = a.active == "true"  # nur setzen, wenn angegeben (Presence)
    res = stub.ListStations(req, timeout=a.timeout)
    if not res.stations:
        print("Keine Stationen gefunden.")
    for s in res.stations:
        print_station(s)


def cmd_station(stub, a):
    print_station(stub.GetStation(pb.GetStationRequest(station_id=a.station_id), timeout=a.timeout))


def cmd_latest(stub, a):
    m = stub.GetLatestMeasurement(pb.GetLatestMeasurementRequest(station_id=a.station_id), timeout=a.timeout)
    print_measurements([m])


def cmd_history(stub, a):
    req = pb.ListMeasurementsRequest(station_id=a.station_id, warning_level=LEVELS.get(a.level, 0))
    if a.from_time:
        req.from_time.CopyFrom(to_timestamp(a.from_time))
    if a.to_time:
        req.to_time.CopyFrom(to_timestamp(a.to_time))
    if a.limit is not None:
        req.limit = a.limit
    print_measurements(stub.ListMeasurements(req, timeout=a.timeout).measurements)


def cmd_alerts(stub, a):
    res = stub.ListAlerts(pb.ListAlertsRequest(river=a.river or "", warning_level=LEVELS.get(a.level, 0)),
                          timeout=a.timeout)
    if res.HasField("generated_at"):  # v1.1, aeltere Server schicken das Feld nicht
        print(f"Stand: {fmt_time(res.generated_at)}")
    if not res.alerts:
        print("Keine aktuellen Warnungen.")
        return
    print_measurements(res.alerts)


async def subscribe(target, a):
    """Live-Abo ueber den asynchronen Stub. Strg+C oder --seconds beendet nur das Abo, nicht den Server."""
    async with grpc.aio.insecure_channel(target) as channel:
        stub = pb_grpc.FloodMonitorServiceStub(channel)
        call = stub.SubscribeMeasurements(
            pb.SubscribeMeasurementsRequest(station_id=a.station_id, warning_level=LEVELS.get(a.level, 0)),
            timeout=a.seconds)  # None = ohne Deadline, Ende nur durch Abbruch
        print(f"Abo fuer {a.station_id} gestartet, warte auf neue Messungen (Strg+C beendet) ...")
        print(MEASUREMENT_HEADER)
        try:
            async for m in call:
                print(fmt_measurement(m), flush=True)
        except asyncio.CancelledError:
            call.cancel()
            print("Abo beendet (abgebrochen).")
            raise
        except grpc.aio.AioRpcError as e:
            if e.code() == grpc.StatusCode.DEADLINE_EXCEEDED:
                print(f"Abo beendet: Zeit von {a.seconds} s abgelaufen.")
            else:
                raise


def main():
    p = argparse.ArgumentParser(description="Flood Monitor gRPC-Client")
    p.add_argument("--host", default=os.environ.get("FLOODMONITOR_HOST", "localhost"))
    p.add_argument("--port", type=int, default=int(os.environ.get("FLOODMONITOR_PORT", "9090")))
    p.add_argument("--timeout", type=float, default=5.0, help="Deadline fuer Unary-Aufrufe in Sekunden")
    sub = p.add_subparsers(dest="command", required=True)

    s = sub.add_parser("stations", help="Stationen auflisten")
    s.add_argument("--river")
    s.add_argument("--active", choices=["true", "false"])
    s.add_argument("--level", choices=LEVELS)

    for name, help_text in [("station", "eine Station anzeigen"), ("latest", "letzte Messung anzeigen")]:
        sub.add_parser(name, help=help_text).add_argument("station_id")

    h = sub.add_parser("history", help="historische Messungen")
    h.add_argument("station_id")
    h.add_argument("--from", dest="from_time", help="z. B. 2026-12-01T10:00")
    h.add_argument("--to", dest="to_time")
    h.add_argument("--limit", type=int)
    h.add_argument("--level", choices=LEVELS)

    al = sub.add_parser("alerts", help="aktuelle Warnungen")
    al.add_argument("--river")
    al.add_argument("--level", choices=LEVELS, help="nur warning/critical sinnvoll, der Server prueft das")

    su = sub.add_parser("subscribe", help="Live-Messungen abonnieren")
    su.add_argument("station_id")
    su.add_argument("--level", choices=LEVELS)
    su.add_argument("--seconds", type=float, help="Abo nach so vielen Sekunden beenden (Deadline)")

    a = p.parse_args()
    target = f"{a.host}:{a.port}"
    try:
        if a.command == "subscribe":
            try:
                asyncio.run(subscribe(target, a))
            except KeyboardInterrupt:
                print("\nAbo beendet (Strg+C). Der Server laeuft weiter.")
            return
        # ein Channel fuer den ganzen Programmlauf, wird beim Verlassen sauber geschlossen
        with grpc.insecure_channel(target) as channel:
            stub = pb_grpc.FloodMonitorServiceStub(channel)
            {"stations": cmd_stations, "station": cmd_station, "latest": cmd_latest,
             "history": cmd_history, "alerts": cmd_alerts}[a.command](stub, a)
    except grpc.RpcError as e:
        messages = {
            grpc.StatusCode.UNAVAILABLE: f"Server unter {target} nicht erreichbar. Laeuft er?",
            grpc.StatusCode.DEADLINE_EXCEEDED: f"Keine Antwort innerhalb von {a.timeout} s.",
        }
        print(f"Fehler {e.code().name}: {messages.get(e.code(), e.details())}", file=sys.stderr)
        sys.exit(1)


if __name__ == "__main__":
    main()
