package com.iyagi.iyagipharmacy_back.domain.drug.dto;

import com.iyagi.iyagipharmacy_back.domain.drug.entity.DrugProduct;

public record DrugDetailResponse(long productId, String itemCode, String name, String category,
        String manufacturer, String dosageForm, String strength, String indications, String directions,
        String doseFrequency, String precautions, String adverseEffects, String sourceUrl,
        String imprintFront, String imprintBack, String pillImageUrl, String shelfLifeText) {

    public static DrugDetailResponse from(DrugProduct product) {
        return new DrugDetailResponse(product.getId(), product.getItemCode(), product.getName(),
                product.getCategory(), product.getManufacturer(), product.getDosageForm(),
                product.getStrength(), product.getIndications(), product.getDirections(),
                product.getDoseFrequency(), product.getPrecautions(), product.getAdverseEffects(),
                product.getSourceUrl(), product.getImprintFront(), product.getImprintBack(),
                product.getPillImageUrl(), product.getShelfLifeText());
    }
}
