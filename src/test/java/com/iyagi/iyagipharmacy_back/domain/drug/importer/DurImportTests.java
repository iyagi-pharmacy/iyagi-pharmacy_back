package com.iyagi.iyagipharmacy_back.domain.drug.importer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.FileSystemResource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

class DurImportTests {
    @TempDir Path dir;
    private final DriverManagerDataSource db = new DriverManagerDataSource(
            "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
    private final JdbcTemplate jdbc = new JdbcTemplate(db);
    private final LocalDate date = LocalDate.of(2026, 1, 1);

    @BeforeEach
    void setup() {
        jdbc.execute("CREATE TABLE drug_products(id BIGINT PRIMARY KEY, item_code VARCHAR(64) UNIQUE)");
        jdbc.update("INSERT INTO drug_products VALUES (9,'001'),(2,'002'),(3,'003')");
        jdbc.execute("""
                CREATE TABLE dur_interactions(id BIGINT AUTO_INCREMENT PRIMARY KEY,
                    first_drug_id BIGINT NOT NULL REFERENCES drug_products(id),
                    second_drug_id BIGINT NOT NULL REFERENCES drug_products(id),
                    rule_code VARCHAR(80) NOT NULL, reason TEXT NOT NULL, source_url VARCHAR(2048))
                """);
        new ResourceDatabasePopulator(new FileSystemResource("docs/sql/052-dur-interactions.sql")).execute(db);
    }

    private String row(String a, String b, String code, String reason) {
        return """
                {"item":{"TYPE_NAME":"병용금기","TYPE_CODE":"%s","ITEM_SEQ":"%s","MIXTURE_ITEM_SEQ":"%s",
                "DUR_SEQ":"D%s","MIXTURE_DUR_SEQ":"D%s","PROHBT_CONTENT":"%s"}}
                """.formatted(code, a, b, a, b, reason);
    }

    private void page(int number, int total, String... rows) throws Exception {
        Files.writeString(dir.resolve(number + ".json"), """
                {"header":{"resultCode":"00"},"body":{"pageNo":%d,"totalCount":%d,"numOfRows":2,"items":[%s]}}
                """.formatted(number, total, String.join(",", rows)));
    }

    @Test
    void normalizesBothDirectionsAndReplacesOnlyWithCompleteSnapshot() throws Exception {
        page(1, 4, row("001","002","A","근거"), row("002","001","A","근거"));
        page(2, 4, row("001","002","B","추가"), row("001","999","C","미등록"));
        assertThat(DurImport.importPages(db, date, dir.toFile())).isEqualTo(2);
        assertThat(DurImport.importPages(db, date, dir.toFile())).isEqualTo(2);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM dur_interactions WHERE first_drug_id=2 AND second_drug_id=9
                AND dur_seq_low='D002' AND dur_seq_high='D001'
                """, Integer.class)).isEqualTo(2);
        jdbc.update("INSERT INTO drug_products VALUES (4,'004')");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM dur_products", Integer.class)).isEqualTo(3);
        Files.delete(dir.resolve("2.json"));
        assertThatThrownBy(() -> DurImport.importPages(db, date, dir.toFile()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(jdbc.queryForObject("SELECT status FROM dur_sync", String.class)).isEqualTo("FAILED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM dur_interactions", Integer.class)).isEqualTo(2);
        page(1, 1, row("001","002","A","변경"));
        DurImport.importPages(db, date.plusDays(1), dir.toFile());
        assertThat(jdbc.queryForObject("SELECT reason FROM dur_interactions", String.class)).isEqualTo("변경");
        assertThat(jdbc.queryForObject("SELECT data_as_of FROM dur_sync WHERE status='READY'", LocalDate.class))
                .isEqualTo(date.plusDays(1));
    }

    @Test
    void rejectsOlderSnapshotWithoutChangingReadyStateOrAttempt() throws Exception {
        page(1, 1, row("001","002","A","최신"));
        DurImport.importPages(db, date, dir.toFile());
        String sync = "SELECT attempt, status, data_as_of FROM dur_sync WHERE id=1";
        var before = jdbc.queryForMap(sync);
        page(1, 1, row("001","003","B","이전"));

        assertThatThrownBy(() -> DurImport.importPages(db, date.minusDays(1), dir.toFile()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("이전 기준일");
        assertThat(jdbc.queryForMap(sync)).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT status FROM dur_sync", String.class)).isEqualTo("READY");
        assertThat(jdbc.queryForObject("SELECT reason FROM dur_interactions", String.class)).isEqualTo("최신");
    }

    @Test
    void rollsBackFailedWriteAndKeepsLastSuccessfulDate() throws Exception {
        page(1, 1, row("001","002","A","원본"));
        DurImport.importPages(db, date, dir.toFile());
        page(1, 1, row("001","003","A".repeat(81),"오류"));
        assertThatThrownBy(() -> DurImport.importPages(db, date.plusDays(1), dir.toFile()))
                .isInstanceOf(DataAccessException.class);
        assertThat(jdbc.queryForObject("SELECT reason FROM dur_interactions", String.class)).isEqualTo("원본");
        assertThat(jdbc.queryForObject("SELECT data_as_of FROM dur_sync WHERE status='FAILED'", LocalDate.class))
                .isEqualTo(date);
    }

    @Test
    void preservesRulesWithoutEvidenceAndRejectsConflictingDuplicates() throws Exception {
        page(1, 2, row("001","002","A"," "), row("002","003","B","누락").replace("\"누락\"", "null"));
        assertThat(DurImport.importPages(db, date, dir.toFile())).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM dur_interactions WHERE reason IS NULL", Integer.class))
                .isEqualTo(2);
        page(1, 2, row("001","002","A","원본"), row("002","001","A","상충"));
        assertThatThrownBy(() -> DurImport.importPages(db, date, dir.toFile())).hasMessageContaining("금기내용");
        assertThat(jdbc.queryForObject("SELECT status FROM dur_sync", String.class)).isEqualTo("FAILED");
    }
}
