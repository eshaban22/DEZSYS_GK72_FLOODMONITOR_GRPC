package tgm.ac.at.floodmonitor.grpc;

import com.google.protobuf.Timestamp;
import tgm.ac.at.floodmonitor.exception.InvalidRequestException;
import tgm.ac.at.floodmonitor.model.Location;
import tgm.ac.at.floodmonitor.model.Measurement;
import tgm.ac.at.floodmonitor.model.Station;
import tgm.ac.at.floodmonitor.model.StationStatus;
import tgm.ac.at.floodmonitor.model.WarningLevel;

import java.time.Instant;

/**
 * Uebersetzt zwischen Domaenenklassen (model) und generierten Protobuf-Klassen (grpc.v1).
 * Die Domaene kennt gRPC nicht, die generierten Klassen kennen die Domaene nicht.
 * Namen gleich, Pakete verschieden: die Protobuf-Typen werden deshalb voll qualifiziert.
 *
 * Enum-Regel: Domaene NORMAL <-> WARNING_LEVEL_NORMAL usw.
 * UNSPECIFIED (0) gibt es nur auf dem Draht: in Filtern bedeutet es "nicht filtern" (null).
 */
public final class GrpcMapper {

    private GrpcMapper() {
    }

    // ---------- Domaene -> Protobuf ----------

    public static tgm.ac.at.floodmonitor.grpc.v1.Station toProto(Station s) {
        return tgm.ac.at.floodmonitor.grpc.v1.Station.newBuilder()
                .setId(s.getId())
                .setName(s.getName())
                .setRiver(s.getRiver())
                .setLocation(toProto(s.getLocation()))
                .setNormalWaterLevel(s.getNormalWaterLevel())
                .setWarningWaterLevel(s.getWarningWaterLevel())
                .setCriticalWaterLevel(s.getCriticalWaterLevel())
                .setIsActive(s.isActive())
                .build();
    }

    public static tgm.ac.at.floodmonitor.grpc.v1.Location toProto(Location l) {
        return tgm.ac.at.floodmonitor.grpc.v1.Location.newBuilder()
                .setLatitude(l.getLatitude())
                .setLongitude(l.getLongitude())
                .build();
    }

    public static tgm.ac.at.floodmonitor.grpc.v1.Measurement toProto(Measurement m) {
        return tgm.ac.at.floodmonitor.grpc.v1.Measurement.newBuilder()
                .setStationId(m.getStationId())
                .setTimestamp(toTimestamp(m.getTimestamp()))
                .setWaterLevel(m.getWaterLevel())
                .setFlowRate(m.getFlowRate())
                .setRainfall(m.getRainfall())
                .setTemperature(m.getTemperature())
                .setBatteryLevel(m.getBatteryLevel())
                .setStatus(toProto(m.getStatus()))
                .setWarningLevel(toProto(m.getWarningLevel()))
                .build();
    }

    public static tgm.ac.at.floodmonitor.grpc.v1.WarningLevel toProto(WarningLevel level) {
        if (level == null) {
            return tgm.ac.at.floodmonitor.grpc.v1.WarningLevel.WARNING_LEVEL_UNKNOWN; // nicht berechnet = unbekannt
        }
        return switch (level) {
            case NORMAL -> tgm.ac.at.floodmonitor.grpc.v1.WarningLevel.WARNING_LEVEL_NORMAL;
            case WARNING -> tgm.ac.at.floodmonitor.grpc.v1.WarningLevel.WARNING_LEVEL_WARNING;
            case CRITICAL -> tgm.ac.at.floodmonitor.grpc.v1.WarningLevel.WARNING_LEVEL_CRITICAL;
            case UNKNOWN -> tgm.ac.at.floodmonitor.grpc.v1.WarningLevel.WARNING_LEVEL_UNKNOWN;
        };
    }

    public static tgm.ac.at.floodmonitor.grpc.v1.StationStatus toProto(StationStatus status) {
        if (status == null) {
            return tgm.ac.at.floodmonitor.grpc.v1.StationStatus.STATION_STATUS_UNSPECIFIED;
        }
        return switch (status) {
            case ONLINE -> tgm.ac.at.floodmonitor.grpc.v1.StationStatus.STATION_STATUS_ONLINE;
            case MAINTENANCE -> tgm.ac.at.floodmonitor.grpc.v1.StationStatus.STATION_STATUS_MAINTENANCE;
            case OFFLINE -> tgm.ac.at.floodmonitor.grpc.v1.StationStatus.STATION_STATUS_OFFLINE;
        };
    }

    public static Timestamp toTimestamp(Instant instant) {
        return Timestamp.newBuilder()
                .setSeconds(instant.getEpochSecond())
                .setNanos(instant.getNano())
                .build();
    }

    // ---------- Protobuf -> Domaene ----------

    public static Instant toInstant(Timestamp ts) {
        if (ts.getNanos() < 0 || ts.getNanos() > 999_999_999) {
            throw new InvalidRequestException("Ungueltiger Zeitstempel: nanos ausserhalb 0..999999999");
        }
        return Instant.ofEpochSecond(ts.getSeconds(), ts.getNanos());
    }

    /** Warnstufe als Filter: UNSPECIFIED = kein Filter (null), unbekannte Zahl = ungueltig. */
    public static WarningLevel toDomainFilter(tgm.ac.at.floodmonitor.grpc.v1.WarningLevel level) {
        return switch (level) {
            case WARNING_LEVEL_UNSPECIFIED -> null;
            case WARNING_LEVEL_NORMAL -> WarningLevel.NORMAL;
            case WARNING_LEVEL_WARNING -> WarningLevel.WARNING;
            case WARNING_LEVEL_CRITICAL -> WarningLevel.CRITICAL;
            case WARNING_LEVEL_UNKNOWN -> WarningLevel.UNKNOWN;
            case UNRECOGNIZED -> throw new InvalidRequestException("Ungueltige Warnstufe");
        };
    }

    public static StationStatus toDomain(tgm.ac.at.floodmonitor.grpc.v1.StationStatus status) {
        return switch (status) {
            case STATION_STATUS_UNSPECIFIED -> null;
            case STATION_STATUS_ONLINE -> StationStatus.ONLINE;
            case STATION_STATUS_MAINTENANCE -> StationStatus.MAINTENANCE;
            case STATION_STATUS_OFFLINE -> StationStatus.OFFLINE;
            case UNRECOGNIZED -> throw new InvalidRequestException("Ungueltiger Stationsstatus");
        };
    }
}
