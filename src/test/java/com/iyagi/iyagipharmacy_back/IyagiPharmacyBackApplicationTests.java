package com.iyagi.iyagipharmacy_back;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

/** 실제 DB 환경 변수가 없어도 애플리케이션 빈 구성이 시작되는지 확인한다. */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:context-load;MODE=MySQL",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.ai.openai.api-key=context-test",
        "spring.ai.openai.base-url=http://127.0.0.1:1"
})
class IyagiPharmacyBackApplicationTests {

    /** 변경된 지역·인증 빈을 포함해 Spring 컨텍스트가 생성되는지 확인한다. */
    @Test
    void contextLoads() {
    }

}
