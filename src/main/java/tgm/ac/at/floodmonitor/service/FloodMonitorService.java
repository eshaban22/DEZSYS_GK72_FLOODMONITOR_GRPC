package tgm.ac.at.floodmonitor.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tgm.ac.at.floodmonitor.exception.InvalidRequestException;
import tgm.ac.at.floodmonitor.exception.StationNotFoundException;
import tgm.ac.at.floodmonitor.model.*;
import tgm.ac.at.floodmonitor.repository.DataRepository;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Service-Schicht (Punkt 8): enthaelt die gesamte Geschaeftslogik.
 *
 * Der Controller ruft nur noch diese Methoden auf und enthaelt selbst
 * keine fachliche Logik mehr. Der Service:
 *  - prueft Parameter und wirft bei Ungueltigkeit InvalidRequestException (Punkt 6),
 *  - wirft StationNotFoundException bei unbekannten IDs (Punkt 6),
 *  - filtert Stationen, Messungen und Warnungen (Punkt 4),
 *  - berechnet die Statistik (Punkt 4),
 *  - berechnet die Warnstufe serverseitig (Punkt 3).
 */
@Service
public class FloodMonitorService {

    private final DataRepository repository;
    private final Clock clock;
    /** Ab diesem Alter gilt die letzte Messung als veraltet, die Warnstufe ist dann UNKNOWN. */
    private final Duration maxMeasurementAge;

    public FloodMonitorService(DataRepository repository, Clock clock,
                               @Value("${warning.max-age-seconds:900}") long maxAgeSeconds) {
        this.repository = repository;
        this.clock = clock;
        this.maxMeasurementAge = Duration.ofSeconds(maxAgeSeconds);
    }

    /* ---------- Stationen (Punkt 4) ---------- */

    public List<Station> getStations(String river, Boolean isActive, WarningLevel warningLevel) {
        return repository.getAllStations().stream()
                .filter(s -> river == null || s.getRiver().equalsIgnoreCase(river))
                .filter(s -> isActive == null || s.isActive() == isActive)
                // Filter nach aktueller Warnstufe: nur aktive Stationen haben aktuelle Messungen
                .filter(s -> warningLevel == null
                        || latestWarningLevel(s.getId()) == warningLevel)
                .collect(Collectors.toList());
    }

    public Station getStation(String stationId) {
        return requireStation(stationId);
    }

    /* ---------- Messungen (Punkt 4) ---------- */

    /**
     * Liefert den aktuellsten Messwert. 204 (leeres Optional), wenn die Station
     * bekannt ist, aber noch keine Messung vorliegt; 404 bei unbekannter Station.
     */
    public Optional<Measurement> getLatestMeasurement(String stationId) {
        requireStation(stationId);
        return repository.getLatestMeasurementForStation(stationId);
    }

    public List<Measurement> getMeasurements(String stationId, Instant from, Instant to,
                                             Integer limit, WarningLevel warningLevel) {
        requireStation(stationId);
        validateMeasurementParams(from, to, limit);

        List<Measurement> result = repository.getAllMeasurements().stream()
                .filter(m -> m.getStationId().equalsIgnoreCase(stationId))
                .filter(m -> from == null || !m.getTimestamp().isBefore(from))
                .filter(m -> to == null || !m.getTimestamp().isAfter(to))
                .filter(m -> warningLevel == null || m.getWarningLevel() == warningLevel)
                // Aelteste zuerst -> der 'limit'-Parameter schneidet die aeltesten ab
                .sorted(Comparator.comparing(Measurement::getTimestamp))
                .collect(Collectors.toList());

        if (limit != null && result.size() > limit) {
            result = result.subList(result.size() - limit, result.size());
        }
        return result;
    }

    /* ---------- Warnungen (Punkt 4) ---------- */

    /** Alarm = letzte Messung einer Station mit wirksamer Warnstufe WARNING oder CRITICAL (nicht veraltet). */
    public List<Measurement> getAlerts(WarningLevel warningLevel, String river) {
        return repository.getAllStations().stream()
                .filter(s -> river == null || s.getRiver().equalsIgnoreCase(river))
                .map(s -> repository.getLatestMeasurementForStation(s.getId()).orElse(null))
                .filter(m -> m != null)
                .filter(m -> {
                    WarningLevel level = effectiveWarningLevel(m);
                    return level == WarningLevel.WARNING || level == WarningLevel.CRITICAL;
                })
                .filter(m -> warningLevel == null || m.getWarningLevel() == warningLevel)
                .collect(Collectors.toList());
    }

    /* ---------- Statistik (Punkt 4) ---------- */

    public StationStatistics getStatistics(String stationId, Instant from, Instant to) {
        requireStation(stationId);
        validateMeasurementParams(from, to, null);

        List<Measurement> measurements = repository.getAllMeasurements().stream()
                .filter(m -> m.getStationId().equalsIgnoreCase(stationId))
                .filter(m -> from == null || !m.getTimestamp().isBefore(from))
                .filter(m -> to == null || !m.getTimestamp().isAfter(to))
                .collect(Collectors.toList());

        return StationStatistics.of(stationId, measurements);
    }

    /* ---------- Warnstufe (Punkt 3, auch vom Simulator genutzt) ---------- */

    /**
     * Serverseitige Berechnung der Warnstufe (Punkt 3):
     *   waterLevel <  warningWaterLevel      -> NORMAL
     *   waterLevel >= warningWaterLevel      -> WARNING
     *   waterLevel >= criticalWaterLevel     -> CRITICAL
     *   keine Station / keine Messung        -> UNKNOWN
     */
    public WarningLevel calculateWarningLevel(Station station, Double waterLevel) {
        if (station == null || waterLevel == null) {
            return WarningLevel.UNKNOWN;
        }
        if (waterLevel >= station.getCriticalWaterLevel()) {
            return WarningLevel.CRITICAL;
        }
        if (waterLevel >= station.getWarningWaterLevel()) {
            return WarningLevel.WARNING;
        }
        return WarningLevel.NORMAL;
    }

    public WarningLevel latestWarningLevel(String stationId) {
        return repository.getLatestMeasurementForStation(stationId)
                .map(this::effectiveWarningLevel)
                .orElse(WarningLevel.UNKNOWN);
    }

    /**
     * Wirksame Warnstufe einer Messung: die gespeicherte Stufe, ausser die Messung ist
     * veraltet (aelter als warning.max-age-seconds) oder hat keine Stufe -> UNKNOWN.
     */
    public WarningLevel effectiveWarningLevel(Measurement m) {
        if (m.getWarningLevel() == null || isOutdated(m)) {
            return WarningLevel.UNKNOWN;
        }
        return m.getWarningLevel();
    }

    /** Veraltet = strikt aelter als die erlaubte Dauer (genau an der Grenze noch gueltig). */
    public boolean isOutdated(Measurement m) {
        return m.getTimestamp().isBefore(clock.instant().minus(maxMeasurementAge));
    }

    /* ---------- Hilfsmethoden ---------- */

    private Station requireStation(String stationId) {
        return repository.getStationById(stationId)
                .orElseThrow(() -> new StationNotFoundException(stationId));
    }

    /** Validierung der Messungs-Parameter (Punkt 6). */
    private void validateMeasurementParams(Instant from, Instant to, Integer limit) {
        if (from != null && to != null && from.isAfter(to)) {
            throw new InvalidRequestException("Ungueltiger Zeitraum: 'from' liegt nach 'to'");
        }
        if (limit != null) {
            if (limit < 0) {
                throw new InvalidRequestException("Ungueltiges limit: darf nicht negativ sein");
            }
            if (limit > DataRepository.MAX_LIMIT) {
                throw new InvalidRequestException(
                        "Ungueltiges limit: maximal " + DataRepository.MAX_LIMIT + " erlaubt");
            }
        }
    }
}
