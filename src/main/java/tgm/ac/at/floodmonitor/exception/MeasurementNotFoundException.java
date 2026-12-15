package tgm.ac.at.floodmonitor.exception;

/** Station existiert, hat aber (noch) keine Messung. gRPC: NOT_FOUND. */
public class MeasurementNotFoundException extends RuntimeException {
    public MeasurementNotFoundException(String stationId) {
        super("Fuer Station " + stationId + " liegt keine Messung vor");
    }
}
