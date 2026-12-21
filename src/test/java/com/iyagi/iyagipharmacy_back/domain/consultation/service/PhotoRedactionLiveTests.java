package com.iyagi.iyagipharmacy_back.domain.consultation.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doAnswer;

import java.io.ByteArrayInputStream;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

// 명시적으로 요청할 때만 고정된 합성 처방전으로 로컬 OCR과 실제 모델을 연결한다.
@EnabledIfEnvironmentVariable(named = "PHOTO_LIVE_TEST", matches = "true")
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:photo_redaction;MODE=MySQL",
        "spring.datasource.username=sa", "spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=create-drop", "spring.jpa.show-sql=false",
        "app.photo.redactor=local"
})
class PhotoRedactionLiveTests {
    @Autowired JdbcTemplate db;
    @MockitoSpyBean PhotoRedactor redactor;
    @Autowired PhotoReader reader;
    @Autowired PhotoEvidenceRepository evidence;

    @Test
    void recognizesOnlyTheSyntheticMedicationAfterLocalRedaction() throws Exception {
        db.update("""
                INSERT INTO drug_products(id,item_code,name,manufacturer,source_url)
                VALUES (1,'001','예시정50밀리그램','예시제약','https://nedrug.mfds.go.kr/pbp/CCBBB01/getItemDetail?itemSeq=001'),
                       (2,'002','예시정150밀리그램','예시제약','https://nedrug.mfds.go.kr/pbp/CCBBB01/getItemDetail?itemSeq=002')
                """);
        byte[] input = new ClassPathResource("photo/synthetic-label.png").getContentAsByteArray();
        doAnswer(call -> {
            var clean = (PhotoRedactor.Sanitized) call.callRealMethod();
            var png = ImageIO.read(new ByteArrayInputStream(clean.png()));
            assertThat(png.getHeight()).isEqualTo(160);
            assertThat(png.getWidth()).isEqualTo(640);
            return clean;
        }).when(redactor).sanitize(input);
        var clues = reader.extract(input);
        assertThat(clues.items()).hasSize(1);
        assertThat(evidence.find(clues.imageType(), clues.items().getFirst()))
                .extracting(PhotoIdentification.Candidate::productId).containsExactly(1L);
    }
}
