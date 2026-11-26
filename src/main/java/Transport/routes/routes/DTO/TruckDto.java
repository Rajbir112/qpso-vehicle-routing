package Transport.routes.routes.DTO;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;

public record TruckDto(
        @NotBlank String truckId,
        @Positive double capacityKg
) {}