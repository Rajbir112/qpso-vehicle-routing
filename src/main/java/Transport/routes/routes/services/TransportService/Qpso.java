package Transport.routes.routes.services.TransportService;

import Transport.routes.routes.DTO.PackageDto;
import Transport.routes.routes.DTO.TruckDto;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import org.springframework.stereotype.Service;

@Service
public class Qpso {

    private static final long SEED = 42L;
    private static final int DEPOT_INDEX = 0;
    private static final double CAPACITY_EPSILON = 0.5;
    private static final double UNROUTED_PACKAGE_PENALTY = 10_000.0;

    // QPSO hyperparameters
    private static final int PARTICLES = 45;
    private static final int MAX_ITERATIONS = 10_000;

    public record TruckRoutePlan(
            String truckId,
            double capacityKg,
            double usedWeightKg,
            double routeTimeMinutes,
            List<String> packageIds,
            List<String> houseIds
    ) {}

    public record QpsoResult(
            float[] gBest,
            double leastTotalTimeMinutes,
            double leastCompletionTimeMinutes,
            List<TruckRoutePlan> routes,
            List<String> unassignedPackageIds
    ) {}

    /**
     * Runs QPSO to find the best particle (gBest) and decoded truck routes using:
     * - travelTimeMatrix: (N + 1) x (N + 1) matrix in minutes (index 0 = depot, indices 1..N = houses)
     * - houseIdToMatrixIndex: lookup mapping deliveryHouseId -> matrix index (1..N)
     * - trucks: available trucks with capacities
     * - truckIdToIndex: lookup mapping truckId -> index in trucks list (0..T-1)
     * - packages: packages to deliver
     * - packageIdToIndex: lookup mapping packageId -> index in packages list (0..P-1)
     */
    public QpsoResult optimizeRoutes(
            double[][] travelTimeMatrix,
            Map<String, Integer> houseIdToMatrixIndex,
            List<TruckDto> trucks,
            Map<String, Integer> truckIdToIndex,
            List<PackageDto> packages,
            Map<String, Integer> packageIdToIndex
    ) {
        validateInputs(
                travelTimeMatrix,
                houseIdToMatrixIndex,
                trucks,
                truckIdToIndex,
                packages,
                packageIdToIndex
        );

        int numPackages = packages.size();
        if (numPackages == 0) {
            List<TruckRoutePlan> emptyPlans = trucks.stream()
                    .map(t -> new TruckRoutePlan(t.truckId(), t.capacityKg(), 0.0, 0.0, List.of(), List.of()))
                    .toList();
            return new QpsoResult(new float[0], 0.0, 0.0, emptyPlans, List.of());
        }

        // Resolve each package index (0..P-1) to its matrix node index (1..N)
        int[] packageToNode = new int[numPackages];
        for (int p = 0; p < numPackages; p++) {
            PackageDto pkg = packages.get(p);
            int pkgIdx = packageIdToIndex.get(pkg.packageId());
            if (pkgIdx < 0 || pkgIdx >= numPackages) {
                throw new IllegalArgumentException("Invalid package index for packageId: " + pkg.packageId());
            }

            Integer matrixNode = houseIdToMatrixIndex.get(pkg.deliveryHouseId());
            if (matrixNode == null || matrixNode <= DEPOT_INDEX || matrixNode >= travelTimeMatrix.length) {
                throw new IllegalArgumentException(
                        "Package " + pkg.packageId() + " references unknown or invalid houseId: " + pkg.deliveryHouseId()
                );
            }
            packageToNode[pkgIdx] = matrixNode;
        }

        Random rng = new Random(SEED);
        float[][] swarmPos = initialPosition(PARTICLES, numPackages, rng);

        float[] gBest = runQpso(
                swarmPos,
                MAX_ITERATIONS,
                travelTimeMatrix,
                packageToNode,
                trucks,
                truckIdToIndex,
                packages,
                rng
        );

        EvaluationSummary summary = evaluateParticle(
                gBest,
                travelTimeMatrix,
                packageToNode,
                trucks,
                truckIdToIndex,
                packages
        );

        return new QpsoResult(
                Arrays.copyOf(gBest, gBest.length),
                summary.totalTimeMinutes(),
                summary.completionTimeMinutes(),
                summary.routes(),
                summary.unassignedPackageIds()
        );
    }

    private float[] runQpso(
            float[][] swarmPos,
            int maxIterations,
            double[][] travelTimeMatrix,
            int[] packageToNode,
            List<TruckDto> trucks,
            Map<String, Integer> truckIdToIndex,
            List<PackageDto> packages,
            Random rng
    ) {
        int numParticles = swarmPos.length;
        int dim = swarmPos[0].length;
        int iterations = Math.max(1, maxIterations);

        float[][] pBest = new float[numParticles][dim];
        double[] pBestCost = new double[numParticles];

        float[] gBest = new float[dim];
        double gBestCost = Double.POSITIVE_INFINITY;

        for (int i = 0; i < numParticles; i++) {
            System.arraycopy(swarmPos[i], 0, pBest[i], 0, dim);
            double cost = evaluateParticle(
                    swarmPos[i], travelTimeMatrix, packageToNode, trucks, truckIdToIndex, packages
            ).objectiveCost();
            pBestCost[i] = cost;

            if (cost < gBestCost) {
                gBestCost = cost;
                System.arraycopy(swarmPos[i], 0, gBest, 0, dim);
            }
        }

        for (int k = 0; k < iterations; k++) {
            float alpha = 1.0f - (0.5f * k) / iterations;

            float[] mbest = new float[dim];
            for (int d = 0; d < dim; d++) {
                double sum = 0.0;
                for (int i = 0; i < numParticles; i++) {
                    sum += pBest[i][d];
                }
                mbest[d] = (float) (sum / numParticles);
            }

            for (int i = 0; i < numParticles; i++) {
                for (int d = 0; d < dim; d++) {
                    float phi = rng.nextFloat();
                    float localAttractor = phi * pBest[i][d] + (1.0f - phi) * gBest[d];

                    float u = rng.nextFloat();
                    u = Math.max(1e-6f, Math.min(0.999999f, u));
                    float sign = (rng.nextFloat() < 0.5f) ? 1.0f : -1.0f;

                    float updated = localAttractor
                            + sign * alpha * Math.abs(mbest[d] - swarmPos[i][d]) * (float) (-Math.log(u));

                    swarmPos[i][d] = Math.max(0.0f, Math.min(1.0f, updated));
                }

                double currentCost = evaluateParticle(
                        swarmPos[i], travelTimeMatrix, packageToNode, trucks, truckIdToIndex, packages
                ).objectiveCost();

                if (currentCost < pBestCost[i]) {
                    pBestCost[i] = currentCost;
                    System.arraycopy(swarmPos[i], 0, pBest[i], 0, dim);

                    if (currentCost < gBestCost) {
                        gBestCost = currentCost;
                        System.arraycopy(swarmPos[i], 0, gBest, 0, dim);
                    }
                }
            }
        }

        return gBest;
    }

    private record EvaluationSummary(
            double objectiveCost,
            double totalTimeMinutes,
            double completionTimeMinutes,
            List<TruckRoutePlan> routes,
            List<String> unassignedPackageIds
    ) {}

    private EvaluationSummary evaluateParticle(
            float[] particle,
            double[][] travelTimeMatrix,
            int[] packageToNode,
            List<TruckDto> trucks,
            Map<String, Integer> truckIdToIndex,
            List<PackageDto> packages
    ) {
        int[] orderedPackageIndices = sortPackageIndicesByKey(particle);
        int numTrucks = trucks.size();

        List<List<Integer>> assignedPkgIndicesPerTruck = new ArrayList<>(numTrucks);
        double[] usedWeightPerTruck = new double[numTrucks];
        for (int t = 0; t < numTrucks; t++) {
            assignedPkgIndicesPerTruck.add(new ArrayList<>());
        }

        // Order trucks by their lookup index if provided, while keeping all trucks eligible
        List<Integer> orderedTruckIndices = resolveTruckOrder(trucks, truckIdToIndex);
        List<String> unassignedPackageIds = new ArrayList<>();
        int truckPointer = 0;

        for (int pkgIdx : orderedPackageIndices) {
            PackageDto pkg = packages.get(pkgIdx);
            boolean assigned = false;

            for (int attempts = 0; attempts < orderedTruckIndices.size(); attempts++) {
                int candidateTruckIdx = orderedTruckIndices.get((truckPointer + attempts) % orderedTruckIndices.size());
                TruckDto truck = trucks.get(candidateTruckIdx);

                if (usedWeightPerTruck[candidateTruckIdx] + pkg.weightKg() <= truck.capacityKg() + CAPACITY_EPSILON) {
                    assignedPkgIndicesPerTruck.get(candidateTruckIdx).add(pkgIdx);
                    usedWeightPerTruck[candidateTruckIdx] += pkg.weightKg();
                    truckPointer = (truckPointer + attempts + 1) % orderedTruckIndices.size();
                    assigned = true;
                    break;
                }
            }

            if (!assigned) {
                unassignedPackageIds.add(pkg.packageId());
            }
        }

        double totalTimeMinutes = 0.0;
        double maxTruckTimeMinutes = 0.0;
        List<TruckRoutePlan> plans = new ArrayList<>(numTrucks);

        for (int t = 0; t < numTrucks; t++) {
            TruckDto truck = trucks.get(t);
            List<Integer> routePkgIndices = assignedPkgIndicesPerTruck.get(t);

            List<String> routePackageIds = new ArrayList<>(routePkgIndices.size());
            List<String> routeHouseIds = new ArrayList<>(routePkgIndices.size());
            double routeTime = 0.0;

            if (!routePkgIndices.isEmpty()) {
                int currentNode = DEPOT_INDEX;
                for (int pkgIdx : routePkgIndices) {
                    PackageDto pkg = packages.get(pkgIdx);
                    int targetNode = packageToNode[pkgIdx];
                    routeTime += travelTimeMatrix[currentNode][targetNode];
                    currentNode = targetNode;

                    routePackageIds.add(pkg.packageId());
                    routeHouseIds.add(pkg.deliveryHouseId());
                }
                routeTime += travelTimeMatrix[currentNode][DEPOT_INDEX];
            }

            totalTimeMinutes += routeTime;
            if (routeTime > maxTruckTimeMinutes) {
                maxTruckTimeMinutes = routeTime;
            }

            plans.add(new TruckRoutePlan(
                    truck.truckId(),
                    truck.capacityKg(),
                    usedWeightPerTruck[t],
                    routeTime,
                    routePackageIds,
                    routeHouseIds
            ));
        }

        double objectiveCost = totalTimeMinutes + (unassignedPackageIds.size() * UNROUTED_PACKAGE_PENALTY);
        return new EvaluationSummary(objectiveCost, totalTimeMinutes, maxTruckTimeMinutes, plans, unassignedPackageIds);
    }

    private List<Integer> resolveTruckOrder(List<TruckDto> trucks, Map<String, Integer> truckIdToIndex) {
        List<Integer> indices = new ArrayList<>(trucks.size());
        for (int i = 0; i < trucks.size(); i++) {
            indices.add(i);
        }

        // Sort truck indices by their mapped lookup index so callers can control priority via truckIdToIndex
        indices.sort((a, b) -> {
            int mapA = truckIdToIndex.getOrDefault(trucks.get(a).truckId(), a);
            int mapB = truckIdToIndex.getOrDefault(trucks.get(b).truckId(), b);
            return Integer.compare(mapA, mapB);
        });
        return indices;
    }

    private int[] sortPackageIndicesByKey(float[] particle) {
        Integer[] indices = new Integer[particle.length];
        for (int i = 0; i < particle.length; i++) {
            indices[i] = i;
        }
        Arrays.sort(indices, (a, b) -> Float.compare(particle[a], particle[b]));

        int[] sorted = new int[particle.length];
        for (int i = 0; i < particle.length; i++) {
            sorted[i] = indices[i];
        }
        return sorted;
    }

    private float[][] initialPosition(int particles, int dimension, Random rng) {
        float[][] swarmPositions = new float[particles][dimension];
        for (int i = 0; i < particles; i++) {
            for (int j = 0; j < dimension; j++) {
                swarmPositions[i][j] = rng.nextFloat();
            }
        }
        return swarmPositions;
    }

    private void validateInputs(
            double[][] travelTimeMatrix,
            Map<String, Integer> houseIdToMatrixIndex,
            List<TruckDto> trucks,
            Map<String, Integer> truckIdToIndex,
            List<PackageDto> packages,
            Map<String, Integer> packageIdToIndex
    ) {
        if (travelTimeMatrix == null || travelTimeMatrix.length < 2) {
            throw new IllegalArgumentException("travelTimeMatrix must include depot (index 0) and at least 1 house.");
        }
        int expectedSize = travelTimeMatrix.length;
        for (double[] row : travelTimeMatrix) {
            if (row == null || row.length != expectedSize) {
                throw new IllegalArgumentException("travelTimeMatrix must be square.");
            }
        }

        Objects.requireNonNull(houseIdToMatrixIndex, "houseIdToMatrixIndex must not be null");
        Objects.requireNonNull(trucks, "trucks must not be null");
        Objects.requireNonNull(truckIdToIndex, "truckIdToIndex must not be null");
        Objects.requireNonNull(packages, "packages must not be null");
        Objects.requireNonNull(packageIdToIndex, "packageIdToIndex must not be null");

        if (trucks.isEmpty() && !packages.isEmpty()) {
            throw new IllegalArgumentException("Cannot route packages when no trucks are available.");
        }

        Map<String, Integer> seenTruckIds = new HashMap<>();
        for (int i = 0; i < trucks.size(); i++) {
            TruckDto truck = Objects.requireNonNull(trucks.get(i), "truck entry must not be null");
            if (truck.capacityKg() <= 0) {
                throw new IllegalArgumentException("Truck capacity must be positive: " + truck.truckId());
            }
            if (seenTruckIds.putIfAbsent(truck.truckId(), i) != null) {
                throw new IllegalArgumentException("Duplicate truckId: " + truck.truckId());
            }
            if (!truckIdToIndex.containsKey(truck.truckId())) {
                throw new IllegalArgumentException("Missing truckId in truckIdToIndex: " + truck.truckId());
            }
        }

        Map<String, Integer> seenPackageIds = new HashMap<>();
        for (int i = 0; i < packages.size(); i++) {
            PackageDto pkg = Objects.requireNonNull(packages.get(i), "package entry must not be null");
            if (pkg.weightKg() <= 0) {
                throw new IllegalArgumentException("Package weight must be positive: " + pkg.packageId());
            }
            if (seenPackageIds.putIfAbsent(pkg.packageId(), i) != null) {
                throw new IllegalArgumentException("Duplicate packageId: " + pkg.packageId());
            }
            if (!packageIdToIndex.containsKey(pkg.packageId())) {
                throw new IllegalArgumentException("Missing packageId in packageIdToIndex: " + pkg.packageId());
            }
        }
    }
}