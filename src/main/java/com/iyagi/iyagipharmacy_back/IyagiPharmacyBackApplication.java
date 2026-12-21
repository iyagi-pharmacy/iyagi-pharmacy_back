package com.iyagi.iyagipharmacy_back;

import com.iyagi.iyagipharmacy_back.domain.drug.importer.DrugImportCommand;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.data.jpa.repository.config.EnableJpaAuditing;

@EnableJpaAuditing
@SpringBootApplication
public class IyagiPharmacyBackApplication {

    public static void main(String[] args) {
        if (args.length > 0 && "--import-drugs".equals(args[0])) {
            DrugImportCommand.run(args);
            return;
        }
        SpringApplication.run(IyagiPharmacyBackApplication.class, args);
    }

}
