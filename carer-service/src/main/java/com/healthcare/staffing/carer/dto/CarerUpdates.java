package com.healthcare.staffing.carer.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.healthcare.staffing.shared.error.DomainValidationException;
import com.healthcare.staffing.shared.logging.CorrelationIds;
import com.healthcare.staffing.shared.util.StrictIntegerDeserializer;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import tools.jackson.databind.annotation.JsonDeserialize;

import java.util.List;

/**
 * Strongly-typed partial update payload for carers. Null fields are treated as unchanged.
 * Unknown properties are rejected explicitly so field typos fail fast with HTTP 400.
 */
public class CarerUpdates {

    @Pattern(regexp = ".*\\S.*", message = "firstName must not be blank")
    @Size(max = 100, message = "firstName must be at most 100 characters")
    private String firstName;

    @Pattern(regexp = ".*\\S.*", message = "lastName must not be blank")
    @Size(max = 100, message = "lastName must be at most 100 characters")
    private String lastName;

    @Pattern(regexp = ".*\\S.*", message = "email must not be blank")
    @Email(message = "email must be a valid email address")
    @Size(max = 255, message = "email must be at most 255 characters")
    private String email;

    @Pattern(regexp = ".*\\S.*", message = "phone must not be blank")
    @Size(max = 50, message = "phone must be at most 50 characters")
    private String phone;

    @Pattern(regexp = ".*\\S.*", message = "location must not be blank")
    @Size(max = 255, message = "location must be at most 255 characters")
    private String location;

    @Pattern(regexp = ".*\\S.*", message = "grade must not be blank")
    @Size(max = 64, message = "grade must be at most 64 characters")
    private String grade;

    @Size(max = 50, message = "qualifications must have at most 50 entries")
    private List<@NotBlank(message = "qualification must not be blank") @Size(max = 100, message = "qualification must be at most 100 characters") String> qualifications;

    @Pattern(regexp = ".*\\S.*", message = "visaStatus must not be blank")
    @Size(max = 64, message = "visaStatus must be at most 64 characters")
    private String visaStatus;

    @Min(value = 0, message = "maxTravelDistance must be non-negative")
    @Max(value = 500, message = "maxTravelDistance must be at most 500")
    @JsonDeserialize(using = StrictIntegerDeserializer.class)
    private Integer maxTravelDistance;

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

    public String getGrade() { return grade; }
    public void setGrade(String grade) { this.grade = grade; }

    public List<String> getQualifications() { return qualifications; }
    public void setQualifications(List<String> qualifications) { this.qualifications = qualifications; }

    public String getVisaStatus() { return visaStatus; }
    public void setVisaStatus(String visaStatus) { this.visaStatus = visaStatus; }

    public Integer getMaxTravelDistance() { return maxTravelDistance; }
    public void setMaxTravelDistance(Integer maxTravelDistance) { this.maxTravelDistance = maxTravelDistance; }

    @JsonAnySetter
    public void rejectUnknownField(String name, Object value) {
        String message = CorrelationIds.isValid(name)
                ? "Unknown update field: " + name
                : "Request contains an unsupported update field";
        throw new DomainValidationException(message);
    }
}
