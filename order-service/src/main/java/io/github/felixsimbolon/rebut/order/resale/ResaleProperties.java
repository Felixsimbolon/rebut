package io.github.felixsimbolon.rebut.order.resale;

import jakarta.validation.constraints.Min;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Settings, not measurements. priceCapPercent is the most a ticket may be listed for, as a percentage of its face
 * value; 100 means never above what it cost. reservationDuration is how long a buyer of a listing has to pay,
 * and sweepInterval how often reservations past it are given up.
 */
@Validated
@ConfigurationProperties("order.resale")
public record ResaleProperties(@DefaultValue("100") @Min(1) int priceCapPercent,
        @DefaultValue("10m") Duration reservationDuration, @DefaultValue("1s") Duration sweepInterval) {

    /** The highest price a ticket of this face value may be listed for, in whole rupiah. */
    public long maxPrice(long faceValue) {
        return faceValue * priceCapPercent / 100;
    }
}
