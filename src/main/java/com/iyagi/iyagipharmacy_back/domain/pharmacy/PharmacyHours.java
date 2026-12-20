package com.iyagi.iyagipharmacy_back.domain.pharmacy;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.Map;
import java.util.Set;
import org.w3c.dom.Element;
import tools.jackson.databind.JsonNode;

record PharmacyHours(Map<Integer, Hours> days) {
    record Hours(String opensAt, String closesAt) { }

    enum Status { OPEN, CLOSED, UNKNOWN }

    static Hours parse(String opens, String closes) {
        return valid(opens, false) && valid(closes, true) && !opens.equals(closes)
                ? new Hours(opens, closes.equals("00:00") ? "24:00" : closes) : null;
    }

    static PharmacyHours fromDatabase(JsonNode json) {
        var days = new java.util.HashMap<Integer, Hours>();
        for (int day = 1; day <= 8; day++) {
            JsonNode entry = json.path(Integer.toString(day));
            Hours hours = parse(entry.path("opensAt").asText(""), entry.path("closesAt").asText(""));
            if (hours != null) days.put(day, hours);
        }
        return new PharmacyHours(Map.copyOf(days));
    }

    static PharmacyHours fromNemc(Element item) {
        var days = new java.util.HashMap<Integer, Hours>();
        for (int day = 1; day <= 8; day++) {
            String start = NemcPharmacyClient.text(item, "dutyTime" + day + "s");
            String end = NemcPharmacyClient.text(item, "dutyTime" + day + "c");
            Hours hours = parse(format(start), format(end));
            if (hours != null) days.put(day, hours);
        }
        return new PharmacyHours(Map.copyOf(days));
    }

    Hours forDate(LocalDate date, Set<LocalDate> holidays) {
        return days.get(holidays.contains(date) ? 8 : date.getDayOfWeek().getValue());
    }

    Status statusAt(ZonedDateTime now, Set<LocalDate> holidays) {
        LocalDate date = now.toLocalDate();
        LocalTime time = now.toLocalTime();
        Hours yesterday = forDate(date.minusDays(1), holidays);
        if (yesterday != null && yesterday.closesAt().compareTo(yesterday.opensAt()) < 0
                && time.isBefore(LocalTime.parse(yesterday.closesAt()))) {
            return Status.OPEN;
        }
        Hours today = forDate(date, holidays);
        // 운영시간 자료가 있으면 오늘 일정이 없는 요일·공휴일은 휴무로 구분한다.
        if (today == null) return days.isEmpty() ? Status.UNKNOWN : Status.CLOSED;
        boolean afterOpening = !time.isBefore(LocalTime.parse(today.opensAt()));
        boolean overnight = today.closesAt().compareTo(today.opensAt()) < 0;
        boolean beforeClosing = overnight || today.closesAt().equals("24:00")
                || time.isBefore(LocalTime.parse(today.closesAt()));
        return afterOpening && beforeClosing ? Status.OPEN : Status.CLOSED;
    }

    private static boolean valid(String time, boolean closing) {
        return time.matches("([01][0-9]|2[0-3]):[0-5][0-9]") || closing && time.equals("24:00");
    }

    private static String format(String time) {
        return time.matches("[0-9]{4}") ? time.substring(0, 2) + ":" + time.substring(2) : "";
    }
}
