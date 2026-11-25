package Transport.routes.routes.services.TransportService;

import Transport.routes.routes.DTO.GeoPoint;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

@Service
public class FindPath{

    public TimeToTravel TimeToTravel = new TimeToTravel(RestClient.builder());

    public static void main(String[] args) {
        FindPath findPath = new FindPath();
        double[][] time = findPath.paths();

        for (double[] row : time) {
            for (double val : row) {
                System.out.printf("%7.2f ", val);
            }
            System.out.println();
        }
    }

    private static final int NUM_HOUSES = 30;
    private static final double DEFAULT_CENTER_LAT = 28.6139;
    private static final double DEFAULT_CENTER_LON = 77.2090;
    private static final double COORDINATE_SPREAD = 0.08; // ~±0.04° around center
    private static final Random RNG = new Random(42L);

    public double[][] paths(){

        List<GeoPoint> houses = house_locations(DEFAULT_CENTER_LAT, DEFAULT_CENTER_LON, NUM_HOUSES);
        return TimeToTravel.find_time_between_houses(houses);
    }

    private List<GeoPoint> house_locations(double centerLat, double centerLon, int count) {
        List<GeoPoint> locations = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            double latOffset = (RNG.nextDouble() - 0.5) * COORDINATE_SPREAD;
            double lonOffset = (RNG.nextDouble() - 0.5) * COORDINATE_SPREAD;
            locations.add(new GeoPoint(centerLat + latOffset, centerLon + lonOffset));
        }
        return locations;
    }
}
