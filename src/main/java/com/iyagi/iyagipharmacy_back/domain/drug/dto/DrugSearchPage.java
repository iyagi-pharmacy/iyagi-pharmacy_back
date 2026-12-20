package com.iyagi.iyagipharmacy_back.domain.drug.dto;

import com.iyagi.iyagipharmacy_back.domain.drug.repository.DrugProductRepository.Candidate;
import java.util.List;

public record DrugSearchPage(List<Item> items, int page, boolean hasNext) {
    public record Item(long productId, String name, String category, String manufacturer,
                       String dosageForm, String strength) {
        public static Item from(Candidate row) {
            return new Item(row.getId(), row.getName(), row.getCategory(), row.getManufacturer(),
                    row.getDosageForm(), row.getStrength());
        }
    }
}
