package org.example.hotelbooking.domain.chat.service;

import lombok.RequiredArgsConstructor;
import org.example.hotelbooking.domain.accommodation.dto.StayDetailResponseDto;
import org.example.hotelbooking.domain.accommodation.dto.StayResponseDto;
import org.example.hotelbooking.domain.accommodation.entity.AccommodationStatus;
import org.example.hotelbooking.domain.accommodation.repository.AccommodationRepository;
import org.example.hotelbooking.domain.accommodation.service.StayService;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * 챗봇이 호출하는 조회 전용 도구. 화면과 같은 StayService를 써서 승인된 숙소와 실제 재고만 돌려준다.
 */
@Component
@RequiredArgsConstructor
public class StayChatTools {

    private static final int MAX_RESULTS = 8;
    private static final int SNIPPET_RADIUS = 60;
    // 프론트(data/stays.ts)의 숙박 유형 코드와 같다
    private static final Map<String, String> TYPE_CODES = Map.of(
            "호텔", "AC01", "콘도/리조트", "AC02", "펜션/민박", "AC03",
            "모텔", "AC04", "캠핑", "AC05", "호스텔/게스트하우스", "AC06");

    private final StayService stayService;
    private final AccommodationRepository accommodationRepository;

    public record StaySummary(String contentId, String title, String type, String address, Number lowestPricePerNight,
                              Long remainingRooms, String facilities, List<String> matchedKeywords, String evidence) {}

    public record SearchResult(int totalCount, String note, List<StaySummary> stays) {}

    public record RoomSummary(String roomTitle, String maxGuests, Integer pricePerNight, Integer availableCount) {}

    public record RoomAvailability(String title, LocalDate checkIn, LocalDate checkOut, List<RoomSummary> rooms) {}

    @Tool(description = "제주 야호에 등록된 숙소를 검색한다. 숙소를 추천하거나 안내할 때는 반드시 이 결과 안에서만 답한다.")
    public SearchResult searchStays(
            @ToolParam(required = false, description = "주소에 포함될 지역명. 예: 애월, 서귀포, 성산") String region,
            @ToolParam(required = false, description = "숙박 유형: 호텔, 콘도/리조트, 펜션/민박, 모텔, 캠핑, 호스텔/게스트하우스 중 하나") String type,
            @ToolParam(required = false, description = "원하는 특징을 찾을 낱말과 동의어. 숙소 이름·주소·소개글·시설에서 찾는다. "
                    + "예: 오션뷰나 바다 근처라면 [\"오션\",\"바다\",\"해변\",\"해안\",\"비치\"]") List<String> keywords,
            @ToolParam(required = false, description = "체크인 날짜 yyyy-MM-dd. 사용자가 날짜를 말했을 때만") String checkIn,
            @ToolParam(required = false, description = "체크아웃 날짜 yyyy-MM-dd") String checkOut,
            @ToolParam(required = false, description = "인원 수") Integer guests) {

        LocalDate from = parse(checkIn);
        LocalDate to = parse(checkOut);
        if (from != null && to == null) {
            to = from.plusDays(1);
        }
        List<StayResponseDto> found = stayService.searchWithFullOverview(
                region, type == null ? null : TYPE_CODES.getOrDefault(type, type), null, from, to, guests);

        List<String> words = keywords == null ? List.of() : keywords.stream().filter(w -> w != null && !w.isBlank()).toList();
        List<StaySummary> all = found.stream().map(stay -> summarize(stay, words)).toList();
        List<StaySummary> matched = all.stream()
                .filter(s -> !s.matchedKeywords().isEmpty())
                .sorted(Comparator.comparingInt((StaySummary s) -> s.matchedKeywords().size()).reversed())
                .toList();

        String note = from == null ? "날짜를 지정하지 않아 remainingRooms는 오늘 기준이다." : "";
        List<StaySummary> result = words.isEmpty() ? all : matched;
        if (!words.isEmpty() && !matched.isEmpty()) {
            note += " matchedKeywords는 이름·주소·소개글·시설의 글자가 일치했다는 뜻일 뿐이다. 객실 전망은 확인되지 않았으므로 "
                    + "'오션뷰 숙소'라고 말하지 말고, 어디에서 일치했는지(예: 해안도로 주소)를 근거로 알려야 한다.";
        }
        if (!words.isEmpty() && matched.isEmpty() && !all.isEmpty()) {
            note += " 요청한 특징이 확인되는 숙소가 없다. 아래는 다른 조건만 맞는 숙소이며, 특징이 확인되지 않았다고 알려야 한다.";
            result = all;
        }
        return new SearchResult(result.size(), note.trim(), result.stream().limit(MAX_RESULTS).toList());
    }

    @Tool(description = "searchStays로 찾은 숙소 한 곳의 객실별 1박 가격, 최대 인원, 예약 가능한 객실 수를 조회한다.")
    public RoomAvailability getRoomAvailability(
            @ToolParam(description = "searchStays 결과의 contentId. 모르면 지어내지 말고 searchStays를 먼저 호출해 얻는다") String contentId,
            @ToolParam(required = false, description = "체크인 날짜 yyyy-MM-dd. 없으면 오늘") String checkIn,
            @ToolParam(required = false, description = "체크아웃 날짜 yyyy-MM-dd. 없으면 체크인 다음 날") String checkOut) {

        // 상세 조회는 승인 여부를 거르지 않으므로 여기서 확인한다
        if (accommodationRepository.findById(contentId)
                .filter(a -> a.getApprovalStatus() == AccommodationStatus.APPROVED).isEmpty()) {
            throw new IllegalArgumentException("숙소를 찾을 수 없습니다.");
        }
        LocalDate from = Objects.requireNonNullElse(parse(checkIn), LocalDate.now());
        LocalDate to = parse(checkOut);
        if (to == null || !to.isAfter(from)) {
            to = from.plusDays(1);
        }
        StayDetailResponseDto detail = stayService.getStayDetail(contentId, from, to);
        return new RoomAvailability(detail.getTitle(), from, to, detail.getRooms().stream()
                // 최대 인원 0은 정보가 없다는 뜻이라 보내지 않는다
                .map(r -> new RoomSummary(r.getRoomTitle(), "0".equals(r.getRoomMaxCount()) ? null : r.getRoomMaxCount(), r.getPricePerNight() == null || r.getPricePerNight() == 0 ? null : r.getPricePerNight(), r.getAvailableCount()))
                .toList());
    }

    private static LocalDate parse(String date) {
        return date == null || date.isBlank() ? null : LocalDate.parse(date);
    }

    private static StaySummary summarize(StayResponseDto stay, List<String> words) {
        String text = Stream.of(stay.getTitle(), stay.getAddr(), stay.getSubFacility(), stay.getRoomType(), stay.getOverview())
                .filter(Objects::nonNull)
                .collect(Collectors.joining(" / "));
        List<String> matched = words.stream().filter(text::contains).toList();
        String evidence = evidence(stay.getOverview(), text, matched);
        return new StaySummary(stay.getContentId(), stay.getTitle(), typeName(stay.getLodgingType()), stay.getAddr(),
                known(stay.getBasePrice()), stay.getRemainingRooms(), stay.getSubFacility(), matched, evidence);
    }

    // 추천 근거로 쓸 수 있게 일치한 낱말 주변만 잘라 보낸다.
    // 주소·이름보다 설명이 담긴 소개글의 일치를 먼저 쓰고, 일치가 없으면 소개글 앞부분을 보낸다.
    static String evidence(String overview, String allText, List<String> matched) {
        String intro = Objects.requireNonNullElse(overview, "");
        String word = matched.stream().filter(intro::contains).findFirst().orElse(null);
        String source = word != null || matched.isEmpty() ? intro : allText;
        if (word == null && !matched.isEmpty()) {
            word = matched.get(0);
        }
        int at = word == null ? 0 : source.indexOf(word);
        return source.substring(Math.max(0, at - SNIPPET_RADIUS), Math.min(source.length(), at + SNIPPET_RADIUS * 2));
    }

    // 가격 0은 정보가 없다는 뜻이다
    private static Number known(BigDecimal price) {
        return price == null || price.signum() == 0 ? null : price;
    }

    private static String typeName(String code) {
        return TYPE_CODES.entrySet().stream().filter(e -> e.getValue().equals(code))
                .map(Map.Entry::getKey).findFirst().orElse(code);
    }
}
