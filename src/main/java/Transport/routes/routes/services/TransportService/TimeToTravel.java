package Transport.routes.routes.services.TransportService;

import Transport.routes.routes.DTO.GeoPoint;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

@Service
public class TimeToTravel {

    private static final String OSRM_BASE_URL = "https://router.project-osrm.org";
    private static final double DEPOT_JITTER_DEG = 0.005; // Small offset near house cluster
    private static final Random RNG = new Random(42L);

    private final RestClient restClient;

    public TimeToTravel(RestClient.Builder restClientBuilder) {
        this.restClient = restClientBuilder
                .baseUrl(OSRM_BASE_URL)
                .build();
    }

    /**
     * Calls OSRM Table API to get real road travel times (in minutes).
     * Index 0 = depot, indices 1..n = houses.
     */
    public double[][] find_time_between_houses(List<GeoPoint> houses) {
        if (houses == null || houses.isEmpty()) {
            return new double[0][0];
        }

        GeoPoint depot = createDepotNearHouses(houses);

        List<GeoPoint> nodes = new ArrayList<>(houses.size() + 1);
        nodes.add(depot);
        nodes.addAll(houses);

        // OSRM expects coordinates in "lon,lat" order separated by ";"
        String coordinates = nodes.stream()
                .map(p -> p.getLon() + "," + p.getLat()) // Adjust getters if needed
                .collect(Collectors.joining(";"));

        OsrmTableResponse response = restClient.get()
                .uri("/table/v1/driving/{coords}?annotations=duration", coordinates)
                .header("Accept-Encoding", "identity")
                .retrieve()
                .body(OsrmTableResponse.class);


        if (response == null || response.durations() == null) {
            throw new IllegalStateException("Failed to fetch travel time matrix from routing API");
        }

        int size = nodes.size();
        double[][] timeMatrixMinutes = new double[size][size];

        for (int i = 0; i < size; i++) {
            for (int j = 0; j < size; j++) {
                double seconds = response.durations().get(i).get(j);
                timeMatrixMinutes[i][j] = seconds / 60.0;
            }
        }

        return timeMatrixMinutes;
    }

    public GeoPoint createDepotNearHouses(List<GeoPoint> houses) {
        double sumLat = 0.0;
        double sumLon = 0.0;

        for (GeoPoint house : houses) {
            sumLat += house.getLat();
            sumLon += house.getLon();
        }

        double centerLat = sumLat / houses.size();
        double centerLon = sumLon / houses.size();

        double depotLat = centerLat + (RNG.nextDouble() - 0.5) * DEPOT_JITTER_DEG;
        double depotLon = centerLon + (RNG.nextDouble() - 0.5) * DEPOT_JITTER_DEG;

        return new GeoPoint(depotLat, depotLon);
    }

    public record OsrmTableResponse(
            @JsonProperty("code") String code,
            @JsonProperty("durations") List<List<Double>> durations
    ) {}
}