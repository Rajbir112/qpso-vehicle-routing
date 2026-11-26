package Transport.routes.routes.services.TransportService;

import Transport.routes.routes.DTO.GeoPoint;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@Service
public class TimeToTravel {

    private static final String OSRM_BASE_URL = "https://router.project-osrm.org";
    private static final double DEPOT_JITTER_DEG = 0.005; // Small offset near house cluster
    private static final long DEPOT_SEED = 42L;

    private final RestClient restClient;

    public record TravelMatrixResult(
            double[][] travelTimeMatrixMinutes,
            Map<String, Integer> houseIdToMatrixIndex
    ) {}

    public record OsrmTableResponse(
            @JsonProperty("code") String code,
            @JsonProperty("durations") List<List<Double>> durations
    ) {}

    public static class TravelTimeFetchException extends RuntimeException {
        private final boolean failed = true;
        private final String osrmCode;
        private final String failureReason;

        public TravelTimeFetchException(String failureReason, String osrmCode, Throwable cause) {
            super(buildMessage(failureReason, osrmCode), cause);
            this.failureReason = failureReason;
            this.osrmCode = osrmCode;
        }

        public TravelTimeFetchException(String failureReason, String osrmCode) {
            this(failureReason, osrmCode, null);
        }

        private static String buildMessage(String failureReason, String osrmCode) {
            if (osrmCode != null && !osrmCode.isBlank()) {
                return "Time-to-travel lookup FAILED [osrmCode=" + osrmCode + "]: " + failureReason;
            }
            return "Time-to-travel lookup FAILED: " + failureReason;
        }

        public boolean isFailed() {
            return failed;
        }

        public String getOsrmCode() {
            return osrmCode;
        }

        public String getFailureReason() {
            return failureReason;
        }
    }

    public TimeToTravel(RestClient.Builder restClientBuilder) {
        this.restClient = restClientBuilder
                .baseUrl(OSRM_BASE_URL)
                .build();
    }

    /**
     * Calls OSRM Table API to get road travel times (in minutes) and builds
     * the houseId -> matrix index lookup dictionary (index 0 = depot, 1..N = houses).
     * Throws {@link TravelTimeFetchException} with failure details if lookup fails.
     */
    public TravelMatrixResult findTimeBetweenHouses(Map<String, GeoPoint> housesById) {
        Objects.requireNonNull(housesById, "housesById must not be null");

        if (housesById.isEmpty()) {
            return new TravelMatrixResult(new double[0][0], Map.of());
        }

        List<GeoPoint> housePoints = new ArrayList<>(housesById.size());
        Map<String, Integer> houseIdToMatrixIndex = new LinkedHashMap<>();

        int matrixIndex = 1; // 0 is reserved for depot
        for (Map.Entry<String, GeoPoint> entry : housesById.entrySet()) {
            String houseId = entry.getKey();
            GeoPoint point = entry.getValue();

            if (houseId == null || houseId.isBlank()) {
                throw new TravelTimeFetchException("House ID must not be null or blank", null);
            }
            if (point == null) {
                throw new TravelTimeFetchException("Missing GeoPoint coordinate for house ID: " + houseId, null);
            }
            if (houseIdToMatrixIndex.putIfAbsent(houseId, matrixIndex) != null) {
                throw new TravelTimeFetchException("Duplicate house ID encountered: " + houseId, null);
            }

            housePoints.add(point);
            matrixIndex++;
        }

        GeoPoint depot = createDepotNearHouses(housePoints);

        List<GeoPoint> nodes = new ArrayList<>(housePoints.size() + 1);
        nodes.add(depot);
        nodes.addAll(housePoints);

        // OSRM expects coordinates in "lon,lat" order separated by ";"
        String coordinates = nodes.stream()
                .map(p -> p.getLon() + "," + p.getLat())
                .collect(Collectors.joining(";"));

        OsrmTableResponse response;
        try {
            response = restClient.get()
                    .uri("/table/v1/driving/{coords}?annotations=duration", coordinates)
                    .header("Accept-Encoding", "identity")
                    .retrieve()
                    .body(OsrmTableResponse.class);
        } catch (RestClientException ex) {
            throw new TravelTimeFetchException(
                    "HTTP/routing request failed while contacting OSRM: " + ex.getMessage(),
                    null,
                    ex
            );
        } catch (Exception ex) {
            throw new TravelTimeFetchException(
                    "Unexpected error while fetching or parsing OSRM response: " + ex.getMessage(),
                    null,
                    ex
            );
        }

        if (response == null) {
            throw new TravelTimeFetchException("Empty response body received from OSRM", null);
        }

        if (!"Ok".equalsIgnoreCase(response.code())) {
            throw new TravelTimeFetchException(
                    "OSRM returned an unsuccessful status code",
                    response.code()
            );
        }

        int size = nodes.size();
        List<List<Double>> durations = response.durations();
        if (durations == null || durations.size() != size) {
            throw new TravelTimeFetchException(
                    "OSRM durations matrix is missing or has unexpected row count",
                    response.code()
            );
        }

        double[][] timeMatrixMinutes = new double[size][size];

        for (int i = 0; i < size; i++) {
            List<Double> row = durations.get(i);
            if (row == null || row.size() != size) {
                throw new TravelTimeFetchException(
                        "OSRM durations row " + i + " is null or has unexpected column count",
                        response.code()
                );
            }

            for (int j = 0; j < size; j++) {
                Double rawSeconds = row.get(j);
                if (rawSeconds == null || !Double.isFinite(rawSeconds) || rawSeconds < 0.0) {
                    throw new TravelTimeFetchException(
                            "Invalid or unreachable travel duration at [" + i + "][" + j + "]: " + rawSeconds,
                            response.code()
                    );
                }
                timeMatrixMinutes[i][j] = rawSeconds / 60.0;
            }
        }

        return new TravelMatrixResult(timeMatrixMinutes, Map.copyOf(houseIdToMatrixIndex));
    }

    public GeoPoint createDepotNearHouses(List<GeoPoint> houses) {
        Objects.requireNonNull(houses, "houses must not be null");
        if (houses.isEmpty()) {
            throw new IllegalArgumentException("Cannot create depot from an empty house list");
        }

        Random rng = new Random(DEPOT_SEED);
        double sumLat = 0.0;
        double sumLon = 0.0;

        for (GeoPoint house : houses) {
            sumLat += house.getLat();
            sumLon += house.getLon();
        }

        double centerLat = sumLat / houses.size();
        double centerLon = sumLon / houses.size();

        double depotLat = centerLat + (rng.nextDouble() - 0.5) * DEPOT_JITTER_DEG;
        double depotLon = centerLon + (rng.nextDouble() - 0.5) * DEPOT_JITTER_DEG;

        return new GeoPoint(depotLat, depotLon);
    }
}