package com.healthcare.staffing.booking.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.healthcare.staffing.shared.error.DomainValidationException;
import com.healthcare.staffing.shared.logging.CorrelationIds;
import com.healthcare.staffing.shared.util.StrictBigDecimalDeserializer;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import tools.jackson.databind.annotation.JsonDeserialize;

import java.math.BigDecimal;
import java.util.List;

/**
 * Strongly-typed partial update payload for bookings. Null fields are treated as unchanged.
 * Unknown properties are rejected explicitly so field typos fail fast with HTTP 400.
 */
public class BookingUpdates {

    @Pattern(regexp = ".*\\S.*", message = "shift must not be blank")
    @Size(max = 64, message = "shift must be at most 64 characters")
    private String shift;

    @DecimalMin(value = "0.01", message = "hourlyRate must be positive")
    @Digits(integer = 36, fraction = 2, message = "hourlyRate must have at most 2 decimal places")
    @JsonDeserialize(using = StrictBigDecimalDeserializer.class)
    private BigDecimal hourlyRate;

    @Size(max = 1000, message = "specialRequirements must be at most 1000 characters")
    private String specialRequirements;

    @Pattern(regexp = ".*\\S.*", message = "location must not be blank")
    @Size(max = 255, message = "location must be at most 255 characters")
    private String location;

    @Pattern(regexp = ".*\\S.*", message = "grade must not be blank")
    @Size(max = 64, message = "grade must be at most 64 characters")
    private String grade;

    @Size(max = 50, message = "requiredQualifications must have at most 50 entries")
    private List<@NotBlank(message = "qualification must not be blank") @Size(max = 100, message = "qualification must be at most 100 characters") String> requiredQualifications;

    public String getShift() { return shift; }
    public void setShift(String shift) { this.shift = shift; }

    public BigDecimal getHourlyRate() { return hourlyRate; }
    public void setHourlyRate(BigDecimal hourlyRate) { this.hourlyRate = hourlyRate; }

    public String getSpecialRequirements() { return specialRequirements; }
    public void setSpecialRequirements(String specialRequirements) { this.specialRequirements = specialRequirements; }

    public String getLocation() { return location; }
    public void setLocation(String location) { this.location = location; }

    public String getGrade() { return grade; }
    public void setGrade(String grade) { this.grade = grade; }

    public List<String> getRequiredQualifications() { return requiredQualifications; }
    public void setRequiredQualifications(List<String> requiredQualifications) { this.requiredQualifications = requiredQualifications; }

    @JsonAnySetter
    public void rejectUnknownField(String name, Object value) {
        String message = CorrelationIds.isValid(name)
                ? "Unknown update field: " + name
                : "Request contains an unsupported update field";
        throw new DomainValidationException(message);
    }
}
