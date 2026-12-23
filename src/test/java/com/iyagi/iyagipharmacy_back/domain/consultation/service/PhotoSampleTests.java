package com.iyagi.iyagipharmacy_back.domain.consultation.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import tools.jackson.databind.json.JsonMapper;

// 공개 사진만 있는 평가 폴더를 지정할 때 실행한다. 실제 사용자 사진과 외부 AI는 사용하지 않는다.
class PhotoSampleTests {
    @Test
    @EnabledIfEnvironmentVariable(named = "PILL_SAMPLE_DIR", matches = ".+")
    void measureLocalRetrieval() throws Exception {
        var folder = Path.of(System.getenv("PILL_SAMPLE_DIR"));
        var rows = Files.readAllLines(folder.resolve("sample.csv")).stream().skip(1)
                .map(line -> line.split(",", -1)).toList();
        assertThat(rows).isNotEmpty();
        var db = createCatalog();
        for (var row : rows) {
            assertThat(row).hasSize(7);
            assertThat(row[0]).matches("[0-9]+");
            db.update("""
                    INSERT INTO drug_products(id, item_code, name, source_url, pill_image_url, imprint_front,
                        imprint_back, pill_shape, pill_color1, pill_color2, pill_identified)
                    VALUES (?,?,?,?,?,?,?,?,?,?,TRUE)
                    """, Long.parseLong(row[0]), row[0], row[0],
                    "https://nedrug.mfds.go.kr/pbp/CCBBB01/getItemDetail?itemSeq=" + row[0],
                    row[1], row[2], row[3], row[4], row[5], row[6]);
        }
        var files = mock(PhotoFiles.class);
        var redactor = new PhotoRedactor("local", db, new JsonMapper());
        var reader = new PhotoReader(mock(ChatClient.class), redactor);
        var service = new PhotoIdentification(files, reader, new PhotoEvidenceRepository(db));
        int first = 0, found = 0, empty = 0;
        long elapsed = 0;
        for (var row : rows) {
            long id = Long.parseLong(row[0]);
            when(files.verified(1, id)).thenReturn(Files.readAllBytes(folder.resolve(row[0] + ".jpg")));
            long start = System.nanoTime();
            var result = service.identify(1, id);
            long ms = (System.nanoTime() - start) / 1_000_000;
            elapsed += ms;
            List<Long> ids = result.cards().stream().map(PhotoIdentification.Candidate::productId).toList();
            assertThat(ids).hasSizeLessThanOrEqualTo(3).doesNotHaveDuplicates();
            if (ids.indexOf(id) == 0) first++;
            if (ids.contains(id)) found++;
            if (ids.isEmpty()) empty++;
            System.out.printf("PILL_SAMPLE %d %s %s %dms%n", id, result.status(), ids, ms);
        }
        redactor.close();
        System.out.printf("PILL_METRICS n=%d top1=%d top3=%d empty=%d mean=%dms%n",
                rows.size(), first, found, empty, elapsed / rows.size());
    }

    private JdbcTemplate createCatalog() throws Exception {
        var db = new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:" + java.util.UUID.randomUUID()
                + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", ""));
        db.execute("""
                CREATE TABLE drug_products(id BIGINT PRIMARY KEY, item_code VARCHAR(64), name VARCHAR(768),
                    category VARCHAR(32), manufacturer VARCHAR(255), strength VARCHAR(120), source_url VARCHAR(2048),
                    imprint_front VARCHAR(120), imprint_back VARCHAR(120), pill_image_url VARCHAR(2048))
                """);
        db.execute(Files.readString(Path.of("docs/sql/045-pill-identification.sql")));
        return db;
    }

    // 외부 API나 실 DB 쓰기 없이 실제 식별 단서 전체와 독립적으로 제공된 사진 한 장을 검증한다.
    @Test
    @EnabledIfEnvironmentVariable(named = "PILL_REGRESSION_IMAGE", matches = ".+")
    void findsExpectedProductInCatalogSnapshot() throws Exception {
        var db = createCatalog();
        var mapper = new JsonMapper();
        var data = Files.readAllLines(Path.of(System.getenv("PILL_REGRESSION_CATALOG"))).stream()
                .map(line -> mapper.readValue(line, String[].class)).toList();
        db.batchUpdate("""
                INSERT INTO drug_products(id,item_code,name,source_url,pill_image_url,imprint_front,imprint_back,
                    pill_shape,pill_color1,pill_color2,line_front,line_back,pill_identified)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,TRUE)
                """, data, 500, (stmt, row) -> {
            stmt.setLong(1, Long.parseLong(row[0]));
            stmt.setString(2, row[1]);
            stmt.setString(3, row[1]);
            stmt.setString(4, "https://nedrug.mfds.go.kr/pbp/CCBBB01/getItemDetail?itemSeq=" + row[1]);
            stmt.setString(5, "https://nedrug.mfds.go.kr/pbp/cmn/itemImageDownload/" + row[2]);
            for (int i = 3; i < 10; i++) stmt.setString(i + 3, row[i]);
        });
        var files = mock(PhotoFiles.class);
        when(files.verified(1, 1)).thenReturn(Files.readAllBytes(Path.of(System.getenv("PILL_REGRESSION_IMAGE"))));
        var redactor = new PhotoRedactor("local", db, mapper);
        var reader = new PhotoReader(mock(ChatClient.class), redactor);
        var subject = new PhotoIdentification(files, reader, new PhotoEvidenceRepository(db));
        try {
            long start = System.nanoTime();
            var ids = subject.identify(1, 1).cards().stream().map(PhotoIdentification.Candidate::productId).toList();
            System.out.printf("PILL_REGRESSION catalog=%d candidates=%s cold=%dms%n", data.size(), ids,
                    (System.nanoTime()-start)/1_000_000);
            Long expected = db.queryForObject("SELECT id FROM drug_products WHERE item_code=?", Long.class,
                    System.getenv("PILL_REGRESSION_CODE"));
            assertThat(ids).contains(expected).hasSizeLessThanOrEqualTo(3).doesNotHaveDuplicates();
        } finally {
            redactor.close();
        }
    }
}
