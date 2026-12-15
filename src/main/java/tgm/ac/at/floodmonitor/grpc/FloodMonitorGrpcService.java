package tgm.ac.at.floodmonitor.grpc;

import io.grpc.stub.ServerCallStreamObserver;
import io.grpc.stub.StreamObserver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tgm.ac.at.floodmonitor.exception.InvalidRequestException;
import tgm.ac.at.floodmonitor.exception.MeasurementNotFoundException;
import tgm.ac.at.floodmonitor.grpc.v1.*;
import tgm.ac.at.floodmonitor.model.WarningLevel;
import tgm.ac.at.floodmonitor.repository.DataRepository;
import tgm.ac.at.floodmonitor.service.FloodMonitorService;

import java.time.Clock;
import java.time.Instant;
import java.util.List;

/**
 * gRPC-Schnittstelle des Flood Monitors ("Kellner" fuer gRPC-Clients).
 *
 * Wie der REST-Controller enthaelt diese Klasse keine Fachlogik: Sie liest die Anfrage,
 * prueft Pflichtfelder, ruft den FloodMonitorService ("Koch") und wandelt das Ergebnis
 * mit dem GrpcMapper um. Fehler werden als Exception geworfen und im
 * GrpcExceptionInterceptor zentral zu gRPC-Statuscodes.
 */
@Component
public class FloodMonitorGrpcService extends FloodMonitorServiceGrpc.FloodMonitorServiceImplBase {

    private static final Logger log = LoggerFactory.getLogger(FloodMonitorGrpcService.class);

    /** Wird verwendet, wenn der Client kein limit mitschickt. */
    public static final int DEFAULT_LIMIT = 100;

    private final FloodMonitorService service;
    private final DataRepository repository;
    private final int queueCapacity;
    private final Clock clock;

    public FloodMonitorGrpcService(FloodMonitorService service, DataRepository repository, Clock clock,
                                   @Value("${subscription.queue-capacity:100}") int queueCapacity) {
        this.service = service;
        this.repository = repository;
        this.clock = clock;
        this.queueCapacity = queueCapacity;
    }

    // ---------- Unary ----------

    @Override
    public void listStations(ListStationsRequest req, StreamObserver<ListStationsResponse> out) {
        String river = blankToNull(req.getRiver());
        Boolean isActive = req.hasIsActive() ? req.getIsActive() : null; // weggelassen != false
        WarningLevel level = GrpcMapper.toDomainFilter(req.getWarningLevel());

        ListStationsResponse.Builder res = ListStationsResponse.newBuilder();
        service.getStations(river, isActive, level).forEach(s -> res.addStations(GrpcMapper.toProto(s)));
        out.onNext(res.build());
        out.onCompleted();
    }

    @Override
    public void getStation(GetStationRequest req, StreamObserver<Station> out) {
        out.onNext(GrpcMapper.toProto(service.getStation(requireStationId(req.getStationId()))));
        out.onCompleted();
    }

    @Override
    public void getLatestMeasurement(GetLatestMeasurementRequest req, StreamObserver<Measurement> out) {
        String id = requireStationId(req.getStationId());
        var latest = service.getLatestMeasurement(id).orElseThrow(() -> new MeasurementNotFoundException(id));
        out.onNext(GrpcMapper.toProto(latest));
        out.onCompleted();
    }

    @Override
    public void listMeasurements(ListMeasurementsRequest req, StreamObserver<ListMeasurementsResponse> out) {
        String id = requireStationId(req.getStationId());
        Instant from = req.hasFromTime() ? GrpcMapper.toInstant(req.getFromTime()) : null;
        Instant to = req.hasToTime() ? GrpcMapper.toInstant(req.getToTime()) : null;
        int limit = req.hasLimit() ? req.getLimit() : DEFAULT_LIMIT;
        if (limit < 1 || limit > DataRepository.MAX_LIMIT) {
            throw new InvalidRequestException(
                    "Ungueltiges limit: erlaubt ist 1 bis " + DataRepository.MAX_LIMIT);
        }
        WarningLevel level = GrpcMapper.toDomainFilter(req.getWarningLevel());

        ListMeasurementsResponse.Builder res = ListMeasurementsResponse.newBuilder();
        service.getMeasurements(id, from, to, limit, level).forEach(m -> res.addMeasurements(GrpcMapper.toProto(m)));
        out.onNext(res.build());
        out.onCompleted();
    }

    @Override
    public void listAlerts(ListAlertsRequest req, StreamObserver<ListAlertsResponse> out) {
        WarningLevel level = GrpcMapper.toDomainFilter(req.getWarningLevel());
        if (level == WarningLevel.NORMAL || level == WarningLevel.UNKNOWN) {
            throw new InvalidRequestException("Alarme gibt es nur fuer WARNING oder CRITICAL");
        }
        ListAlertsResponse.Builder res = ListAlertsResponse.newBuilder()
                .setGeneratedAt(GrpcMapper.toTimestamp(clock.instant())); // v1.1
        List<tgm.ac.at.floodmonitor.model.Measurement> alerts = service.getAlerts(level, blankToNull(req.getRiver()));
        alerts.forEach(m -> res.addAlerts(GrpcMapper.toProto(m)));
        out.onNext(res.build());
        out.onCompleted();
    }

    // ---------- Server-Streaming ----------

    @Override
    public void subscribeMeasurements(SubscribeMeasurementsRequest req, StreamObserver<Measurement> out) {
        // 1. Zuerst pruefen: Fehler gehen ueber den Interceptor, bevor irgendetwas gesendet wird
        String id = requireStationId(req.getStationId());
        service.getStation(id); // NOT_FOUND bei unbekannter Station
        WarningLevel level = GrpcMapper.toDomainFilter(req.getWarningLevel());

        // 2. Abo anmelden: ab jetzt kommen nur neue Messungen, keine alten werden wiederholt
        var subscription = new MeasurementSubscription(
                (ServerCallStreamObserver<Measurement>) out,
                m -> m.getStationId().equalsIgnoreCase(id) && (level == null || m.getWarningLevel() == level),
                queueCapacity,
                sub -> {
                    repository.removeListener(sub);
                    log.info("Abo fuer {} beendet, aktive Abos: {}", id, repository.getListenerCount());
                });
        repository.addListener(subscription);
        log.info("Abo fuer {} gestartet, aktive Abos: {}", id, repository.getListenerCount());
        // Kein onCompleted: der Stream laeuft, bis der Client abbricht oder die Deadline ablaeuft
    }

    // ---------- Hilfsmethoden ----------

    private static String requireStationId(String stationId) {
        if (stationId == null || stationId.isBlank()) {
            throw new InvalidRequestException("station_id fehlt");
        }
        return stationId;
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }
}
