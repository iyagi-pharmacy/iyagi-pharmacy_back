package com.iyagi.iyagipharmacy_back.domain.consultation.service;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.iyagi.iyagipharmacy_back.domain.consultation.service.PhotoClues.Item;
import com.iyagi.iyagipharmacy_back.domain.consultation.service.PhotoClues.Kind;
import com.iyagi.iyagipharmacy_back.domain.consultation.service.PhotoIdentification.*;
import com.iyagi.iyagipharmacy_back.domain.consultation.dto.ConsultationCard.Clue;
import com.iyagi.iyagipharmacy_back.domain.consultation.dto.ConsultationCard.Source;
import com.iyagi.iyagipharmacy_back.global.exception.BusinessException;
import com.iyagi.iyagipharmacy_back.global.exception.ErrorCode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class PhotoIdentificationTests {
    private final PhotoFiles files = mock(PhotoFiles.class);
    private final PhotoReader reader = mock(PhotoReader.class);
    private final byte[] image = {1, 2, 3};
    private final JdbcTemplate db = new JdbcTemplate(new DriverManagerDataSource(
            "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", ""));
    private final PhotoIdentification service = new PhotoIdentification(files, reader, new PhotoEvidenceRepository(db));

    @BeforeEach
    void setup() throws Exception {
        db.execute("""
                CREATE TABLE drug_products(id BIGINT PRIMARY KEY, item_code VARCHAR(64), name VARCHAR(768),
                    category VARCHAR(32), manufacturer VARCHAR(255), strength VARCHAR(120), source_url VARCHAR(2048),
                    imprint_front VARCHAR(120), imprint_back VARCHAR(120), pill_image_url VARCHAR(2048))
                """);
        db.execute(Files.readString(Path.of("docs/sql/045-pill-identification.sql")));
        insert(1, "예시정50밀리그램", "AB", "01", "하양");
        insert(2, "예시정150밀리그램", "AB", "02", "하양");
        insert(3, "다른정", "CD", "03", "노랑");
        when(files.verified(7, 81)).thenReturn(image);
    }

    private void insert(long id, String name, String front, String back, String color) {
        db.update("""
                INSERT INTO drug_products(id, item_code, name, category, manufacturer, source_url, imprint_front,
                    imprint_back, pill_shape, pill_color1, line_front, pill_identified)
                VALUES (?,?,?,'전문의약품','예시제약',?,?,?,'원형',?,'-',TRUE)
                """, id, "00" + id, name, "https://nedrug.mfds.go.kr/pbp/CCBBB01/getItemDetail?itemSeq=00" + id,
                front, back, color);
    }

    private Item pill(String mark, String color) {
        return new Item(mark, null, "원형", List.of(color), null, null, null, null, null);
    }

    private Item label(String name, String strength, String manufacturer) {
        return new Item(null, null, null, null, null, null, name, strength, manufacturer);
    }

    private Result identify(Kind kind, Item... items) {
        when(reader.extract(image)).thenReturn(new PhotoClues(kind, List.of(items)));
        return service.identify(7, 81);
    }

    @Test
    void ranksLocalPillCluesSeparatelyAndKeepsOnlyThreeOfficialExamples() throws Exception {
        for (int i = 4; i < 12; i++) insert(i, "예시" + i, "P" + i, "A", "분홍");
        db.update("UPDATE drug_products SET pill_shape='장방형' WHERE id>=4");
        db.update("UPDATE drug_products SET imprint_back=NULL WHERE id=11");
        var pink = new Item(null, null, "장방형", List.of("분홍"), null, null, null, null, null);
        var result = identify(Kind.PILL, pink, pink);
        assertThat(result.cards()).hasSize(3);
        assertThat(result.cards().getFirst().productId()).isEqualTo(11L);
        assertThat(result.cards()).allSatisfy(card -> assertThat(card.matchedClues())
                .contains(new Clue("SIMILAR", "외형 유사 후보"), new Clue("COLOR", "분홍")));
        assertThat(result.message()).contains("복용하지");

        insert(12, "두 색 캡슐", "HANA ETI", null, "초록");
        db.update("UPDATE drug_products SET pill_shape='장방형', pill_color2='노랑' WHERE id=12");
        var redactor = spy(new PhotoRedactor("local", db, new tools.jackson.databind.json.JsonMapper()));
        var raw = """
                {"pills":[{"shape":"원형","colors":["하양"]},
                          {"shape":"장방형","colors":["노랑","초록"],"imprintFront":"HANA"}]}
                """.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        doReturn(redactor.decode(raw, true)).when(redactor).sanitize(image);
        var chat = mock(ChatClient.class);
        var actual = new PhotoIdentification(files, new PhotoReader(chat, redactor),
                new PhotoEvidenceRepository(db)).identify(7,81);
        assertThat(actual.cards().getFirst().productId()).isEqualTo(12L);
        assertThat(actual.cards().getFirst().matchedClues()).contains(new Clue("IMPRINT","HANA"),
                new Clue("PILL","낱알 2"), new Clue("SIMILAR","유사 후보"));
        verifyNoInteractions(chat);
        assertThatThrownBy(() -> redactor.decode(raw, false)).isInstanceOf(java.io.IOException.class);
        assertThatThrownBy(() -> redactor.decode("""
                {"pills":[{"shape":"원형","colors":["하양"],"imprintFront":"private-id"}]}
                """.getBytes(), true)).isInstanceOf(java.io.IOException.class);
    }

    @Test
    void marksCorrectedOcrAsUncertainAndKeepsAllOtherClues() throws Exception {
        insert(4, "예시정", "AB O", null, "하양");
        var redactor = new PhotoRedactor("local", db, new tools.jackson.databind.json.JsonMapper());
        var local = redactor.decode("""
                {"pills":[{"shape":"원형","colors":["하양"],"imprintFront":"ABO","ocrVariant":true}]}
                """.getBytes(java.nio.charset.StandardCharsets.UTF_8), true);
        var result = identify(Kind.PILL, local.pills().getFirst());
        assertThat(result.cards()).extracting(Candidate::productId).containsExactly(4L);
        assertThat(result.cards().getFirst().matchedClues()).extracting(Clue::field)
                .contains("OCR_VARIANT", "SIMILAR").doesNotContain("IMPRINT");
        assertThat(result.message()).contains("확대 촬영");
        db.update("UPDATE drug_products SET pill_color1='노랑' WHERE id=4");
        assertThat(identify(Kind.PILL, local.pills().getFirst()).cards()).isEmpty();
        assertThat(identify(Kind.PILL, pill("AB", "하양")).message()).contains("반대쪽");
        assertThat(identify(Kind.PACKAGE, label("예시정", null, null)).message()).contains("숫자와 단위");
    }

    @Test
    void returnsOfficialCandidatesWithObservedCluesOnly() {
        var result = identify(Kind.PILL, pill("AB", "하양"));
        assertThat(result.status()).isEqualTo(Status.CANDIDATES);
        assertThat(result.cards()).extracting(Candidate::productId).containsExactly(1L, 2L);
        var first = result.cards().getFirst();
        assertThat(first.type()).isEqualTo("ETC");
        assertThat(first.matchedClues()).containsExactly(new Clue("IMPRINT","AB"),
                new Clue("SHAPE","원형"), new Clue("COLOR","하양"));
        assertThat(first.sources()).extracting(Source::url).containsExactly(
                "https://www.data.go.kr/data/15057639/openapi.do",
                "https://nedrug.mfds.go.kr/pbp/CCBBB01/getItemDetail?itemSeq=001");
    }

    @Test
    void reversesBothSidesTogetherAndRequiresCurrentSnapshot() {
        var reversed = new Item("01", "AB", "원형", List.of("하양"), null, "-", null, null, null);
        assertThat(identify(Kind.PILL, reversed).cards()).extracting(Candidate::productId).containsExactly(1L);
        var wrongSide = new Item("01", "AB", "원형", List.of("하양"), "-", null, null, null, null);
        assertThat(identify(Kind.PILL, wrongSide).status()).isEqualTo(Status.NO_MATCH);
        db.update("UPDATE drug_products SET pill_identified=FALSE WHERE id=1");
        assertThat(identify(Kind.PILL, reversed).status()).isEqualTo(Status.NO_MATCH);
    }

    @Test
    void checksStrengthBoundariesManufacturerAndSeparatePrescriptionLines() {
        var first = label("예시정", "50mg", "예시제약");
        assertThat(identify(Kind.PACKAGE, first).cards()).extracting(Candidate::productId).containsExactly(1L);
        assertThat(identify(Kind.PACKAGE, label("예시정","50mg","타사")).cards()).isEmpty();
        assertThat(identify(Kind.PRESCRIPTION, first, first, label("다른정",null,null)).cards())
                .extracting(Candidate::productId).containsExactly(1L,3L);
        assertThat(identify(Kind.PILL, pill("AB","노랑"), pill("CD","하양")).cards()).isEmpty();
    }

    @Test
    void localBrandSearchReturnsOnlyOfficialVariantsWithoutCallingModel() throws Exception {
        insert(4, "콜대원콜드큐시럽", null, null, null);
        insert(5, "콜대원코프큐시럽", null, null, null);
        insert(6, "기타콜대원시럽", null, null, null);
        var redactor = spy(new PhotoRedactor("local", db, new tools.jackson.databind.json.JsonMapper()));
        var local = redactor.decode("[\"콜대원\"]".getBytes(java.nio.charset.StandardCharsets.UTF_8), true);
        doReturn(local).when(redactor).sanitize(image);
        var chat = mock(ChatClient.class);
        var adapter = new PhotoReader(chat, redactor);
        var result = new PhotoIdentification(files, adapter, new PhotoEvidenceRepository(db)).identify(7,81);
        assertThat(result.cards()).extracting(Candidate::productId).containsExactly(4L, 5L);
        assertThat(result.cards()).allSatisfy(card -> assertThat(card.matchedClues())
                .containsExactly(new Clue("PRODUCT_NAME", "콜대원")));
        verifyNoInteractions(chat);
        assertThat(identify(Kind.PACKAGE, label("콜대원 콜드큐",null,null)).cards())
                .extracting(Candidate::productId).containsExactly(4L);
        assertThatThrownBy(() -> redactor.decode("[\"01000000000\"]".getBytes(), true))
                .isInstanceOf(java.io.IOException.class);
    }

    @Test
    void broadBrandRequiresMorePackageDetails() {
        for (int i = 4; i <= 9; i++) insert(i, "가상약" + i + "시럽", null, null, null);
        var result = identify(Kind.PACKAGE, label("가상약",null,null));
        assertThat(result.status()).isEqualTo(Status.TOO_MANY);
        assertThat(result.cards()).isEmpty();
        assertThat(result.message()).contains("전체 품목명", "함량");
    }

    @Test
    void distinguishesUnreadableNoMatchAndTooMany() {
        assertThat(identify(Kind.UNREADABLE).status()).isEqualTo(Status.UNREADABLE);
        assertThat(identify(Kind.PRESCRIPTION, label(null,"50mg",null)).status()).isEqualTo(Status.UNREADABLE);
        assertThat(identify(Kind.PILL, pill("XX","하양")).status()).isEqualTo(Status.NO_MATCH);
        for (int i=4; i<=7; i++) insert(i, "약" + i, "AB", null, "하양");
        var ambiguous = identify(Kind.PILL, pill("AB","하양"));
        assertThat(ambiguous.status()).isEqualTo(Status.TOO_MANY);
        assertThat(ambiguous.cards()).isEmpty();
    }

    @Test
    void unavailableEvidenceIsNotAnEmptySearch() {
        db.update("UPDATE drug_products SET pill_identified=FALSE");
        assertThatThrownBy(() -> identify(Kind.PILL, pill("AB","하양"))).isInstanceOf(EvidenceUnavailable.class);
        db.execute("DROP TABLE drug_products");
        assertThatThrownBy(() -> identify(Kind.PACKAGE, label("예시정", null, null)))
                .isInstanceOf(EvidenceUnavailable.class);
    }

    @Test
    void stopsBeforeModelOnOwnershipOrPrivacyFailure() {
        when(files.verified(8,81)).thenThrow(new BusinessException(ErrorCode.FORBIDDEN));
        assertThatThrownBy(() -> service.identify(8,81)).isInstanceOf(BusinessException.class);
        verifyNoInteractions(reader);
        var chat = mock(ChatClient.class);
        var blocked = new PhotoIdentification(files, new PhotoReader(chat, new PhotoRedactor("", db, new tools.jackson.databind.json.JsonMapper())),
                new PhotoEvidenceRepository(db));
        assertThatThrownBy(() -> blocked.identify(7,81)).isInstanceOf(AnalysisFailed.class);
        verifyNoInteractions(chat);
    }

    @Test
    void unsafeImageStopsBeforeCallingTheModel() {
        var redactor = mock(PhotoRedactor.class);
        var chat = mock(ChatClient.class);
        when(redactor.sanitize(image)).thenThrow(new PhotoRedactor.Unreadable());
        var blocked = new PhotoIdentification(files, new PhotoReader(chat, redactor), new PhotoEvidenceRepository(db));
        assertThat(blocked.identify(7, 81).status()).isEqualTo(Status.UNREADABLE);
        verifyNoInteractions(chat);
    }

    @Test
    void modelFailureDoesNotExposeResponse() {
        when(reader.extract(image)).thenThrow(new IllegalStateException("개인정보"));
        assertThatThrownBy(() -> service.identify(7,81)).isInstanceOf(AnalysisFailed.class)
                .hasNoCause().hasMessage(null);
    }

    @Test
    void sendsOnlyProcessedBytesAndResolvesModelCluesAgainstCatalog() {
        var redactor = mock(PhotoRedactor.class);
        byte[] sanitized = {4, 5, 6};
        when(redactor.sanitize(image)).thenReturn(new PhotoRedactor.Sanitized(sanitized, List.of()));
        var model = mock(ChatModel.class);
        when(model.getOptions()).thenReturn(ChatOptions.builder().build());
        when(model.call(any(Prompt.class))).thenAnswer(invocation -> {
            Prompt prompt = invocation.getArgument(0);
            var media = prompt.getUserMessage().getMedia();
            assertThat(media).hasSize(1);
            assertThat(media.getFirst().getDataAsByteArray()).containsExactly(sanitized);
            return new ChatResponse(List.of(new Generation(new AssistantMessage("""
                    {"imageType":"PILL","items":[{"imprintFront":"AB","imprintBack":"02","colors":["하양"]}]}
                    """))));
        });
        var adapter = new PhotoReader(ChatClient.builder(model).build(), redactor);
        var result = new PhotoIdentification(files, adapter, new PhotoEvidenceRepository(db)).identify(7,81);
        assertThat(result.cards()).extracting(Candidate::productId).containsExactly(2L);
    }

    @Test
    void handlesDividerTextAndRequiresStrongEvidenceForOneDifferentFeature() {
        insert(4, "분할정", "AB분할선C", null, "하양");
        db.update("UPDATE drug_products SET pill_image_url='https://untrusted.test/a' WHERE id=4");
        var exact = identify(Kind.PILL, pill("ABC", "하양")).cards().getFirst();
        assertThat(exact.productId()).isEqualTo(4L);
        assertThat(exact.pillImageUrl()).isNull();
        var near = identify(Kind.PILL, pill("ABC", "분홍")).cards().getFirst();
        assertThat(near.matchedClues()).contains(new Clue("DIFFERENCE", "색상 확인 필요"),
                new Clue("SIMILAR", "유사 후보")).doesNotContain(new Clue("COLOR", "분홍"));
        assertThat(identify(Kind.PILL, pill("AB", "분홍")).cards()).isEmpty();
    }

    @Test
    void reranksWithComparableImagesOnlyAndCapsPackageCards() {
        for (int i=4; i<=5; i++) insert(i, "예시정" + i, "AB", "P" + i, "하양");
        db.update("UPDATE drug_products SET pill_image_url=CONCAT('https://nedrug.mfds.go.kr/pbp/cmn/itemImageDownload/', id)");
        var matches = identify(Kind.PILL, pill("AB", "하양")).cards();
        assertThat(matches).hasSize(3);
        assertThat(identify(Kind.PACKAGE, label("예시정",null,null)).cards()).hasSize(3);
        assertThat(PillSimilarity.rank(matches, java.util.Map.of("4", .95))).isEqualTo(matches);
        assertThat(PillSimilarity.rank(matches, java.util.Map.of("1", .7, "2", .5, "4", .95)))
                .extracting(Candidate::productId).containsExactly(4L, 1L, 2L);
    }

    @Test
    void optionalVisionReviewReceivesOnlyReconstructedImageAndCannotChangeTheMark() {
        var redactor = mock(PhotoRedactor.class);
        var local = pill("AB", "하양");
        byte[] png = {7, 8, 9};
        when(redactor.sanitize(image)).thenReturn(new PhotoRedactor.Sanitized(
                png, List.of(), List.of(local), List.of("LOCAL_VECTOR")));
        var model = mock(ChatModel.class);
        when(model.getOptions()).thenReturn(ChatOptions.builder().build());
        when(model.call(any(Prompt.class))).thenAnswer(invocation -> {
            Prompt prompt = invocation.getArgument(0);
            assertThat(prompt.getUserMessage().getMedia().getFirst().getDataAsByteArray()).containsExactly(png);
            assertThat(prompt.getUserMessage().getText()).doesNotContain("LOCAL_VECTOR");
            return new ChatResponse(List.of(new Generation(new AssistantMessage("{\"shape\":\"타원형\"}"))));
        }).thenThrow(new IllegalStateException());
        var adapter = new PhotoReader(ChatClient.builder(model).build(), redactor);
        var reviewed = adapter.extract(image).items().getFirst();
        assertThat(reviewed.shape()).isEqualTo("타원형");
        assertThat(reviewed.imprintFront()).isEqualTo("AB");
        assertThat(adapter.extract(image).items()).containsExactly(local);
    }

    @Test
    void visionReadingIsScopedToItsOwnPillAndCheckedAgainstOfficialClues() {
        var redactor = mock(PhotoRedactor.class);
        byte[] glyphs = {7, 8, 9};
        when(redactor.sanitize(image)).thenReturn(new PhotoRedactor.Sanitized(glyphs, List.of(),
                List.of(pill("CD", "노랑"), pill(null, "하양")), List.of(), List.of(2)));
        var model = mock(ChatModel.class);
        when(model.getOptions()).thenReturn(ChatOptions.builder().build());
        when(model.call(any(Prompt.class))).thenAnswer(invocation -> {
            Prompt prompt = invocation.getArgument(0);
            assertThat(prompt.getUserMessage().getMedia().getFirst().getDataAsByteArray()).containsExactly(glyphs);
            return new ChatResponse(List.of(new Generation(new AssistantMessage("{\"marks\":[\"02\"]}"))));
        }).thenThrow(new IllegalStateException());
        var adapter = new PhotoReader(ChatClient.builder(model).build(), redactor);
        var subject = new PhotoIdentification(files, adapter, new PhotoEvidenceRepository(db));
        var result = subject.identify(7, 81);
        assertThat(result.cards()).extracting(Candidate::productId).containsExactly(3L, 2L);
        assertThat(result.cards().getLast().matchedClues()).contains(new Clue("PILL","낱알 2"),
                new Clue("OCR_VARIANT","공식 각인 02과 대조 필요"));
        assertThat(adapter.extract(image).visionMarks()).isEmpty();
    }

    @Test
    void imageCanRecoverAnEligibleCandidateBeyondTheFirstTen() {
        for (long id = 4; id < 40; id++) insert(id, "예시" + id, "AA" + id, null, "하양");
        db.update("UPDATE drug_products SET pill_image_url=CONCAT('https://nedrug.mfds.go.kr/pbp/cmn/itemImageDownload/',id)");
        var all = new PhotoEvidenceRepository(db).similar(pill(null, "하양"));
        assertThat(all).hasSizeGreaterThan(10);
        assertThat(PillSimilarity.rank(all, null)).isEmpty();
        var scores = new java.util.HashMap<String, Double>();
        for (int i=4; i<=12; i++) scores.put(Integer.toString(i), .3);
        scores.put("39", .9);
        assertThat(PillSimilarity.rank(all, scores).getFirst().productId()).isEqualTo(39);
    }
}
