package com.iyagi.iyagipharmacy_back.domain.pharmacy;

import com.iyagi.iyagipharmacy_back.domain.region.entity.Region;
import java.io.IOException;
import java.io.ByteArrayInputStream;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.LongSupplier;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.w3c.dom.Element;
import org.xml.sax.SAXException;

@Component
class NemcPharmacyClient {
    private static final Logger log = LoggerFactory.getLogger(NemcPharmacyClient.class);
    private static final int PAGE_SIZE = 100;
    private static final int MAX_PAGES = 15;

    private static final Duration SEARCH_TIMEOUT = Duration.ofSeconds(4);
    private static final Duration PAGE_TIMEOUT = Duration.ofSeconds(2);
    private static final Duration CACHE_TTL = Duration.ofMinutes(5);
    private static final int CACHE_MAX_REGIONS = 256;

    private final HttpClient httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build();
    private final RestClient client;
    private final LinkedHashMap<String, CachedRegion> cache = new LinkedHashMap<>();
    private final String serviceKey;

    NemcPharmacyClient(RestClient.Builder builder,
                       @Value("${app.pharmacy.nemc-service-key:}") String key) {
        this.serviceKey = normalizeKey(key.strip());
        this.client = builder.baseUrl("https://apis.data.go.kr").build();
    }

    private static String normalizeKey(String key) {
        try {
            return key.contains("%") ? URLDecoder.decode(key, StandardCharsets.UTF_8) : key;
        } catch (IllegalArgumentException exception) {
            log.warn("NEMC_PHARMACY_SERVICE_KEY의 퍼센트 인코딩이 올바르지 않아 공공 약국 운영시간 조회를 비활성화합니다.");
            return "";
        }
    }

    List<Entry> search(Region region) {
        return search(region, System::nanoTime);
    }

    List<Entry> search(Region region, LongSupplier nanoTime) {
        if (serviceKey.isBlank()) return List.of();
        long startedAt = nanoTime.getAsLong();
        var cached = cachedEntries(region.getCode(), startedAt);
        if (cached != null) return cached;

        String district = region.getName().equals(region.getProvinceName()) ? "" : region.getName();
        var entries = new ArrayList<Entry>();
        long deadline = startedAt + SEARCH_TIMEOUT.toNanos();
        try {
            for (int page = 1; page <= MAX_PAGES; page++) {
                long remainingNanos = deadline - nanoTime.getAsLong();
                if (remainingNanos <= 0) return List.of();
                var requestFactory = new JdkClientHttpRequestFactory(httpClient);
                requestFactory.setReadTimeout(Duration.ofNanos(Math.min(remainingNanos, PAGE_TIMEOUT.toNanos())));
                var pageClient = client.mutate().requestFactory(requestFactory).build();
                int requestedPage = page;
                byte[] xml = pageClient.get().uri(uri -> uri
                                .path("/B552657/ErmctInsttInfoInqireService/getParmacyListInfoInqire")
                                .queryParam("serviceKey", "{serviceKey}")
                                .queryParam("Q0", "{province}")
                                .queryParamIfPresent("Q1", district.isEmpty() ? java.util.Optional.empty()
                                        : java.util.Optional.of("{district}"))
                                .queryParam("pageNo", requestedPage)
                                .queryParam("numOfRows", PAGE_SIZE)
                                .build(serviceKey, region.getProvinceName(), district))
                        .retrieve().body(byte[].class);
                if (xml == null || deadline - nanoTime.getAsLong() <= 0) return List.of();
                Element root = parse(xml);
                if (!"00".equals(text(root, "resultCode"))) return List.of();

                var items = root.getElementsByTagName("item");
                for (int index = 0; index < items.getLength(); index++) {
                    var item = (Element) items.item(index);
                    entries.add(new Entry(text(item, "dutyName"), text(item, "dutyAddr"),
                            text(item, "dutyTel1"), PharmacyHours.fromNemc(item)));
                }
                int total = Integer.parseInt(text(root, "totalCount"));
                int pageSize = Integer.parseInt(text(root, "numOfRows"));
                long completedAt = nanoTime.getAsLong();
                if (deadline - completedAt <= 0) return List.of();
                if ((long) page * pageSize >= total) {
                    if (entries.size() != total) return List.of();
                    var complete = List.copyOf(entries);
                    remember(region.getCode(), complete, completedAt);
                    return complete;
                }
                if (items.getLength() == 0) return List.of();
            }
        } catch (RestClientException | ParserConfigurationException | SAXException | IOException
                 | NumberFormatException failure) {
            // 운영시간 조회 실패 시 기존 카카오 마커를 계속 제공한다.
            return List.of();
        }
        return List.of();
    }

    private synchronized List<Entry> cachedEntries(String regionCode, long now) {
        var cached = cache.get(regionCode);
        if (cached == null) return null;
        if (cached.expiresAt() - now > 0) return cached.entries();
        cache.remove(regionCode);
        return null;
    }

    private synchronized void remember(String regionCode, List<Entry> entries, long completedAt) {
        cache.values().removeIf(cached -> cached.expiresAt() - completedAt <= 0);
        cache.remove(regionCode);
        if (cache.size() >= CACHE_MAX_REGIONS) cache.pollFirstEntry();
        cache.put(regionCode, new CachedRegion(entries, completedAt + CACHE_TTL.toNanos()));
    }

    private record CachedRegion(List<Entry> entries, long expiresAt) { }

    static String text(Element element, String tag) {
        var nodes = element.getElementsByTagName(tag);
        return nodes.getLength() == 0 ? "" : nodes.item(0).getTextContent().strip();
    }

    private static Element parse(byte[] xml) throws ParserConfigurationException, IOException, SAXException {
        var factory = DocumentBuilderFactory.newDefaultInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        return factory.newDocumentBuilder().parse(new ByteArrayInputStream(xml)).getDocumentElement();
    }

    record Entry(String name, String address, String phone, PharmacyHours hours) { }
}
