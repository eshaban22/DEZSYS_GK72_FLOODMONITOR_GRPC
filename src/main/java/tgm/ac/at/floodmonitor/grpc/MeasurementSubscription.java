package tgm.ac.at.floodmonitor.grpc;

import io.grpc.Status;
import io.grpc.stub.ServerCallStreamObserver;
import tgm.ac.at.floodmonitor.model.Measurement;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Ein laufendes Abo (SubscribeMeasurements) eines Clients.
 *
 * - Bekommt jede neu gespeicherte Messung vom Repository (accept) und filtert sie.
 * - Puffer ist begrenzt: Ist er voll, weil der Client zu langsam liest, endet das Abo mit
 *   RESOURCE_EXHAUSTED statt den Speicher volllaufen zu lassen.
 * - Gesendet wird nur, wenn gRPC "bereit" meldet (Flusskontrolle von HTTP/2).
 * - Alle Zugriffe auf den Observer laufen ueber synchronized, also nie zwei Threads gleichzeitig.
 * - Nach Abbruch, Deadline oder Fehler ist closed=true: kein onNext mehr, Abo wird abgemeldet.
 */
final class MeasurementSubscription implements Consumer<Measurement> {

    private final ServerCallStreamObserver<tgm.ac.at.floodmonitor.grpc.v1.Measurement> observer;
    private final Predicate<Measurement> filter;
    private final BlockingQueue<Measurement> queue;
    private final Consumer<MeasurementSubscription> unregister;
    private boolean closed; // geschuetzt durch synchronized(this)

    MeasurementSubscription(ServerCallStreamObserver<tgm.ac.at.floodmonitor.grpc.v1.Measurement> observer,
                            Predicate<Measurement> filter, int capacity,
                            Consumer<MeasurementSubscription> unregister) {
        this.observer = observer;
        this.filter = filter;
        this.queue = new ArrayBlockingQueue<>(capacity);
        this.unregister = unregister;
        // Abbruch durch den Client und abgelaufene Deadline kommen beide hier an
        observer.setOnCancelHandler(this::onCancel);
        // HTTP/2 meldet wieder Platz -> gepufferte Messungen nachsenden
        observer.setOnReadyHandler(this::drain);
    }

    /** Wird vom Simulator-Thread fuer jede neue Messung aufgerufen; blockiert nie. */
    @Override
    public void accept(Measurement m) {
        if (!filter.test(m)) {
            return;
        }
        if (!queue.offer(m)) {
            fail(Status.RESOURCE_EXHAUSTED.withDescription(
                    "Client liest zu langsam, Puffer voll: Abo wurde beendet"));
            return;
        }
        drain();
    }

    private synchronized void drain() {
        while (!closed && observer.isReady()) {
            Measurement next = queue.poll();
            if (next == null) {
                return;
            }
            try {
                observer.onNext(GrpcMapper.toProto(next));
            } catch (RuntimeException e) {
                closed = true; // Verbindung kaputt: nichts mehr senden
                queue.clear();
                unregister.accept(this);
                return;
            }
        }
    }

    private synchronized void fail(Status status) {
        if (closed) {
            return;
        }
        closed = true;
        queue.clear();
        unregister.accept(this);
        observer.onError(status.asRuntimeException()); // genau ein Abschluss, danach nichts mehr
    }

    private void onCancel() {
        synchronized (this) {
            if (closed) {
                return; // schon durch fail() oder einen Sendefehler abgemeldet
            }
            closed = true;
            queue.clear();
        }
        unregister.accept(this);
    }
}
