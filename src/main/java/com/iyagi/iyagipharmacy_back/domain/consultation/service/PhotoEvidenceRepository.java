package com.iyagi.iyagipharmacy_back.domain.consultation.service;

import com.iyagi.iyagipharmacy_back.domain.consultation.service.PhotoClues.Item;
import com.iyagi.iyagipharmacy_back.domain.consultation.service.PhotoClues.Kind;
import com.iyagi.iyagipharmacy_back.domain.consultation.service.PhotoIdentification.Candidate;
import com.iyagi.iyagipharmacy_back.domain.consultation.dto.ConsultationCard.Clue;
import com.iyagi.iyagipharmacy_back.domain.consultation.dto.ConsultationCard.Source;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.stereotype.Repository;

@Repository
class PhotoEvidenceRepository {
    private static final String DETAIL = "https://nedrug.mfds.go.kr/pbp/CCBBB01/getItemDetail?itemSeq=";
    private static final String PILL_SOURCE = "https://www.data.go.kr/data/15057639/openapi.do";
    private static final String SELECT = """
            SELECT id, item_code, name, category, manufacturer, strength, source_url,
                   imprint_front, imprint_back, pill_shape, pill_color1, pill_color2, line_front, line_back
            FROM drug_products WHERE
            """;
    private final JdbcTemplate db;

    PhotoEvidenceRepository(JdbcTemplate db) {
        this.db = db;
    }

    boolean searchable(Kind kind, Item item) {
        if (kind == Kind.PILL) {
            return !blank(item.imprintFront()) || !blank(item.imprintBack())
                    || (!blank(item.shape()) && item.colors() != null && item.colors().stream().anyMatch(c -> !blank(c)));
        }
        return !blank(item.productName()) && norm(item.productName()).length() >= 2;
    }

    List<Candidate> find(Kind kind, Item item) {
        boolean pill = kind == Kind.PILL;
        String sql;
        Object[] args;
        requireEvidence(pill);
        if (pill) {
            String mark = blank(item.imprintFront()) ? item.imprintBack() : item.imprintFront();
            if (blank(mark)) {
                sql = "pill_identified=TRUE AND pill_shape=?";
                args = new Object[]{item.shape().strip()};
            } else {
                sql = "pill_identified=TRUE AND (LOWER(REPLACE(imprint_front,' ',''))=?"
                        + " OR LOWER(REPLACE(imprint_back,' ',''))=?)";
                args = new Object[]{norm(mark), norm(mark)};
            }
        } else {
            // OCR 문자열에 포함된 %와 _를 와일드카드로 해석하지 않는다.
            sql = "LOWER(REPLACE(name,' ','')) LIKE ? ESCAPE '!'";
            String name = norm(item.productName()).replace("!", "!!").replace("%", "!%").replace("_", "!_");
            args = new Object[]{name + "%"};
        }

        // 단서가 여럿이면 전부 대조한 뒤에만 후보 수를 제한한다.
        ResultSetExtractor<List<Candidate>> extract = rows -> {
            var cards = new ArrayList<Candidate>();
            while (rows.next() && cards.size() < 6) {
                String url = rows.getString("source_url");
                if (!(DETAIL + rows.getString("item_code")).equals(url)) continue;
                var matches = new ArrayList<Clue>();
                boolean matched = pill ? pillMatches(rows, item, matches) : labelMatches(rows, item, matches);
                if (!matched) continue;
                cards.add(new Candidate(rows.getLong("id"), rows.getString("name"), type(rows.getString("category")),
                        List.copyOf(matches), sources(pill, url)));
            }
            return cards;
        };
        return db.query(SELECT + sql + " ORDER BY id", extract, args);
    }

    private void requireEvidence(boolean pill) {
        // 동기화 전의 빈 자료를 정상적인 후보 없음으로 안내하지 않는다.
        String available = pill ? "pill_identified=TRUE" : "source_url IS NOT NULL";
        if (db.queryForList("SELECT 1 FROM drug_products WHERE " + available + " LIMIT 1", Integer.class).isEmpty()) {
            throw new PhotoIdentification.EvidenceUnavailable();
        }
    }

    // 각인이 없거나 일부만 읽힌 경우. 색상이 다르거나 양면 단서가 충돌하면 검색을 완화하지 않는다.
    List<Candidate> similar(Item item) {
        if (blank(item.shape()) || item.colors() == null || item.colors().isEmpty()
                || item.colors().stream().anyMatch(PhotoEvidenceRepository::blank)
                || !blank(item.imprintBack()) || !blank(item.lineBack())) return List.of();
        String mark = blank(item.imprintFront()) ? "" : norm(item.imprintFront());
        if (mark.isEmpty()) requireEvidence(true);
        if (!mark.isEmpty() && !mark.matches("[a-z0-9]{3,8}")) return List.of();
        String shape = item.shape().strip();
        String related = switch (shape) {
            case "장방형" -> "타원형";
            case "타원형" -> "장방형";
            default -> shape;
        };
        String color = item.colors().getFirst();
        String sql = SELECT + """
                pill_identified=TRUE AND pill_shape IN (?,?)
                AND (pill_color1=? OR pill_color2=?)
                ORDER BY id
                """;
        record Ranked(int score, Candidate card) {}
        return db.query(sql, (ResultSetExtractor<List<Candidate>>) rows -> {
            var best = new ArrayList<Ranked>();
            while (rows.next()) {
                String url = rows.getString("source_url");
                if (!(DETAIL + rows.getString("item_code")).equals(url)) continue;
                String actualShape = rows.getString("pill_shape");
                var clues = new ArrayList<Clue>();
                int score = 0;
                for (String side : List.of("front", "back")) {
                    String actual = rows.getString("imprint_" + side);
                    String line = rows.getString("line_" + side);
                    if (!blank(item.lineFront()) && !item.lineFront().equals(line)) continue;
                    int sideScore;
                    if (mark.isEmpty()) sideScore = blank(actual) ? 3 : 1;
                    else if (blank(actual)) continue;
                    else if (norm(actual).equals(mark)) sideScore = 40;
                    else if (List.of(actual.toLowerCase(Locale.ROOT).split("\\s+")).contains(mark)) sideScore = 20;
                    else continue;
                    score = Math.max(score, sideScore);
                }
                if (score == 0) continue;
                if (!mark.isEmpty()) clues.add(new Clue("IMPRINT", item.imprintFront()));
                if (!blank(item.lineFront())) clues.add(new Clue("LINE", item.lineFront()));
                if (shape.equals(actualShape)) {
                    clues.add(new Clue("SHAPE", shape));
                    score += 8;
                } else if (mark.isEmpty() && item.colors().size() == 1 && blank(item.lineFront())) continue;
                String first = rows.getString("pill_color1");
                String second = rows.getString("pill_color2");
                boolean compatible = true;
                for (String observed : item.colors()) {
                    if (!match("COLOR", observed, first, clues) && !match("COLOR", observed, second, clues)) {
                        compatible = false;
                        break;
                    }
                }
                if (!compatible) continue;
                if (item.colors().size() == 1 && !blank(second) && !second.equals(first)) continue;
                if (best.size() == 5 && best.getLast().score() >= score) continue;
                var card = new Candidate(rows.getLong("id"), rows.getString("name"), type(rows.getString("category")),
                        List.copyOf(clues), sources(true, url));
                best.add(new Ranked(score, card));
                best.sort(java.util.Comparator.comparingInt(Ranked::score).reversed());
                if (best.size() > 5) best.removeLast();
            }
            return best.stream().map(Ranked::card).toList();
        }, shape, related, color, color);
    }

    private static List<Source> sources(boolean pill, String url) {
        var detail = new Source("식품의약품안전처 의약품안전나라", url);
        return pill ? List.of(new Source("식약처 의약품 낱알식별 정보", PILL_SOURCE), detail) : List.of(detail);
    }

    private static boolean pillMatches(ResultSet r, Item item, List<Clue> clues) throws SQLException {
        // 사진에서 먼저 보이는 면이 공식 앞면과 다를 수 있다. 각인과 분할선은 같은 면끼리 대조한다.
        if (!sides(r, item, "front", "back", clues)) {
            clues.clear();
            if (!sides(r, item, "back", "front", clues)) return false;
        }
        if (!match("SHAPE", item.shape(), r.getString("pill_shape"), clues)) return false;
        if (item.colors() != null) {
            for (String color : item.colors()) {
                if (blank(color)) continue;
                if (!match("COLOR", color, r.getString("pill_color1"), clues)
                        && !match("COLOR", color, r.getString("pill_color2"), clues)) return false;
            }
        }
        return true;
    }

    private static boolean sides(ResultSet r, Item item, String first, String second, List<Clue> clues) throws SQLException {
        return match("IMPRINT", item.imprintFront(), r.getString("imprint_" + first), clues)
                && match("IMPRINT", item.imprintBack(), r.getString("imprint_" + second), clues)
                && match("LINE", item.lineFront(), r.getString("line_" + first), clues)
                && match("LINE", item.lineBack(), r.getString("line_" + second), clues);
    }

    private static boolean labelMatches(ResultSet r, Item item, List<Clue> clues) throws SQLException {
        String name = r.getString("name");
        if (!norm(name).startsWith(norm(item.productName()))) return false;
        clues.add(new Clue("PRODUCT_NAME", item.productName().strip()));
        if (!match("MANUFACTURER", item.manufacturer(), r.getString("manufacturer"), clues)) return false;
        if (blank(item.strength())) return true;

        // 허가 자료에 함량 열이 비어 있는 경우에만 품목명에 명시된 수치와 단위를 사용한다.
        String strength = units(item.strength());
        if (!strength.matches("\\d+(?:\\.\\d+)?(?:mg|g|μg|ml|%)")) return false;
        String stored = r.getString("strength");
        if (!blank(stored)) {
            if (!units(stored).equals(strength)) return false;
        } else if (!Pattern.compile("(?<![\\d.])" + Pattern.quote(strength) + "(?![a-z0-9/])")
                .matcher(units(name)).find()) return false;
        clues.add(new Clue("STRENGTH", item.strength().strip()));
        return true;
    }

    private static String units(String s) {
        return norm(s).replace("밀리그램","mg").replace("마이크로그램","μg")
                .replace("밀리리터","ml").replace("그램","g").replace("mcg","μg").replace("µg","μg");
    }

    private static boolean match(String field, String observed, String official, List<Clue> clues) {
        if (blank(observed)) return true;
        if (blank(official) || !norm(observed).equals(norm(official))) return false;
        var clue = new Clue(field, official);
        if (!clues.contains(clue)) clues.add(clue);
        return true;
    }

    private static String type(String category) {
        if (blank(category)) return null;
        return switch (category.strip()) {
            case "일반의약품", "[일반의약품]", "OTC" -> "OTC";
            case "전문의약품", "[전문의약품]", "ETC", "RX" -> "ETC";
            default -> category;
        };
    }

    private static String norm(String s) {
        return s.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
