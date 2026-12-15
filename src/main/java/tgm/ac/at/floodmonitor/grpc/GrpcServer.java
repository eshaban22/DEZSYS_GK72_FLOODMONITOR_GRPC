package tgm.ac.at.floodmonitor.grpc;

import io.grpc.Server;
import io.grpc.ServerBuilder;
import io.grpc.ServerInterceptors;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

/**
 * Startet den gRPC-Server zusammen mit der Spring-App und stoppt ihn beim Beenden.
 * Spring verwaltet nur den Lebenszyklus, gRPC selbst braucht Spring nicht
 * (gleiches Prinzip wie HelloWorldServer in Michelers Vorlage).
 */
@Component
public class GrpcServer {

    private static final Logger log = LoggerFactory.getLogger(GrpcServer.class);

    private final Server server;

    public GrpcServer(@Value("${grpc.port:9090}") int port, FloodMonitorGrpcService service,
                      GrpcExceptionInterceptor exceptionInterceptor) {
        this.server = ServerBuilder.forPort(port)
                // Interceptor um den Service: alle Exceptions werden zentral zu gRPC-Statuscodes
                .addService(ServerInterceptors.intercept(service, exceptionInterceptor))
                .build();
    }

    @PostConstruct
    public void start() throws IOException {
        server.start();
        log.info("gRPC-Server laeuft auf Port {}", server.getPort());
    }

    @PreDestroy
    public void stop() throws InterruptedException {
        // erst laufende Aufrufe sauber beenden lassen, dann hart abbrechen
        server.shutdown();
        if (!server.awaitTermination(5, TimeUnit.SECONDS)) {
            server.shutdownNow();
        }
    }

    /** Tatsaechlicher Port, wichtig wenn grpc.port=0 (Zufallsport in Tests). */
    public int getPort() {
        return server.getPort();
    }
}
