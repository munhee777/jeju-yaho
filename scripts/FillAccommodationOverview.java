import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Properties;
import java.util.regex.Pattern;

/**
 * 소개글(OVERVIEW)이 빈 숙소를 한국관광공사 TourAPI(국문 관광정보 서비스) detailCommon2로 채운다.
 * 이미 소개글이 있는 숙소는 건드리지 않으므로 다시 실행해도 안전하다. 로컬 Redis의 목록 캐시는 TTL(10분) 뒤에 갱신된다.
 *
 * 실행: ./gradlew fillOverview   (키·DB 비밀번호는 application-secret.properties에서 읽는다)
 */
public class FillAccommodationOverview {

    public static void main(String[] args) throws Exception {
        Properties config = load("src/main/resources/application.properties");
        config.putAll(load("src/main/resources/application-secret.properties"));
        String key = config.getProperty("tour.api.key").trim();
        // 인코딩된 키(%가 있음)와 디코딩된 키를 모두 받는다
        String serviceKey = key.contains("%") ? key : URLEncoder.encode(key, StandardCharsets.UTF_8);

        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

        try (var db = DriverManager.getConnection(config.getProperty("spring.datasource.url"),
                config.getProperty("spring.datasource.username"), config.getProperty("spring.datasource.password"))) {
            var ids = new ArrayList<String>();
            // TourAPI에서 온 숙소는 contentId가 숫자다. 호스트가 직접 등록한 숙소도 번호가 숫자라 함께 조회된다
            try (var rows = db.createStatement().executeQuery(
                    "SELECT CONTENT_ID FROM ACCOMMODATION WHERE (OVERVIEW IS NULL OR DBMS_LOB.GETLENGTH(OVERVIEW) = 0) "
                            + "AND REGEXP_LIKE(CONTENT_ID, '^[0-9]+$') ORDER BY CONTENT_ID")) {
                while (rows.next()) ids.add(rows.getString(1));
            }
            System.out.println("대상 " + ids.size() + "곳");

            int filled = 0, empty = 0;
            var update = db.prepareStatement("UPDATE ACCOMMODATION SET OVERVIEW = ? WHERE CONTENT_ID = ?");
            for (String id : ids) {
                var request = HttpRequest.newBuilder(URI.create("https://apis.data.go.kr/B551011/KorService2/detailCommon2"
                                + "?serviceKey=" + serviceKey + "&MobileOS=ETC&MobileApp=app&_type=json&contentId=" + id))
                        .timeout(Duration.ofSeconds(20)).build();
                String body = http.send(request, HttpResponse.BodyHandlers.ofString()).body();
                // 오류(키 거절, 호출 한도 초과 등)는 JSON 형식이나 resultCode가 다르므로 바로 멈춘다
                if (!Pattern.compile("\"resultCode\"\\s*:\\s*\"0000\"").matcher(body).find()) {
                    throw new IllegalStateException("TourAPI 오류 (contentId=" + id + "): "
                            + body.replace(key, "<KEY>").substring(0, Math.min(300, body.length())));
                }
                String overview = json.readTree(body).at("/response/body/items/item/0/overview").asText("").trim();
                if (overview.isEmpty()) {
                    empty++;
                } else {
                    update.setString(1, overview);
                    update.setString(2, id);
                    filled += update.executeUpdate();
                }
                Thread.sleep(100);
            }
            System.out.println("채움 " + filled + "곳, 소개글 없음 " + empty + "곳");
        }
    }

    private static Properties load(String path) throws Exception {
        Properties properties = new Properties();
        try (var reader = Files.newBufferedReader(Path.of(path), StandardCharsets.UTF_8)) {
            properties.load(reader);
        }
        return properties;
    }
}
