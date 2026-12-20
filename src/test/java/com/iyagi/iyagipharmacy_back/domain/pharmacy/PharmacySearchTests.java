package com.iyagi.iyagipharmacy_back.domain.pharmacy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.iyagi.iyagipharmacy_back.domain.region.entity.Region;
import com.iyagi.iyagipharmacy_back.domain.region.repository.RegionRepository;
import com.iyagi.iyagipharmacy_back.global.exception.BusinessException;
import com.iyagi.iyagipharmacy_back.global.exception.ErrorCode;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabase;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;
import org.springframework.mock.http.client.MockClientHttpResponse;
import org.springframework.web.client.RestClient;

class PharmacySearchTests {
    private final RegionRepository regions = mock(RegionRepository.class);
    private final EmbeddedDatabase database = new EmbeddedDatabaseBuilder()
            .generateUniqueName(true).setType(EmbeddedDatabaseType.H2).build();
    private final NamedParameterJdbcTemplate jdbc = new NamedParameterJdbcTemplate(database);

    @AfterEach
    void stopDatabase() {
        database.shutdown();
    }

    @Test
    void marksOnlyApprovedKakaoPlacesAsPartners() {
        jdbc.getJdbcTemplate().execute("""
                CREATE TABLE pharmacies (
                    id BIGINT PRIMARY KEY,
                    external_code VARCHAR(80) UNIQUE,
                    partnership_status VARCHAR(24),
                    opening_hours JSON
                )
                """);
        jdbc.getJdbcTemplate().update("""
                INSERT INTO pharmacies VALUES (42, '8001', 'APPROVED', NULL), (43, '8002', 'PENDING', NULL)
                """);

        var service = service(HttpStatus.OK, """
                {
                  "meta": {"is_end": false},
                  "documents": [
                    {"id":"8001","place_name":"승인 약국","x":"126.896","y":"37.526"},
                    {"id":"8002","place_name":"심사 중 약국","x":"126.895","y":"37.525"},
                    {"id":"8003","place_name":"일반 약국","x":"126.894","y":"37.524"}
                  ]
                }
                """);

        var result = service.search("11560", "1");
        assertThat(result.regionName()).isEqualTo("서울특별시 영등포구");
        assertThat(result.isEnd()).isFalse();
        assertThat(result.pharmacies()).containsExactly(
                new PharmacySearchService.PharmacyMarker("8001", 42L, "승인 약국", 37.526, 126.896, true, null, PharmacyHours.Status.UNKNOWN),
                new PharmacySearchService.PharmacyMarker("8002", null, "심사 중 약국", 37.525, 126.895, false, null, PharmacyHours.Status.UNKNOWN),
                new PharmacySearchService.PharmacyMarker("8003", null, "일반 약국", 37.524, 126.894, false, null, PharmacyHours.Status.UNKNOWN));
    }

    @Test
    void returnsEmptyListWhenKakaoFindsNoPlaces() {
        var service = service(HttpStatus.OK, """
                {"meta":{"is_end":true},"documents":[]}
                """);
        assertThat(service.search("11560", "1").pharmacies()).isEmpty();
    }

    @Test
    void rejectsUnknownRegionBeforeCallingKakao() {
        var service = service(HttpStatus.OK, "");
        assertThatThrownBy(() -> service.search("99999", "1"))
                .isInstanceOfSatisfying(BusinessException.class, error ->
                        assertThat(error.getErrorCode()).isEqualTo(ErrorCode.INVALID_REGION_CODE));
    }

    @Test
    void distinguishesKakaoFailureFromAnEmptyResult() {
        var service = service(HttpStatus.TOO_MANY_REQUESTS, "{}");
        assertThatThrownBy(() -> service.search("11560", "1"))
                .isInstanceOfSatisfying(BusinessException.class, error ->
                        assertThat(error.getErrorCode()).isEqualTo(ErrorCode.PHARMACY_SEARCH_UNAVAILABLE));
    }

    @Test
    void mergesPagedNemcHoursOnlyForAUniqueMatchAndPrefersPartnerHours() {
        jdbc.getJdbcTemplate().execute("""
                CREATE TABLE pharmacies (
                    id BIGINT PRIMARY KEY,
                    external_code VARCHAR(80) UNIQUE,
                    partnership_status VARCHAR(24),
                    opening_hours VARCHAR(1000)
                )
                """);
        jdbc.getJdbcTemplate().update("INSERT INTO pharmacies VALUES (42, '8002', 'APPROVED', ?)",
                """
                {"1":{"opensAt":"11:00","closesAt":"12:00"},"2":{"opensAt":"11:00","closesAt":"12:00"},
                 "3":{"opensAt":"11:00","closesAt":"12:00"},"4":{"opensAt":"11:00","closesAt":"12:00"},
                 "5":{"opensAt":"11:00","closesAt":"12:00"},"6":{"opensAt":"11:00","closesAt":"12:00"},
                 "7":{"opensAt":"11:00","closesAt":"12:00"}}
                """);
        var calls = new AtomicInteger();
        var nemc = new NemcPharmacyClient(RestClient.builder().requestInterceptor((request, bytes, execution) -> {
            int page = calls.incrementAndGet();
            assertThat(request.getURI().getRawQuery()).contains("serviceKey=test%2Bkey%3D", "pageNo=" + page);
            String item = page == 1 ? item("같은이름약국", "공공로 99", "02-111-9999")
                    + item("다른약국", "공공로 98", "02-111-8888") : item("같은이름약국", "공공로 1", "02-111-1111")
                    + item("제휴약국", "공공로 2", "02-111-2222");
            var response = new MockClientHttpResponse(("""
                    <response><header><resultCode>00</resultCode></header><body>
                    <numOfRows>2</numOfRows><totalCount>4</totalCount><items>%s</items>
                    </body></response>
                    """).formatted(item).getBytes(StandardCharsets.UTF_8), HttpStatus.OK);
            response.getHeaders().setContentType(MediaType.APPLICATION_XML);
            return response;
        }), "test%2Bkey%3D");

        var service = service(HttpStatus.OK, """
                {"meta":{"is_end":true},"documents":[
                  {"id":"8001","place_name":"같은이름약국","road_address_name":"공공로 99","phone":"021111111","x":"126.896","y":"37.526"},
                  {"id":"8002","place_name":"제휴약국","phone":"02-111-2222","x":"126.896","y":"37.526"},
                  {"id":"8003","place_name":"같은이름약국","phone":"02-111-3333","x":"126.896","y":"37.526"},
                  {"id":"8004","place_name":"같은이름약국","phone":"021111111","x":"126.896","y":"37.526"}
                ]}
                """, nemc);
        var result = service.search("11560", "1");
        assertThat(calls).hasValue(2);
        assertThat(result.pharmacies()).extracting(PharmacySearchService.PharmacyMarker::todayOpeningHours)
                .containsExactly(null, new PharmacyHours.Hours("11:00", "12:00"), null,
                        new PharmacyHours.Hours("08:30", "19:00"));
        var ambiguous = result.pharmacies().getFirst();
        assertThat(ambiguous.externalId()).isEqualTo("8001");
        assertThat(ambiguous.latitude()).isEqualTo(37.526);
        assertThat(ambiguous.longitude()).isEqualTo(126.896);
        assertThat(ambiguous.openingStatus()).isEqualTo(PharmacyHours.Status.UNKNOWN);
        assertThat(result.pharmacies().get(2).openingStatus()).isEqualTo(PharmacyHours.Status.UNKNOWN);
    }

    @Test
    void normalizesMidnightClosingAndUsesNextDayScheduleAtMidnight() {
        var monday = PharmacyHours.parse("09:00", "00:00");
        assertThat(monday).isEqualTo(PharmacyHours.parse("09:00", "24:00"));
        assertThat(monday.closesAt()).isEqualTo("24:00");
        assertThat(PharmacyHours.parse("00:00", "00:00")).isNull();

        var schedule = new PharmacyHours(Map.of(1, monday, 2, PharmacyHours.parse("09:00", "18:00")));
        assertThat(schedule.statusAt(ZonedDateTime.parse("2026-12-14T23:59:59+09:00"), Set.of()))
                .isEqualTo(PharmacyHours.Status.OPEN);
        assertThat(schedule.statusAt(ZonedDateTime.parse("2026-12-15T00:00:00+09:00"), Set.of()))
                .isEqualTo(PharmacyHours.Status.CLOSED);
    }

    @Test
    void remainsOpenOvernightUntilButNotIncludingNextDayClosingTime() {
        var overnight = PharmacyHours.parse("22:00", "02:00");
        assertThat(overnight.closesAt()).isEqualTo("02:00");
        var schedule = new PharmacyHours(Map.of(1, overnight, 2, PharmacyHours.parse("09:00", "18:00")));
        assertThat(schedule.statusAt(ZonedDateTime.parse("2026-12-15T00:00:00+09:00"), Set.of()))
                .isEqualTo(PharmacyHours.Status.OPEN);
        assertThat(schedule.statusAt(ZonedDateTime.parse("2026-12-15T01:59:59+09:00"), Set.of()))
                .isEqualTo(PharmacyHours.Status.OPEN);
        assertThat(schedule.statusAt(ZonedDateTime.parse("2026-12-15T02:00:00+09:00"), Set.of()))
                .isEqualTo(PharmacyHours.Status.CLOSED);
    }

    @Test
    void distinguishesHolidayHoursAndPreviousDaysOvernightHours() {
        var hours = new PharmacyHours(Map.of(1, new PharmacyHours.Hours("22:00", "02:00"),
                2, new PharmacyHours.Hours("09:00", "18:00"), 8, new PharmacyHours.Hours("10:00", "12:00")));
        var holidays = Set.of(LocalDate.parse("2026-12-15"));
        assertThat(hours.statusAt(ZonedDateTime.parse("2026-12-15T01:59:00+09:00"), holidays))
                .isEqualTo(PharmacyHours.Status.OPEN);
        assertThat(hours.statusAt(ZonedDateTime.parse("2026-12-15T09:30:00+09:00"), holidays))
                .isEqualTo(PharmacyHours.Status.CLOSED);
        assertThat(hours.statusAt(ZonedDateTime.parse("2026-12-16T09:30:00+09:00"), holidays))
                .isEqualTo(PharmacyHours.Status.UNKNOWN);
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void malformedNemcKeyDisablesLookupWithoutExposingKey(CapturedOutput output) {
        var builder = RestClient.builder().requestInterceptor((request, bytes, execution) -> {
            throw new AssertionError("A malformed key must not trigger an NEMC request");
        });
        var nemc = new NemcPharmacyClient(builder, "test%2Bkey%");

        assertThat(nemc.search(new Region("11560", "영등포구", "11", "서울특별시"))).isEmpty();
        assertThat(output.getAll()).contains("NEMC_PHARMACY_SERVICE_KEY", "비활성화합니다")
                .doesNotContain("test%2Bkey%", "test+key", "IllegalArgumentException");
    }

    @Test
    void discardsHoursWhenProcessingTheLastPageExhaustsTheDeadline() {
        var clock = new AtomicLong();
        var calls = new AtomicInteger();
        var nemc = new NemcPharmacyClient(RestClient.builder().requestInterceptor((request, bytes, execution) -> {
            calls.incrementAndGet();
            clock.set(Duration.ofSeconds(3).toNanos());
            var response = new MockClientHttpResponse(("""
                    <response><header><resultCode>00</resultCode></header><body>
                    <numOfRows>100</numOfRows><totalCount>1</totalCount><items>%s</items>
                    </body></response>
                    """).formatted(item("일반약국", "공공로 1", "02-111-1111"))
                    .getBytes(StandardCharsets.UTF_8), HttpStatus.OK);
            response.getHeaders().setContentType(MediaType.APPLICATION_XML);
            return response;
        }), "test");

        var result = nemc.search(new Region("11560", "영등포구", "11", "서울특별시"),
                () -> clock.get() == 0 ? 0 : clock.getAndAdd(Duration.ofSeconds(1).toNanos()));

        assertThat(calls).hasValue(1);
        assertThat(result).isEmpty();
    }

    @Test
    void cachesOnlyCompleteRegionListsAndRefreshesAfterExpiry() {
        var clock = new AtomicLong();
        var calls = new AtomicInteger();
        var nemc = new NemcPharmacyClient(RestClient.builder().requestInterceptor((request, bytes, execution) -> {
            int call = calls.incrementAndGet();
            if (call == 2) return new MockClientHttpResponse(new byte[0], HttpStatus.SERVICE_UNAVAILABLE);
            var response = new MockClientHttpResponse(("""
                    <response><header><resultCode>00</resultCode></header><body>
                    <numOfRows>1</numOfRows><totalCount>2</totalCount><items>%s</items>
                    </body></response>
                    """).formatted(item("일반약국" + call, "공공로 1", "02-111-1111"))
                    .getBytes(StandardCharsets.UTF_8), HttpStatus.OK);
            response.getHeaders().setContentType(MediaType.APPLICATION_XML);
            return response;
        }), "test");
        var region = new Region("11560", "영등포구", "11", "서울특별시");
        var otherRegion = new Region("11680", "강남구", "11", "서울특별시");

        assertThat(nemc.search(region, clock::get)).isEmpty();
        var complete = nemc.search(region, clock::get);
        assertThat(complete).hasSize(2);
        assertThat(nemc.search(region, clock::get)).isSameAs(complete);
        assertThat(nemc.search(otherRegion, clock::get)).hasSize(2).isNotEqualTo(complete);
        assertThat(calls).hasValue(6);

        clock.set(Duration.ofMinutes(5).toNanos());
        assertThat(nemc.search(region, clock::get)).hasSize(2).isNotEqualTo(complete);
        assertThat(calls).hasValue(8);
    }

    @Test
    void keepsKakaoMarkersWhenNemcFails() {
        jdbc.getJdbcTemplate().execute("""
                CREATE TABLE pharmacies (
                    id BIGINT PRIMARY KEY, external_code VARCHAR(80), partnership_status VARCHAR(24),
                    opening_hours VARCHAR(1000)
                )
                """);
        var nemc = new NemcPharmacyClient(RestClient.builder().requestInterceptor((request, bytes, execution) ->
                new MockClientHttpResponse(new byte[0], HttpStatus.SERVICE_UNAVAILABLE)), "test");
        var result = service(HttpStatus.OK, """
                {"meta":{"is_end":true},"documents":[
                  {"id":"8001","place_name":"일반약국","x":"126.896","y":"37.526"}
                ]}
                """, nemc).search("11560", "1");
        assertThat(result.pharmacies()).singleElement().satisfies(marker -> {
            assertThat(marker.latitude()).isEqualTo(37.526);
            assertThat(marker.todayOpeningHours()).isNull();
            assertThat(marker.openingStatus()).isEqualTo(PharmacyHours.Status.UNKNOWN);
        });
    }

    @Test
    void findsKakaoDetailOnLaterPageAndKeepsDetailsWithoutNemcHours() {
        createDetailPharmacies();
        when(regions.findById("11560")).thenReturn(Optional.of(
                new Region("11560", "영등포구", "11", "서울특별시")));
        var calls = new AtomicInteger();
        var builder = RestClient.builder().requestInterceptor((request, bytes, execution) -> {
            int page = calls.incrementAndGet();
            assertThat(request.getURI().getRawQuery()).contains("page=" + page);
            String body = page == 1 ? """
                    {"meta":{"is_end":false},"documents":[]}
                    """ : """
                    {"meta":{"is_end":true},"documents":[{"id":"8001","place_name":"일반약국",
                      "road_address_name":"서울 영등포구 공공로 1","phone":"02-111-1111","x":"126.896","y":"37.526"}]}
                    """;
            var response = new MockClientHttpResponse(body.getBytes(StandardCharsets.UTF_8), HttpStatus.OK);
            response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
            return response;
        });
        var service = new PharmacySearchService(regions, jdbc, builder, mock(NemcPharmacyClient.class), "key", "");
        var detail = service.kakaoDetail("8001", "11560");
        assertThat(detail.address()).isEqualTo("서울 영등포구 공공로 1");
        assertThat(detail.phone()).isEqualTo("02-111-1111");
        assertThat(detail.openingHours()).isNull();
        assertThat(detail.openingStatus()).isEqualTo(PharmacyHours.Status.UNKNOWN);
        assertThat(calls).hasValue(2);
    }

    @Test
    void restoresMissingPartnerCoordinatesUsingMatchingKakaoPlaceId() {
        // 승인된 약국의 좌표가 비어 있어도 카카오 장소 ID가 일치할 때만 복구한다.
        createDetailPharmacies();
        jdbc.getJdbcTemplate().update("""
                INSERT INTO pharmacies VALUES (42, '8001', 'Miso Pharmacy', 'Daejeon Yuseong', NULL,
                    NULL, NULL, 'APPROVED', NULL)
                """);
        var calls = new AtomicInteger();
        var builder = RestClient.builder().requestInterceptor((request, bytes, execution) -> {
            calls.incrementAndGet();
            String body = """
                    {"meta":{"is_end":true},"documents":[
                      {"id":"other","place_name":"Miso Pharmacy","x":"1","y":"1"},
                      {"id":"8001","place_name":"Miso Pharmacy","x":"127.123456","y":"36.123456"}
                    ]}
                    """;
            var response = new MockClientHttpResponse(body.getBytes(StandardCharsets.UTF_8), HttpStatus.OK);
            response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
            return response;
        });
        var service = new PharmacySearchService(regions, jdbc, builder, mock(NemcPharmacyClient.class), "key", "");

        var detail = service.partnerDetail(42);
        assertThat(detail.latitude()).isEqualTo(36.123456);
        assertThat(detail.longitude()).isEqualTo(127.123456);
        assertThat(jdbc.getJdbcTemplate().queryForObject("SELECT latitude FROM pharmacies WHERE id = 42", Double.class))
                .isEqualTo(36.123456);
        service.partnerDetail(42);
        assertThat(calls).hasValue(1);
    }

    @Test
    void partnerDetailReadsCurrentApprovalAndPrefersRegisteredHours() {
        createDetailPharmacies();
        jdbc.getJdbcTemplate().update("""
                INSERT INTO pharmacies VALUES (42, '8001', '제휴약국', '서울 영등포구 공공로 1', NULL,
                    37.526, 126.896, 'APPROVED', ?)
                """, """
                {"1":{"opensAt":"09:00","closesAt":"00:00"}}
                """);
        var service = service(HttpStatus.OK, "");
        var approved = service.partnerDetail(42);
        assertThat(approved.pharmacyId()).isEqualTo(42L);
        assertThat(approved.partnershipApproved()).isTrue();
        assertThat(approved.openingHours()).containsEntry(1, new PharmacyHours.Hours("09:00", "24:00"));
        assertThat(approved.latitude()).isEqualTo(37.526);
        assertThat(approved.phone()).isNull();

        jdbc.getJdbcTemplate().update("UPDATE pharmacies SET partnership_status = 'REJECTED' WHERE id = 42");
        var revoked = service.partnerDetail(42);
        assertThat(revoked.name()).isEqualTo("제휴약국");
        assertThat(revoked.pharmacyId()).isNull();
        assertThat(revoked.partnershipApproved()).isFalse();
        assertThat(revoked.openingHours()).isNull();
    }

    @Test
    void detailRoutesReturnNullForEmptyMatchedSchedulesAndPreservePartialSchedules() {
        createDetailPharmacies();
        jdbc.getJdbcTemplate().update("""
                INSERT INTO pharmacies VALUES (42, '8001', '테스트약국', '서울 영등포구 공공로 1',
                    '02-111-1111', 37.526, 126.896, 'APPROVED', NULL)
                """);
        var region = new Region("11560", "영등포구", "11", "서울특별시");
        when(regions.findAllByOrderByCodeAsc()).thenReturn(List.of(region));
        var nemc = mock(NemcPharmacyClient.class);
        var service = service(HttpStatus.OK, """
                {"meta":{"is_end":true},"documents":[{"id":"8001","place_name":"테스트약국",
                  "road_address_name":"서울 영등포구 공공로 1","phone":"02-111-1111","x":"126.896","y":"37.526"}]}
                """, nemc);

        when(nemc.search(any(Region.class))).thenReturn(List.of(
                new NemcPharmacyClient.Entry("테스트약국", "다른 주소", "021111111", new PharmacyHours(Map.of()))));
        assertThat(List.of(service.kakaoDetail("8001", "11560"), service.partnerDetail(42)))
                .allSatisfy(detail -> {
                    assertThat(detail.phone()).isEqualTo("02-111-1111");
                    assertThat(detail.openingHours()).isNull();
                    assertThat(detail.todayOpeningHours()).isNull();
                    assertThat(detail.openingStatus()).isEqualTo(PharmacyHours.Status.UNKNOWN);
                });

        var mondayOnly = Map.of(1, new PharmacyHours.Hours("09:00", "18:00"));
        when(nemc.search(any(Region.class))).thenReturn(List.of(
                new NemcPharmacyClient.Entry("테스트약국", "다른 주소", "021111111", new PharmacyHours(mondayOnly))));
        assertThat(service.kakaoDetail("8001", "11560").openingHours()).isEqualTo(mondayOnly);
        assertThat(service.partnerDetail(42).openingHours()).isEqualTo(mondayOnly);
    }

    @Test
    void returnsNotFoundForMissingPharmacyAndRejectsUnknownRegion() {
        createDetailPharmacies();
        var service = service(HttpStatus.OK, """
                {"meta":{"is_end":true},"documents":[]}
                """);
        assertThatThrownBy(() -> service.kakaoDetail("8001", "11560"))
                .isInstanceOfSatisfying(BusinessException.class, error ->
                        assertThat(error.getErrorCode()).isEqualTo(ErrorCode.PHARMACY_NOT_FOUND));
        assertThatThrownBy(() -> service.kakaoDetail("8001", "99999"))
                .isInstanceOfSatisfying(BusinessException.class, error ->
                        assertThat(error.getErrorCode()).isEqualTo(ErrorCode.INVALID_REGION_CODE));
        assertThatThrownBy(() -> service.partnerDetail(42))
                .isInstanceOfSatisfying(BusinessException.class, error ->
                        assertThat(error.getErrorCode()).isEqualTo(ErrorCode.PHARMACY_NOT_FOUND));
    }

    private void createDetailPharmacies() {
        jdbc.getJdbcTemplate().execute("""
                CREATE TABLE pharmacies (
                    id BIGINT PRIMARY KEY, external_code VARCHAR(80), name VARCHAR(200), address VARCHAR(500),
                    phone VARCHAR(32), latitude DECIMAL(9,6), longitude DECIMAL(9,6),
                    partnership_status VARCHAR(24), opening_hours VARCHAR(1000)
                )
                """);
    }

    private String item(String name, String address, String phone) {
        var item = new StringBuilder("<item><dutyName>%s</dutyName><dutyAddr>%s</dutyAddr><dutyTel1>%s</dutyTel1>"
                .formatted(name, address, phone));
        for (int day = 1; day <= 7; day++) {
            item.append("<dutyTime%1$ds>0830</dutyTime%1$ds><dutyTime%1$dc>1900</dutyTime%1$dc>".formatted(day));
        }
        return item.append("</item>").toString();
    }

    private PharmacySearchService service(HttpStatus status, String body) {
        return service(status, body, mock(NemcPharmacyClient.class));
    }

    private PharmacySearchService service(HttpStatus status, String body, NemcPharmacyClient nemc) {
        when(regions.findById("11560")).thenReturn(Optional.of(
                new Region("11560", "영등포구", "11", "서울특별시")));
        var builder = RestClient.builder().requestInterceptor((request, bytes, execution) -> {
            assertThat(request.getURI().getPath()).isEqualTo("/v2/local/search/keyword.json");
            assertThat(URLDecoder.decode(request.getURI().getRawQuery(), StandardCharsets.UTF_8))
                    .contains("query=서울특별시 영등포구 약국", "category_group_code=PM9", "page=1");
            assertThat(request.getHeaders().getFirst(HttpHeaders.AUTHORIZATION)).isEqualTo("KakaoAK test-key");
            var response = new MockClientHttpResponse(body.getBytes(StandardCharsets.UTF_8), status);
            response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
            return response;
        });
        return new PharmacySearchService(regions, jdbc, builder, nemc, "test-key", "");
    }
}
