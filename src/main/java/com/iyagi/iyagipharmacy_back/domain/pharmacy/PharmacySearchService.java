package com.iyagi.iyagipharmacy_back.domain.pharmacy;

import com.iyagi.iyagipharmacy_back.domain.region.entity.Region;
import com.iyagi.iyagipharmacy_back.domain.region.repository.RegionRepository;
import com.iyagi.iyagipharmacy_back.global.exception.BusinessException;
import com.iyagi.iyagipharmacy_back.global.exception.ErrorCode;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.core.JacksonException;

@Service
public class PharmacySearchService {
    private final RegionRepository regions;
    private final NamedParameterJdbcTemplate jdbc;
    private final RestClient kakao;
    private final boolean searchConfigured;
    private final NemcPharmacyClient nemc;
    private final Set<LocalDate> holidays;
    private final JsonMapper json = JsonMapper.shared();

    public PharmacySearchService(RegionRepository regions, NamedParameterJdbcTemplate jdbc,
                                 RestClient.Builder builder, NemcPharmacyClient nemc,
                                 @Value("${app.pharmacy.kakao-rest-api-key:}") String apiKey,
                                 @Value("${app.pharmacy.holiday-dates:}") String holidayDates) {
        this.regions = regions;
        this.jdbc = jdbc;
        this.nemc = nemc;
        this.holidays = Arrays.stream(holidayDates.split(",")).map(String::strip).filter(date -> !date.isEmpty())
                .map(LocalDate::parse).collect(Collectors.toUnmodifiableSet());
        this.searchConfigured = !apiKey.isBlank();
        var requestFactory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build());
        requestFactory.setReadTimeout(Duration.ofSeconds(4));
        this.kakao = builder.baseUrl("https://dapi.kakao.com").requestFactory(requestFactory)
                .defaultHeader(HttpHeaders.AUTHORIZATION, "KakaoAK " + apiKey.strip())
                .build();
    }

    public SearchPage search(String regionCode, String page) {
        Region region = requireRegion(regionCode);
        if (!page.matches("[1-3]")) {
            throw new BusinessException(ErrorCode.INVALID_INPUT);
        }

        String regionName = regionName(region);

        JsonNode results = searchKakao(regionName, page);
        JsonNode documents = results.path("documents");
        List<Place> places = documents.valueStream().map(Place::from).toList();
        Map<String, ApprovedPharmacy> approved = approvedPharmacies(places);
        List<NemcPharmacyClient.Entry> publicEntries = places.isEmpty() ? List.of() : nemc.search(region);
        ZonedDateTime now = ZonedDateTime.now(ZoneId.of("Asia/Seoul"));
        List<PharmacyMarker> pharmacies = places.stream().map(place -> {
            ApprovedPharmacy partner = approved.get(place.id());
            Long pharmacyId = partner == null ? null : partner.id();
            PharmacyHours hours = partner == null ? null : partner.hours();
            if (hours == null) hours = matchingHours(place, publicEntries);
            return new PharmacyMarker(place.id(), pharmacyId, place.name(), place.latitude(), place.longitude(),
                    partner != null, hours == null ? null : hours.forDate(now.toLocalDate(), holidays),
                    hours == null ? PharmacyHours.Status.UNKNOWN : hours.statusAt(now, holidays));
        }).toList();

        return new SearchPage(regionCode, regionName, Integer.parseInt(page),
                results.path("meta").path("is_end").asBoolean(), pharmacies);
    }

    public PharmacyDetail kakaoDetail(String externalId, String regionCode) {
        Region region = requireRegion(regionCode);
        if (!externalId.matches("[0-9]{1,80}")) {
            throw new BusinessException(ErrorCode.INVALID_INPUT);
        }
        String name = regionName(region);
        for (int page = 1; page <= 3; page++) {
            JsonNode result = searchKakao(name, Integer.toString(page));
            var found = result.path("documents").valueStream()
                    .filter(document -> externalId.equals(document.path("id").asText("")))
                    .findFirst();
            if (found.isPresent()) {
                Place place = Place.from(found.get());
                ApprovedPharmacy partner = approvedPharmacies(List.of(place)).get(place.id());
                PharmacyHours hours = partner == null ? null : partner.hours();
                if (hours == null) hours = matchingHours(place, nemc.search(region));
                return detail(place, partner == null ? null : partner.id(), hours);
            }
            if (result.path("meta").path("is_end").asBoolean()) break;
        }
        throw new BusinessException(ErrorCode.PHARMACY_NOT_FOUND);
    }

    public PharmacyDetail partnerDetail(long pharmacyId) {
        if (pharmacyId <= 0) throw new BusinessException(ErrorCode.INVALID_INPUT);
        return jdbc.query("""
                SELECT external_code, name, address, phone, latitude, longitude, partnership_status, opening_hours
                FROM pharmacies
                WHERE id = :id
                """, Map.of("id", pharmacyId), (rows, rowNumber) -> new StoredPharmacy(
                new Place(rows.getString("external_code"), rows.getString("name"),
                        rows.getObject("latitude", Double.class), rows.getObject("longitude", Double.class),
                        rows.getString("address"), "", emptyIfNull(rows.getString("phone"))),
                "APPROVED".equals(rows.getString("partnership_status")), rows.getString("opening_hours")))
                .stream().findFirst().map(stored -> {
                    Place storedPlace = stored.place();
                    // 기존 승인 데이터에 좌표가 없으면 카카오 장소 ID를 대조해 좌표를 복구한다.
                    Place place = stored.approved() && (storedPlace.latitude() == null || storedPlace.longitude() == null)
                            ? restoreCoordinates(pharmacyId, storedPlace) : storedPlace;
                    PharmacyHours hours = stored.approved() ? readPartnerHours(stored.openingHours()) : null;
                    if (hours == null) {
                        hours = regionForAddress(place.address())
                                .map(region -> matchingHours(place, nemc.search(region))).orElse(null);
                    }
                    return detail(place, stored.approved() ? pharmacyId : null, hours);
                }).orElseThrow(() -> new BusinessException(ErrorCode.PHARMACY_NOT_FOUND));
    }

    private Place restoreCoordinates(long pharmacyId, Place stored) {
        for (String query : List.of(stored.name() + " " + stored.address(), stored.name())) {
            for (int page = 1; page <= 3; page++) {
                JsonNode result = searchKakaoKeyword(query, Integer.toString(page));
                var matched = result.path("documents").valueStream()
                        .filter(document -> stored.id().equals(document.path("id").asText("")))
                        .findFirst();
                if (matched.isPresent()) {
                    Place kakaoPlace = Place.from(matched.get());
                    // 한 번 찾은 좌표는 저장해 이후 상세 조회에서 외부 API를 다시 호출하지 않는다.
                    jdbc.update("UPDATE pharmacies SET latitude = :latitude, longitude = :longitude WHERE id = :id",
                            Map.of("latitude", kakaoPlace.latitude(), "longitude", kakaoPlace.longitude(), "id", pharmacyId));
                    return new Place(stored.id(), stored.name(), kakaoPlace.latitude(), kakaoPlace.longitude(),
                            stored.address(), stored.roadAddress(), stored.phone());
                }
                if (result.path("meta").path("is_end").asBoolean()) break;
            }
        }
        return stored;
    }

    private Region requireRegion(String code) {
        if (!code.matches("[0-9]{5}")) throw new BusinessException(ErrorCode.INVALID_REGION_CODE);
        return regions.findById(code).orElseThrow(() -> new BusinessException(ErrorCode.INVALID_REGION_CODE));
    }

    private String regionName(Region region) {
        return region.getProvinceName().equals(region.getName())
                ? region.getName() : region.getProvinceName() + " " + region.getName();
    }

    private java.util.Optional<Region> regionForAddress(String address) {
        String[] parts = address.strip().split("\\s+", 2);
        return regions.findAllByOrderByCodeAsc().stream()
                .filter(region -> provinceKey(region.getProvinceName()).equals(provinceKey(parts[0])))
                .filter(region -> region.getName().equals(region.getProvinceName())
                        || parts.length == 2 && (parts[1].equals(region.getName())
                        || parts[1].startsWith(region.getName() + " ")))
                .max(Comparator.comparingInt(region -> region.getName().length()));
    }

    private String provinceKey(String name) {
        String shortName = name.replaceFirst("(특별자치시|특별자치도|특별시|광역시|도)$", "");
        return switch (shortName) {
            case "충청북" -> "충북";
            case "충청남" -> "충남";
            case "전라북" -> "전북";
            case "전라남" -> "전남";
            case "경상북" -> "경북";
            case "경상남" -> "경남";
            default -> shortName;
        };
    }

    private PharmacyDetail detail(Place place, Long pharmacyId, PharmacyHours hours) {
        ZonedDateTime now = ZonedDateTime.now(ZoneId.of("Asia/Seoul"));
        String address = place.roadAddress().isBlank() ? place.address() : place.roadAddress();
        return new PharmacyDetail(place.id(), pharmacyId, place.name(), address,
                place.phone().isBlank() ? null : place.phone(), place.latitude(), place.longitude(),
                pharmacyId != null, hours == null ? null : hours.days(),
                hours == null ? null : hours.forDate(now.toLocalDate(), holidays),
                hours == null ? PharmacyHours.Status.UNKNOWN : hours.statusAt(now, holidays));
    }

    private String emptyIfNull(String value) {
        return value == null ? "" : value;
    }

    private JsonNode searchKakao(String regionName, String page) {
        return searchKakaoKeyword(regionName + " 약국", page);
    }

    private JsonNode searchKakaoKeyword(String query, String page) {
        if (!searchConfigured) {
            throw new BusinessException(ErrorCode.PHARMACY_SEARCH_UNAVAILABLE);
        }
        try {
            JsonNode result = kakao.get()
                    .uri(uri -> uri.path("/v2/local/search/keyword.json")
                            .queryParam("query", "{query}")
                            .queryParam("category_group_code", "PM9")
                            .queryParam("size", 15)
                            .queryParam("page", page)
                            .build(query))
                    .retrieve().body(JsonNode.class);

            if (result == null || !result.path("documents").isArray()
                    || !result.path("meta").path("is_end").isBoolean()) {
                throw new BusinessException(ErrorCode.PHARMACY_SEARCH_UNAVAILABLE);
            }
            return result;
        } catch (RestClientException exception) {
            throw new BusinessException(ErrorCode.PHARMACY_SEARCH_UNAVAILABLE);
        }
    }

    private Map<String, ApprovedPharmacy> approvedPharmacies(List<Place> places) {
        if (places.isEmpty()) {
            return Map.of();
        }

        Map<String, ApprovedPharmacy> approved = new HashMap<>();
        jdbc.query("""
                SELECT id, external_code, opening_hours
                FROM pharmacies
                WHERE partnership_status = 'APPROVED' AND external_code IN (:placeIds)
                """, Map.of("placeIds", places.stream().map(Place::id).toList()), rows -> {
            approved.put(rows.getString("external_code"),
                    new ApprovedPharmacy(rows.getLong("id"), readPartnerHours(rows.getString("opening_hours"))));
        });
        return approved;
    }

    private PharmacyHours readPartnerHours(String storedHours) {
        if (storedHours == null) return null;
        try {
            var hours = PharmacyHours.fromDatabase(json.readTree(storedHours));
            return hours.days().isEmpty() ? null : hours;
        } catch (JacksonException exception) {
            return null;
        }
    }

    private PharmacyHours matchingHours(Place place, List<NemcPharmacyClient.Entry> entries) {
        String name = normalize(place.name());
        String streetAddress = normalize(place.roadAddress());
        String lotAddress = normalize(place.address());
        String phone = place.phone().replaceAll("[^0-9]", "");
        var matches = entries.stream()
                .filter(entry -> name.equals(normalize(entry.name())))
                .filter(entry -> {
                    String address = normalize(entry.address());
                    return !address.isEmpty() && (address.equals(streetAddress) || address.equals(lotAddress))
                            || !phone.isEmpty() && phone.equals(entry.phone().replaceAll("[^0-9]", ""));
                })
                .limit(2).toList();
        if (matches.size() != 1) return null;
        PharmacyHours hours = matches.getFirst().hours();
        return hours.days().isEmpty() ? null : hours;
    }

    private String normalize(String value) {
        return value.replaceAll("\\s+", "").toLowerCase(java.util.Locale.ROOT);
    }

    private record ApprovedPharmacy(long id, PharmacyHours hours) { }

    private record StoredPharmacy(Place place, boolean approved, String openingHours) { }

    private record Place(String id, String name, Double latitude, Double longitude,
                         String address, String roadAddress, String phone) {
        static Place from(JsonNode document) {
            String id = document.path("id").asText("");
            String name = document.path("place_name").asText("");
            double latitude = document.path("y").asDouble(Double.NaN);
            double longitude = document.path("x").asDouble(Double.NaN);
            if (id.isBlank() || name.isBlank() || !Double.isFinite(latitude) || Math.abs(latitude) > 90
                    || !Double.isFinite(longitude) || Math.abs(longitude) > 180) {
                throw new BusinessException(ErrorCode.PHARMACY_SEARCH_UNAVAILABLE);
            }
            return new Place(id, name, latitude, longitude, document.path("address_name").asText(""),
                    document.path("road_address_name").asText(""), document.path("phone").asText(""));
        }
    }

    public record SearchPage(String regionCode, String regionName, int page, boolean isEnd,
                             List<PharmacyMarker> pharmacies) { }

    public record PharmacyMarker(String externalId, Long pharmacyId, String name, double latitude,
                                 double longitude, boolean partnershipApproved, PharmacyHours.Hours todayOpeningHours,
                                 PharmacyHours.Status openingStatus) { }

    public record PharmacyDetail(String externalId, Long pharmacyId, String name, String address, String phone,
                                 Double latitude, Double longitude, boolean partnershipApproved,
                                 Map<Integer, PharmacyHours.Hours> openingHours,
                                 PharmacyHours.Hours todayOpeningHours, PharmacyHours.Status openingStatus) { }
}
