package com.healthcare.staffing.carer.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.healthcare.staffing.carer.domain.Carer;
import com.healthcare.staffing.shared.error.DomainValidationException;
import com.healthcare.staffing.shared.logging.CorrelationIds;
import com.healthcare.staffing.shared.util.StrictIntegerDeserializer;
import com.healthcare.staffing.shared.validation.NotBlankIfPresent;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import tools.jackson.databind.annotation.JsonDeserialize;

import java.util.List;

/**
 * Strongly-typed partial update payload for carers. Null fields are treated as unchanged.
 * Unknown properties are rejected explicitly so field typos fail fast with HTTP 400.
 */
public class CarerUpdates {

    @NotBlankIfPresent(message = "firstName must not be blank")
    @Size(max = 100, message = "firstName must be at most 100 characters")
    private String firstName;

    @NotBlankIfPresent(message = "lastName must not be blank")
    @Size(max = 100, message = "lastName must be at most 100 characters")
    private String lastName;

    @NotBlankIfPresent(message = "email must not be blank")
    @Email(message = "email must be a valid email address")
    @Size(max = 255, message = "email must be at most 255 characters")
    private String email;

    @NotBlankIfPresent(message = "phone must not be blank")
    @Size(max = 50, message = "phone must be at most 50 characters")
    private String phone;

    @NotBlankIfPresent(message = "location must not be blank")
    @Size(max = 255, message = "location must be at most 255 characters")
    private String location;

    @DecimalMin(value = "-90.0", message = "latitude must be between -90.0 and 90.0")
    @DecimalMax(value = "90.0", message = "latitude must be between -90.0 and 90.0")
    private Double latitude;

    @DecimalMin(value = "-180.0", message = "longitude must be between -180.0 and 180.0")
    @DecimalMax(value = "180.0", message = "longitude must be between -180.0 and 180.0")
    private Double longitude;

    @NotBlankIfPresent(message = "grade must not be blank")
    @Size(max = 64, message = "grade must be at most 64 characters")
    private String grade;

    @Size(max = 50, message = "qualifications must have at most 50 entries")
    private List<@NotBlank(message = "qualification must not be blank") @Size(max = 100, message = "qualification must be at most 100 characters") String> qualifications;

    @NotBlankIfPresent(message = "visaStatus must not be blank")
    @Size(max = 64, message = "visaStatus must be at most 64 characters")
    private String visaStatus;

    @Min(value = 0, message = "maxTravelDistance must be non-negative")
    @JsonDeserialize(using = StrictIntegerDeserializer.class)
    private Integer maxTravelDistance;

    private Carer.CarerStatus status;

    @AssertTrue(message = "latitude and longitude must either both be provided or both be omitted")
    public boolean isCoordinatePairValid() {
        return (latitude == null) == (longitude == null);
    }

    public String getFirstName() { return firstName; }
    public void setFirstName(String firstName) { this.firstName = firstName; }

    public String getLastName() { return lastName; }
    public void setLastName(String lastName) { this.lastName = lastName; }

    public String getEmail() { return email; }
    public void setEmail(String email) { this.email = email; }

    public String getPhone() { return phone; }
    public void setPhone(String phone) { this.phone = phone; }

    public String getLocation() { return location; }
    public void setLocation(String location) { this.location = location; }

    public Double getLatitude() { return latitude; }
    public void setLatitude(Double latitude) { this.latitude = latitude; }

    public Double getLongitude() { return longitude; }
    public void setLongitude(Double longitude) { this.longitude = longitude; }

    public String getGrade() { return grade; }
    public void setGrade(String grade) { this.grade = grade; }

    public List<String> getQualifications() { return qualifications; }
    public void setQualifications(List<String> qualifications) { this.qualifications = qualifications; }

    public String getVisaStatus() { return visaStatus; }
    public void setVisaStatus(String visaStatus) { this.visaStatus = visaStatus; }

    public Integer getMaxTravelDistance() { return maxTravelDistance; }
    public void setMaxTravelDistance(Integer maxTravelDistance) { this.maxTravelDistance = maxTravelDistance; }

    public Carer.CarerStatus getStatus() { return status; }
    public void setStatus(Carer.CarerStatus status) { this.status = status; }

    @JsonAnySetter
    public void rejectUnknownField(String name, Object value) {
        String message = CorrelationIds.isValid(name)
                ? "Unknown update field: " + name
                : "Request contains an unsupported update field";
        throw new DomainValidationException(message);
    }
}
