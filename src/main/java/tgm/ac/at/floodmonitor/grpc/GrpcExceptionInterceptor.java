package tgm.ac.at.floodmonitor.grpc;

import io.grpc.ForwardingServerCallListener;
import io.grpc.Metadata;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tgm.ac.at.floodmonitor.exception.InvalidRequestException;
import tgm.ac.at.floodmonitor.exception.MeasurementNotFoundException;
import tgm.ac.at.floodmonitor.exception.StationNotFoundException;

/**
 * Zentrale Fehlerbehandlung fuer gRPC, das Gegenstueck zum GlobalExceptionHandler bei REST.
 * Die RPC-Methoden werfen nur Domaenen-Exceptions, hier werden sie zu gRPC-Statuscodes.
 * Nach aussen geht nur eine kurze Beschreibung, nie ein Stacktrace.
 */
@Component
public class GrpcExceptionInterceptor implements ServerInterceptor {

    private static final Logger log = LoggerFactory.getLogger(GrpcExceptionInterceptor.class);

    @Override
    public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(
            ServerCall<ReqT, RespT> call, Metadata headers, ServerCallHandler<ReqT, RespT> next) {

        ServerCall.Listener<ReqT> delegate = next.startCall(call, headers);
        return new ForwardingServerCallListener.SimpleForwardingServerCallListener<>(delegate) {
            // Die RPC-Methode laeuft bei Unary und Server-Streaming in onHalfClose
            @Override
            public void onHalfClose() {
                try {
                    super.onHalfClose();
                } catch (RuntimeException e) {
                    closeWithError(call, e);
                }
            }

            @Override
            public void onMessage(ReqT message) {
                try {
                    super.onMessage(message);
                } catch (RuntimeException e) {
                    closeWithError(call, e);
                }
            }
        };
    }

    private static void closeWithError(ServerCall<?, ?> call, RuntimeException e) {
        Status status = toStatus(e);
        try {
            call.close(status, new Metadata());
        } catch (IllegalStateException alreadyClosed) {
            // Aufruf war schon beendet, z. B. vom Client abgebrochen: nichts mehr zu senden
        }
    }

    /** Wiederverwendbare Zuordnung Exception -> gRPC-Status. */
    public static Status toStatus(Throwable e) {
        if (e instanceof StatusRuntimeException sre) {
            return sre.getStatus();
        }
        if (e instanceof StationNotFoundException || e instanceof MeasurementNotFoundException) {
            return Status.NOT_FOUND.withDescription(e.getMessage());
        }
        if (e instanceof InvalidRequestException) {
            return Status.INVALID_ARGUMENT.withDescription(e.getMessage());
        }
        log.error("Unerwarteter Fehler in einem gRPC-Aufruf", e); // Details nur ins Server-Log
        return Status.INTERNAL.withDescription("Interner Serverfehler");
    }
}
