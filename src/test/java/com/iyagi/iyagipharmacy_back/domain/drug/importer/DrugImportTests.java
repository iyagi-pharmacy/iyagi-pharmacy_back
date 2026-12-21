package com.iyagi.iyagipharmacy_back.domain.drug.importer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class DrugImportTests {
    @TempDir Path dir;

    @Test
    void readsOfficialPagesAndKeepsIdAndMissingValuesOnRetry() throws Exception {
        var db = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        var jdbc = new JdbcTemplate(db);
        jdbc.execute("""
                CREATE TABLE drug_products (id BIGINT AUTO_INCREMENT PRIMARY KEY, item_code VARCHAR(64) UNIQUE,
                    name VARCHAR(255) NOT NULL, category VARCHAR(32), manufacturer VARCHAR(255), indications TEXT,
                    directions TEXT, precautions TEXT, interactions TEXT, adverse_effects TEXT, source_url VARCHAR(2048),
                    pill_image_url VARCHAR(2048), shelf_life_text VARCHAR(500))
                """);
        Path easyFile = dir.resolve("easy.json");
        Files.writeString(easyFile, """
                {"header":{"resultCode":"00"},"body":{"items":[{"itemSeq":"001","itemName":"예시",
                "efcyQesitm":"효능 원문","atpnWarnQesitm":"경고","atpnQesitm":"주의","intrcQesitm":"상호작용 원문","seQesitm":null}]}}
                """);
        Path permitFile = dir.resolve("permit.json");
        Files.writeString(permitFile, """
                {"header":{"resultCode":"00"},"body":{"items":[{"item":{"ITEM_SEQ":"001","ITEM_NAME":"허가명",
                "ETC_OTC_CODE":"일반의약품","UD_DOC_DATA":"<DOC><SECTION><PARAGRAPH>용법 원문</PARAGRAPH></SECTION></DOC>"}}]}}
                """);
        var permit = DrugImportCommand.readItems(permitFile.toFile(), "ITEM_SEQ");
        DrugImportCommand.importItems(db, DrugImportCommand.readItems(easyFile.toFile(), "itemSeq"), permit);
        assertThat(jdbc.queryForObject("select interactions from drug_products", String.class)).isEqualTo("상호작용 원문");
        Long id = jdbc.queryForObject("select id from drug_products", Long.class);

        // 허가 자료만 다시 받아도 e약은요에서 가져온 상호작용은 유지해야 한다.
        Files.writeString(permitFile, """
                [{"ITEM_SEQ":"001","ITEM_NAME":"허가명","NB_DOC_DATA":"<DOC><PARAGRAPH>허가 주의사항</PARAGRAPH></DOC>"}]
                """);
        DrugImportCommand.importItems(db, Map.of(), DrugImportCommand.readItems(permitFile.toFile(), "ITEM_SEQ"));
        var updated = jdbc.queryForMap("select precautions, interactions from drug_products where id = ?", id);
        assertThat(updated.get("precautions")).isEqualTo("허가 주의사항");
        assertThat(updated.get("interactions")).isEqualTo("상호작용 원문");

        Files.writeString(easyFile, """
                [{"itemSeq":"001","itemName":"예시","efcyQesitm":"  ","atpnQesitm":"갱신된 주의"}]
                """);
        DrugImportCommand.importItems(db, DrugImportCommand.readItems(easyFile.toFile(), "itemSeq"), permit);
        var row = jdbc.queryForMap("select * from drug_products");
        assertThat(row.get("id")).isEqualTo(id);
        assertThat(row.get("name")).isEqualTo("허가명");
        assertThat(row.get("category")).isEqualTo("일반의약품");
        assertThat(row.get("indications")).isEqualTo("효능 원문");
        assertThat(row.get("directions")).isEqualTo("용법 원문");
        assertThat(row.get("precautions")).isEqualTo("갱신된 주의");
        assertThat(row.get("interactions")).isNull();
        assertThat(row.get("adverse_effects")).isNull();
        assertThat(row.get("source_url")).isEqualTo("https://nedrug.mfds.go.kr/pbp/CCBBB01/getItemDetail?itemSeq=001");

        // 두 번째 품목의 필수값 오류가 첫 번째 품목 갱신까지 롤백하는지 확인한다.
        Files.writeString(easyFile, """
                [{"itemSeq":"001","itemName":"롤백 대상"},{"itemSeq":"002"}]
                """);
        var invalid = DrugImportCommand.readItems(easyFile.toFile(), "itemSeq");
        assertThatThrownBy(() -> DrugImportCommand.importItems(db, invalid, Map.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(jdbc.queryForObject("select name from drug_products", String.class)).isEqualTo("허가명");
    }
    @Test
    void refreshesOnlyRegisteredPillsAndRollsBackInvalidSnapshots() throws Exception {
        var db = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        var jdbc = new JdbcTemplate(db);
        jdbc.execute("""
                CREATE TABLE drug_products (id BIGINT PRIMARY KEY, item_code VARCHAR(64) UNIQUE,
                    name VARCHAR(255), precautions TEXT, imprint_front VARCHAR(120), imprint_back VARCHAR(120),
                    dosage_form VARCHAR(100), pill_image_url VARCHAR(2048))
                """);
        jdbc.execute(Files.readString(Path.of("docs/sql/045-pill-identification.sql")));
        jdbc.update("INSERT INTO drug_products(id,item_code,name,precautions) VALUES (41,'001','기존명','주의'),(42,'002','두번째',NULL)");
        Path file = dir.resolve("pills.json");
        Files.writeString(file, """
                {"header":{"resultCode":"00"},"body":{"items":{"item":[
                    {"ITEM_SEQ":"001","PRINT_FRONT":" A ","PRINT_BACK":"B","DRUG_SHAPE":"원형",
                    "COLOR_CLASS1":"하양","COLOR_CLASS2":"분홍","LINE_FRONT":"-","LINE_BACK":"+",
                    "ITEM_IMAGE":"https://example.test/item","FORM_CODE_NAME":"정제"},
                    {"ITEM_SEQ":"002","PRINT_FRONT":"C"},{"ITEM_SEQ":"003","PRINT_FRONT":"D"}]}}}
                """);
        var pills = DrugImportCommand.readItems(file.toFile(), "ITEM_SEQ");
        assertThat(DrugImportCommand.importPills(db, pills)).isEqualTo(2);
        assertThat(DrugImportCommand.importPills(db, pills)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM drug_products", Integer.class)).isEqualTo(2);
        var row = jdbc.queryForMap("SELECT * FROM drug_products WHERE id=41");
        assertThat(row.get("name")).isEqualTo("기존명");
        assertThat(row.get("precautions")).isEqualTo("주의");
        assertThat(row.get("imprint_front")).isEqualTo("A");
        assertThat(row.get("imprint_back")).isEqualTo("B");
        assertThat(row.get("pill_shape")).isEqualTo("원형");
        assertThat(row.get("pill_color1")).isEqualTo("하양");
        assertThat(row.get("pill_color2")).isEqualTo("분홍");
        assertThat(row.get("line_front")).isEqualTo("-");
        assertThat(row.get("line_back")).isEqualTo("+");
        assertThat(row.get("dosage_form")).isEqualTo("정제");
        assertThat(row.get("pill_image_url")).isEqualTo("https://example.test/item");

        assertThatThrownBy(() -> DrugImportCommand.importPills(db, Map.of("003", pills.get("003"))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> DrugImportCommand.importPills(db, Map.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM drug_products WHERE pill_identified", Integer.class)).isEqualTo(2);

        Files.writeString(file, """
                [{"ITEM_SEQ":"001","PRINT_FRONT":"NEW"}]
                """);
        DrugImportCommand.importPills(db, DrugImportCommand.readItems(file.toFile(), "ITEM_SEQ"));
        assertThat(jdbc.queryForObject("SELECT imprint_front FROM drug_products WHERE id=41", String.class)).isEqualTo("NEW");
        assertThat(jdbc.queryForObject("SELECT imprint_back FROM drug_products WHERE id=41", String.class)).isNull();
        assertThat(jdbc.queryForObject("SELECT pill_identified FROM drug_products WHERE id=42", Boolean.class)).isFalse();
        assertThat(jdbc.queryForObject("SELECT imprint_front FROM drug_products WHERE id=42", String.class)).isNull();
    }
}
