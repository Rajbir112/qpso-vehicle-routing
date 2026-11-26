package Transport.routes.routes.DTO;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;

public record PackageDto(
        @NotBlank String packageId,
        @NotBlank String deliveryHouseId,
        @Positive double weightKg
) {}