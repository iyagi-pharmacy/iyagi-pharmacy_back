package com.iyagi.iyagipharmacy_back.domain.medication;

import com.iyagi.iyagipharmacy_back.domain.medication.MedicationReminderService.Reminder;
import com.iyagi.iyagipharmacy_back.domain.user.entity.User;
import com.iyagi.iyagipharmacy_back.global.response.ApiResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalTime;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
public class MedicationReminderController {
    private final MedicationReminderService reminders;

    public MedicationReminderController(MedicationReminderService reminders) {
        this.reminders = reminders;
    }

    @GetMapping("/medications/{medicationId}/reminders")
    public ApiResponse<List<Reminder>> list(@AuthenticationPrincipal User owner, @PathVariable long medicationId) {
        return ApiResponse.success(reminders.list(owner, medicationId));
    }

    @PostMapping("/medications/{medicationId}/reminders")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<Reminder> register(@AuthenticationPrincipal User owner, @PathVariable long medicationId,
            @Valid @RequestBody CreateReminderRequest request) {
        return ApiResponse.success(reminders.register(owner, medicationId, LocalTime.parse(request.localTime()),
                request.weekdays(), request.timeZone()));
    }

    @PatchMapping("/reminders/{reminderId}")
    public ApiResponse<Reminder> update(@AuthenticationPrincipal User owner, @PathVariable long reminderId,
            @Valid @RequestBody UpdateReminderRequest request) {
        return ApiResponse.success(reminders.update(owner, reminderId, LocalTime.parse(request.localTime()),
                request.weekdays(), request.active()));
    }

    @DeleteMapping("/reminders/{reminderId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@AuthenticationPrincipal User owner, @PathVariable long reminderId) {
        reminders.delete(owner, reminderId);
    }

    public record UpdateReminderRequest(
            @NotNull @Pattern(regexp = "(?:[01][0-9]|2[0-3]):[0-5][0-9]") String localTime,
            @NotNull @Size(min = 1, max = 7) List<@NotNull @Min(1) @Max(7) Integer> weekdays,
            @NotNull Boolean active) { }

    public record CreateReminderRequest(
            @NotNull @Pattern(regexp = "(?:[01][0-9]|2[0-3]):[0-5][0-9]") String localTime,
            @NotNull @Size(min = 1, max = 7) List<@NotNull @Min(1) @Max(7) Integer> weekdays,
            @Size(max = 64) String timeZone) { }
}
