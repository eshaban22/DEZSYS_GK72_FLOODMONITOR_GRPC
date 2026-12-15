package tgm.ac.at.floodmonitor.grpc;

import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.Server;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.ServerInterceptors;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.stub.ClientCallStreamObserver;
import io.grpc.stub.ClientResponseObserver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import tgm.ac.at.floodmonitor.grpc.v1.*;
import tgm.ac.at.floodmonitor.model.StationStatus;
import tgm.ac.at.floodmonitor.repository.DataRepository;
import tgm.ac.at.floodmonitor.service.FloodMonitorService;
import tgm.ac.at.floodmonitor.service.SimulationsService;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

/**
 * gRPC-Integrationstests ueber die generierten Stubs.
 * Server und Channel laufen "in-process" (im selben JVM, ohne Netzwerk), aber mit dem
 * echten Service, Interceptor, Mapper und Repository. Jeder Test bekommt frische Daten,
 * eine steuerbare Uhr und keinen automatischen Simulator.
 *
 * Seed-Daten: ST-001 letzte Messung 318.4 cm (WARNING), ST-002 490.0 cm (CRITICAL),
 * je 6 Messungen im Abstand von 10 Minuten; ST-003 ist inaktiv und hat keine Messungen.
 */
class FloodMonitorGrpcTest {

    private static final Duration MAX_AGE = Duration.ofMinutes(15);
    private static final int QUEUE_CAPACITY = 5;

    private DataRepository repository;
    private FloodMonitorService service;
    private SimulationsService simulator;
    private MutableClock clock;
    private Server server;
    private ManagedChannel channel;
    private FloodMonitorServiceGrpc.FloodMonitorServiceBlockingStub blockingStub;
    private FloodMonitorServiceGrpc.FloodMonitorServiceStub asyncStub;
    /** Zeitpunkt der letzten Seed-Messung. */
    private Instant seedEnd;

    @BeforeEach
    void setUp() throws IOException {
        repository = new DataRepository();
        clock = new MutableClock(Instant.now());
        service = new FloodMonitorService(repository, clock, MAX_AGE.getSeconds());
        simulator = new SimulationsService(repository, service, clock);
        simulator.run(null); // Warnstufen der Seed-Messungen berechnen, wie beim App-Start
        seedEnd = repository.getLatestMeasurementForStation("ST-001").orElseThrow().getTimestamp();

        String name = InProcessServerBuilder.generateName();
        server = InProcessServerBuilder.forName(name)
                .addService(ServerInterceptors.intercept(
                        new FloodMonitorGrpcService(service, repository, clock, QUEUE_CAPACITY),
                        new GrpcExceptionInterceptor()))
                .build()
                .start();
        channel = InProcessChannelBuilder.forName(name).build();
        blockingStub = FloodMonitorServiceGrpc.newBlockingStub(channel);
        asyncStub = FloodMonitorServiceGrpc.newStub(channel);
    }

    @AfterEach
    void tearDown() {
        channel.shutdownNow();
        server.shutdownNow();
    }

    /** Jeder Unary-Aufruf bekommt eine endliche Deadline. */
    private FloodMonitorServiceGrpc.FloodMonitorServiceBlockingStub stub() {
        return blockingStub.withDeadlineAfter(5, TimeUnit.SECONDS);
    }

    // ================= Stationen =================

    @Test
    void listStations_returnsAllStations() {
        ListStationsResponse res = stub().listStations(ListStationsRequest.getDefaultInstance());
        assertEquals(List.of("ST-001", "ST-002", "ST-003"),
                res.getStationsList().stream().map(Station::getId).toList());
    }

    @Test
    void getStation_existing_returnsStation() {
        Station s = stub().getStation(GetStationRequest.newBuilder().setStationId("ST-001").build());
        assertEquals("Station Wien Donau", s.getName());
        assertEquals("Donau", s.getRiver());
        assertEquals(300.0, s.getWarningWaterLevel());
        assertEquals(48.2082, s.getLocation().getLatitude());
        assertTrue(s.getIsActive());
    }

    @Test
    void getStation_unknown_returnsNotFound() {
        assertStatus(Status.Code.NOT_FOUND,
                () -> stub().getStation(GetStationRequest.newBuilder().setStationId("ST-999").build()));
    }

    @Test
    void getStation_missingId_returnsInvalidArgument() {
        assertStatus(Status.Code.INVALID_ARGUMENT,
                () -> stub().getStation(GetStationRequest.getDefaultInstance()));
    }

    @Test
    void listStations_omittedIsActiveDiffersFromFalse() {
        ListStationsRequest omitted = ListStationsRequest.getDefaultInstance();
        ListStationsRequest onlyInactive = ListStationsRequest.newBuilder().setIsActive(false).build();
        ListStationsRequest onlyActive = ListStationsRequest.newBuilder().setIsActive(true).build();

        assertFalse(omitted.hasIsActive());
        assertTrue(onlyInactive.hasIsActive()); // false ist gesetzt, obwohl es der Standardwert ist
        assertEquals(3, stub().listStations(omitted).getStationsCount());
        assertEquals(List.of("ST-003"), ids(stub().listStations(onlyInactive).getStationsList()));
        assertEquals(List.of("ST-001", "ST-002"), ids(stub().listStations(onlyActive).getStationsList()));
    }

    @Test
    void listStations_filtersByRiverAndWarningLevel() {
        assertEquals(List.of("ST-003"), ids(stub().listStations(
                ListStationsRequest.newBuilder().setRiver("Inn").build()).getStationsList()));
        assertEquals(List.of("ST-002"), ids(stub().listStations(
                ListStationsRequest.newBuilder().setWarningLevel(WarningLevel.WARNING_LEVEL_CRITICAL).build())
                .getStationsList()));
    }

    // ================= Messungen =================

    @Test
    void getLatestMeasurement_returnsNewestMeasurement() {
        Measurement m = stub().getLatestMeasurement(
                GetLatestMeasurementRequest.newBuilder().setStationId("ST-001").build());
        assertEquals(318.4, m.getWaterLevel());
        assertEquals(WarningLevel.WARNING_LEVEL_WARNING, m.getWarningLevel());
        assertEquals(StationStatus.ONLINE, GrpcMapper.toDomain(m.getStatus()));
        assertEquals(seedEnd, GrpcMapper.toInstant(m.getTimestamp()));
    }

    @Test
    void getLatestMeasurement_stationWithoutMeasurements_returnsNotFound() {
        assertStatus(Status.Code.NOT_FOUND, () -> stub().getLatestMeasurement(
                GetLatestMeasurementRequest.newBuilder().setStationId("ST-003").build()));
    }

    @Test
    void listMeasurements_filtersByTimePeriod() {
        ListMeasurementsResponse res = stub().listMeasurements(ListMeasurementsRequest.newBuilder()
                .setStationId("ST-001")
                .setFromTime(GrpcMapper.toTimestamp(seedEnd.minus(Duration.ofMinutes(25))))
                .setToTime(GrpcMapper.toTimestamp(seedEnd.minus(Duration.ofMinutes(5))))
                .build());
        // Seeds liegen bei -50, -40, -30, -20, -10, 0 Minuten -> im Fenster nur -20 und -10
        assertEquals(2, res.getMeasurementsCount());
        for (Measurement m : res.getMeasurementsList()) {
            Instant t = GrpcMapper.toInstant(m.getTimestamp());
            assertFalse(t.isBefore(seedEnd.minus(Duration.ofMinutes(25))));
            assertFalse(t.isAfter(seedEnd.minus(Duration.ofMinutes(5))));
        }
    }

    @Test
    void listMeasurements_fromAfterTo_returnsInvalidArgument() {
        assertStatus(Status.Code.INVALID_ARGUMENT, () -> stub().listMeasurements(ListMeasurementsRequest.newBuilder()
                .setStationId("ST-001")
                .setFromTime(GrpcMapper.toTimestamp(seedEnd))
                .setToTime(GrpcMapper.toTimestamp(seedEnd.minus(Duration.ofHours(1))))
                .build()));
    }

    @Test
    void listMeasurements_defaultLimitAndRange() {
        for (int i = 1; i <= 150; i++) {
            repository.addMeasurement(measurement("ST-001", 250.0, tgm.ac.at.floodmonitor.model.WarningLevel.NORMAL,
                    seedEnd.plusSeconds(i)));
        }
        ListMeasurementsRequest.Builder req = ListMeasurementsRequest.newBuilder().setStationId("ST-001");

        // ohne limit: Standardwert 100 (156 Messungen vorhanden)
        assertEquals(FloodMonitorGrpcService.DEFAULT_LIMIT, stub().listMeasurements(req.build()).getMeasurementsCount());
        // explizites limit: die neuesten n
        ListMeasurementsResponse five = stub().listMeasurements(req.setLimit(5).build());
        assertEquals(5, five.getMeasurementsCount());
        assertEquals(seedEnd.plusSeconds(150), GrpcMapper.toInstant(five.getMeasurements(4).getTimestamp()));
        // ausserhalb von 1..1000
        assertStatus(Status.Code.INVALID_ARGUMENT, () -> stub().listMeasurements(req.setLimit(0).build()));
        assertStatus(Status.Code.INVALID_ARGUMENT, () -> stub().listMeasurements(req.setLimit(1001).build()));
        assertStatus(Status.Code.INVALID_ARGUMENT, () -> stub().listMeasurements(req.setLimit(-1).build()));
    }

    @Test
    void listMeasurements_noMatch_returnsEmptyList() {
        assertEquals(0, stub().listMeasurements(
                ListMeasurementsRequest.newBuilder().setStationId("ST-003").build()).getMeasurementsCount());
        assertEquals(0, stub().listMeasurements(ListMeasurementsRequest.newBuilder()
                .setStationId("ST-001").setWarningLevel(WarningLevel.WARNING_LEVEL_CRITICAL).build())
                .getMeasurementsCount());
    }

    // ================= Warnstufen und Alarme =================

    @Test
    void warningLevel_boundaries() {
        var st001 = repository.getStationById("ST-001").orElseThrow(); // Grenzen 300 / 500 cm
        assertEquals(tgm.ac.at.floodmonitor.model.WarningLevel.NORMAL, service.calculateWarningLevel(st001, 299.9));
        assertEquals(tgm.ac.at.floodmonitor.model.WarningLevel.WARNING, service.calculateWarningLevel(st001, 300.0));
        assertEquals(tgm.ac.at.floodmonitor.model.WarningLevel.WARNING, service.calculateWarningLevel(st001, 499.9));
        assertEquals(tgm.ac.at.floodmonitor.model.WarningLevel.CRITICAL, service.calculateWarningLevel(st001, 500.0));
        assertEquals(tgm.ac.at.floodmonitor.model.WarningLevel.UNKNOWN, service.calculateWarningLevel(st001, null));
    }

    @Test
    void listAlerts_returnsWarningAndCriticalWithFilters() {
        assertEquals(List.of("ST-001", "ST-002"), alertIds(ListAlertsRequest.getDefaultInstance()));
        assertEquals(List.of("ST-002"), alertIds(ListAlertsRequest.newBuilder()
                .setWarningLevel(WarningLevel.WARNING_LEVEL_CRITICAL).build()));
        assertEquals(List.of(), alertIds(ListAlertsRequest.newBuilder().setRiver("Inn").build()));
        assertStatus(Status.Code.INVALID_ARGUMENT, () -> stub().listAlerts(ListAlertsRequest.newBuilder()
                .setWarningLevel(WarningLevel.WARNING_LEVEL_NORMAL).build()));
        // v1.1: neues Feld generated_at
        assertEquals(clock.instant(), GrpcMapper.toInstant(
                stub().listAlerts(ListAlertsRequest.getDefaultInstance()).getGeneratedAt()));
    }

    @Test
    void outdatedMeasurement_becomesUnknownAndIsNoAlert() {
        clock.set(seedEnd.plus(MAX_AGE)); // genau an der Grenze: noch gueltig
        assertEquals(2, stub().listAlerts(ListAlertsRequest.getDefaultInstance()).getAlertsCount());

        clock.set(seedEnd.plus(MAX_AGE).plusSeconds(1)); // eine Sekunde zu alt
        assertEquals(0, stub().listAlerts(ListAlertsRequest.getDefaultInstance()).getAlertsCount());
        assertEquals(3, stub().listStations(ListStationsRequest.newBuilder()
                .setWarningLevel(WarningLevel.WARNING_LEVEL_UNKNOWN).build()).getStationsCount());
    }

    // ================= Server-Streaming =================

    @Test
    void subscribe_deliversNewMeasurementsOnly() throws Exception {
        Subscriber sub = subscribe(asyncStub, request("ST-001", WarningLevel.WARNING_LEVEL_UNSPECIFIED), false);

        for (double level : new double[]{401.0, 402.0, 403.0}) {
            repository.addMeasurement(measurement("ST-001", level,
                    tgm.ac.at.floodmonitor.model.WarningLevel.WARNING, clock.instant()));
        }
        // genau die 3 neuen, in Reihenfolge, keine Seed-Messung (318.4) wiederholt
        assertEquals(401.0, sub.next().getWaterLevel());
        assertEquals(402.0, sub.next().getWaterLevel());
        assertEquals(403.0, sub.next().getWaterLevel());
        assertNull(sub.received.poll(200, TimeUnit.MILLISECONDS));
        sub.call.cancel("Test fertig", null);
    }

    @Test
    void subscribe_excludesOtherStationsAndWarningLevels() throws Exception {
        Subscriber sub = subscribe(asyncStub, request("ST-001", WarningLevel.WARNING_LEVEL_CRITICAL), false);

        repository.addMeasurement(measurement("ST-002", 510.0, tgm.ac.at.floodmonitor.model.WarningLevel.CRITICAL, clock.instant()));
        repository.addMeasurement(measurement("ST-001", 250.0, tgm.ac.at.floodmonitor.model.WarningLevel.NORMAL, clock.instant()));
        repository.addMeasurement(measurement("ST-001", 520.0, tgm.ac.at.floodmonitor.model.WarningLevel.CRITICAL, clock.instant()));

        Measurement only = sub.next();
        assertEquals("ST-001", only.getStationId());
        assertEquals(520.0, only.getWaterLevel());
        assertNull(sub.received.poll(200, TimeUnit.MILLISECONDS));
        sub.call.cancel("Test fertig", null);
    }

    @Test
    void subscribe_receivesMeasurementsFromTheSingleSimulator() throws Exception {
        Subscriber sub = subscribe(asyncStub, request("ST-002", WarningLevel.WARNING_LEVEL_UNSPECIFIED), false);
        simulator.simulateOnce(); // ein Schritt fuer alle aktiven Stationen
        assertEquals("ST-002", sub.next().getStationId());
        assertNull(sub.received.poll(200, TimeUnit.MILLISECONDS)); // ST-001 gefiltert, ST-003 inaktiv
        sub.call.cancel("Test fertig", null);
    }

    @Test
    void subscribe_clientCancel_removesSubscription() throws Exception {
        Subscriber sub = subscribe(asyncStub, request("ST-001", WarningLevel.WARNING_LEVEL_UNSPECIFIED), false);
        assertEquals(1, repository.getListenerCount());

        sub.call.cancel("Client beendet das Abo", null);

        waitUntil(() -> repository.getListenerCount() == 0);
        assertEquals(Status.Code.CANCELLED, sub.done.get(2, TimeUnit.SECONDS).getCode());
    }

    @Test
    void subscribe_deadline_returnsDeadlineExceededAndCleansUp() throws Exception {
        Subscriber sub = subscribe(asyncStub.withDeadlineAfter(300, TimeUnit.MILLISECONDS),
                request("ST-001", WarningLevel.WARNING_LEVEL_UNSPECIFIED), false);

        assertEquals(Status.Code.DEADLINE_EXCEEDED, sub.done.get(3, TimeUnit.SECONDS).getCode());
        waitUntil(() -> repository.getListenerCount() == 0);
    }

    @Test
    void unary_deliberatelyDelayed_returnsDeadlineExceeded() throws Exception {
        // eigener Server, bei dem ein Test-Interceptor jede Anfrage 500 ms verzoegert
        String name = InProcessServerBuilder.generateName();
        ServerInterceptor slow = new ServerInterceptor() {
            @Override
            public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(
                    ServerCall<ReqT, RespT> call, Metadata headers, ServerCallHandler<ReqT, RespT> next) {
                try {
                    Thread.sleep(500);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return next.startCall(call, headers);
            }
        };
        Server slowServer = InProcessServerBuilder.forName(name)
                .addService(ServerInterceptors.intercept(
                        new FloodMonitorGrpcService(service, repository, clock, QUEUE_CAPACITY), slow))
                .build().start();
        ManagedChannel slowChannel = InProcessChannelBuilder.forName(name).build();
        try {
            var deadlineStub = FloodMonitorServiceGrpc.newBlockingStub(slowChannel)
                    .withDeadlineAfter(100, TimeUnit.MILLISECONDS);
            assertStatus(Status.Code.DEADLINE_EXCEEDED,
                    () -> deadlineStub.listStations(ListStationsRequest.getDefaultInstance()));
        } finally {
            slowChannel.shutdownNow();
            slowServer.shutdownNow();
        }
    }

    @Test
    void subscribe_slowClient_isTerminatedWithResourceExhausted() throws Exception {
        // Client fordert keine Nachrichten an -> Server darf nicht senden -> Puffer (5) laeuft voll
        Subscriber sub = subscribe(asyncStub, request("ST-001", WarningLevel.WARNING_LEVEL_UNSPECIFIED), true);
        for (int i = 0; i < QUEUE_CAPACITY + 1; i++) {
            repository.addMeasurement(measurement("ST-001", 300.0 + i,
                    tgm.ac.at.floodmonitor.model.WarningLevel.WARNING, clock.instant()));
        }
        assertEquals(Status.Code.RESOURCE_EXHAUSTED, sub.done.get(3, TimeUnit.SECONDS).getCode());
        assertEquals(0, repository.getListenerCount());
    }

    @Test
    void subscribe_unknownStation_failsBeforeStreaming() {
        assertStatus(Status.Code.NOT_FOUND, () -> stub()
                .subscribeMeasurements(request("ST-999", WarningLevel.WARNING_LEVEL_UNSPECIFIED)).hasNext());
        assertStatus(Status.Code.INVALID_ARGUMENT, () -> stub()
                .subscribeMeasurements(request("", WarningLevel.WARNING_LEVEL_UNSPECIFIED)).hasNext());
        assertEquals(0, repository.getListenerCount());
    }

    // ================= Mapping =================

    @Test
    void mapper_preservesTimestampsAndEnums() {
        Instant withNanos = Instant.parse("2026-12-01T09:41:12.123456789Z");
        assertEquals(withNanos, GrpcMapper.toInstant(GrpcMapper.toTimestamp(withNanos)));

        for (var level : tgm.ac.at.floodmonitor.model.WarningLevel.values()) {
            assertEquals(level, GrpcMapper.toDomainFilter(GrpcMapper.toProto(level)));
        }
        for (var status : StationStatus.values()) {
            assertEquals(status, GrpcMapper.toDomain(GrpcMapper.toProto(status)));
        }
        assertNull(GrpcMapper.toDomainFilter(WarningLevel.WARNING_LEVEL_UNSPECIFIED)); // 0 = kein Filter

        var domain = measurement("ST-002", 480.5, tgm.ac.at.floodmonitor.model.WarningLevel.CRITICAL, withNanos);
        Measurement proto = GrpcMapper.toProto(domain);
        assertEquals(withNanos, GrpcMapper.toInstant(proto.getTimestamp()));
        assertEquals(WarningLevel.WARNING_LEVEL_CRITICAL, proto.getWarningLevel());
        assertEquals(StationStatus.ONLINE, GrpcMapper.toDomain(proto.getStatus()));
        assertEquals(480.5, proto.getWaterLevel());
    }

    // ================= Hilfen =================

    private static void assertStatus(Status.Code expected, Executable call) {
        StatusRuntimeException e = assertThrows(StatusRuntimeException.class, call);
        assertEquals(expected, e.getStatus().getCode(), e.getStatus().getDescription());
    }

    private static List<String> ids(List<Station> stations) {
        return stations.stream().map(Station::getId).toList();
    }

    private List<String> alertIds(ListAlertsRequest req) {
        return stub().listAlerts(req).getAlertsList().stream().map(Measurement::getStationId).sorted().toList();
    }

    private static SubscribeMeasurementsRequest request(String stationId, WarningLevel level) {
        return SubscribeMeasurementsRequest.newBuilder().setStationId(stationId).setWarningLevel(level).build();
    }

    private static tgm.ac.at.floodmonitor.model.Measurement measurement(
            String stationId, double waterLevel, tgm.ac.at.floodmonitor.model.WarningLevel level, Instant time) {
        return new tgm.ac.at.floodmonitor.model.Measurement(stationId, time, waterLevel, waterLevel * 2.3,
                5.0, 14.0, 80, StationStatus.ONLINE, level);
    }

    /** Startet ein Abo und wartet, bis der Server es angemeldet hat. */
    private Subscriber subscribe(FloodMonitorServiceGrpc.FloodMonitorServiceStub stub,
                                 SubscribeMeasurementsRequest req, boolean neverRequest) {
        int before = repository.getListenerCount();
        Subscriber sub = new Subscriber(neverRequest);
        stub.subscribeMeasurements(req, sub);
        waitUntil(() -> repository.getListenerCount() == before + 1);
        return sub;
    }

    private static void waitUntil(BooleanSupplier condition) {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > end) {
                fail("Bedingung nicht rechtzeitig erfuellt");
            }
            Thread.onSpinWait();
        }
    }

    /** Client-Seite eines Abos: sammelt Nachrichten und den Endstatus. */
    private static final class Subscriber
            implements ClientResponseObserver<SubscribeMeasurementsRequest, Measurement> {
        final BlockingQueue<Measurement> received = new LinkedBlockingQueue<>();
        final CompletableFuture<Status> done = new CompletableFuture<>();
        final boolean neverRequest;
        ClientCallStreamObserver<SubscribeMeasurementsRequest> call;

        Subscriber(boolean neverRequest) {
            this.neverRequest = neverRequest;
        }

        @Override
        public void beforeStart(ClientCallStreamObserver<SubscribeMeasurementsRequest> requestStream) {
            this.call = requestStream;
            if (neverRequest) {
                requestStream.disableAutoRequestWithInitial(0);
            }
        }

        Measurement next() throws InterruptedException {
            Measurement m = received.poll(3, TimeUnit.SECONDS);
            assertNotNull(m, "keine Messung empfangen");
            return m;
        }

        @Override
        public void onNext(Measurement value) {
            received.add(value);
        }

        @Override
        public void onError(Throwable t) {
            done.complete(Status.fromThrowable(t));
        }

        @Override
        public void onCompleted() {
            done.complete(Status.OK);
        }
    }
}
