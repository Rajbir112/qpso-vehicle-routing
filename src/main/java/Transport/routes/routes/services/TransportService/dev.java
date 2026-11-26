package Transport.routes.routes.services.TransportService;

import Transport.routes.routes.DTO.GeoPoint;
import Transport.routes.routes.DTO.PackageDto;
import Transport.routes.routes.DTO.TruckDto;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.springframework.web.client.RestClient;

public class dev {

    private static final int NUM_HOUSES = 30;
    private static final int TEMP_NUM_TRUCKS = 20;
    private static final int TEMP_NUM_PACKAGES = 40;
    private static final double TEMP_TRUCK_CAPACITY_KG = 200.0;
    private static final double TEMP_PACKAGE_WEIGHT_KG = 50.0;

    private static final double DEFAULT_CENTER_LAT = 28.6139;
    private static final double DEFAULT_CENTER_LON = 77.2090;
    private static final double COORDINATE_SPREAD = 0.08; // ~±0.04° around center
    private static final Random RNG = new Random(42L);

    public static void main(String[] args) {
        TimeToTravel timeToTravel = new TimeToTravel(RestClient.builder());
        Qpso qpso = new Qpso();

        Map<String, GeoPoint> housesById = generateHouseLocations(DEFAULT_CENTER_LAT, DEFAULT_CENTER_LON, NUM_HOUSES);
        TimeToTravel.TravelMatrixResult matrixResult = timeToTravel.findTimeBetweenHouses(housesById);

        double[][] timeMatrix = matrixResult.travelTimeMatrixMinutes();
        Map<String, Integer> houseIdToMatrixIndex = matrixResult.houseIdToMatrixIndex();

        printMatrix(timeMatrix);
        System.out.println("\nHouse ID -> Matrix Index: " + houseIdToMatrixIndex);

        List<String> houseIds = new ArrayList<>(housesById.keySet());
        List<TruckDto> tempTrucks = createTempTrucks(TEMP_NUM_TRUCKS, TEMP_TRUCK_CAPACITY_KG);
        Map<String, Integer> truckIdToIndex = buildIndexMap(
                tempTrucks.stream().map(TruckDto::truckId).toList()
        );

        List<PackageDto> tempPackages = createTempPackages(
                TEMP_NUM_PACKAGES,
                TEMP_PACKAGE_WEIGHT_KG,
                houseIds
        );
        Map<String, Integer> packageIdToIndex = buildIndexMap(
                tempPackages.stream().map(PackageDto::packageId).toList()
        );

        Qpso.QpsoResult result = qpso.optimizeRoutes(
                timeMatrix,
                houseIdToMatrixIndex,
                tempTrucks,
                truckIdToIndex,
                tempPackages,
                packageIdToIndex
        );

        System.out.println("\n=== QPSO Test Result ===");
        System.out.printf("Least total time: %.2f mins%n", result.leastTotalTimeMinutes());
        System.out.printf("Least completion time: %.2f mins%n", result.leastCompletionTimeMinutes());
        System.out.println("Unassigned packages: " + result.unassignedPackageIds());

        for (Qpso.TruckRoutePlan plan : result.routes()) {
            System.out.printf(
                    "Truck %s (%.1f/%.1f kg, %.2f mins): packages=%s, houses=%s%n",
                    plan.truckId(),
                    plan.usedWeightKg(),
                    plan.capacityKg(),
                    plan.routeTimeMinutes(),
                    plan.packageIds(),
                    plan.houseIds()
            );
        }
    }

    private static Map<String, GeoPoint> generateHouseLocations(double centerLat, double centerLon, int count) {
        Map<String, GeoPoint> locations = new LinkedHashMap<>(count);
        for (int i = 0; i < count; i++) {
            String houseId = "H-" + (100 + i);
            double latOffset = (RNG.nextDouble() - 0.5) * COORDINATE_SPREAD;
            double lonOffset = (RNG.nextDouble() - 0.5) * COORDINATE_SPREAD;
            locations.put(houseId, new GeoPoint(centerLat + latOffset, centerLon + lonOffset));
        }
        return locations;
    }

    private static List<TruckDto> createTempTrucks(int count, double capacityKg) {
        List<TruckDto> trucks = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            trucks.add(new TruckDto("TRK-" + (i + 1), capacityKg));
        }
        return trucks;
    }

    private static List<PackageDto> createTempPackages(int count, double weightKg, List<String> houseIds) {
        List<PackageDto> packages = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            String randomHouseId = houseIds.get(RNG.nextInt(houseIds.size()));
            packages.add(new PackageDto("PKG-" + (i + 1), randomHouseId, weightKg));
        }
        return packages;
    }

    private static Map<String, Integer> buildIndexMap(List<String> ids) {
        Map<String, Integer> indexMap = new HashMap<>(ids.size());
        for (int i = 0; i < ids.size(); i++) {
            indexMap.put(ids.get(i), i);
        }
        return indexMap;
    }

    private static void printMatrix(double[][] matrix) {
        for (double[] row : matrix) {
            for (double val : row) {
                System.out.printf("%7.2f ", val);
            }
            System.out.println();
        }
    }
}