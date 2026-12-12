package org.example.hotelbooking.domain.chat.service;

import lombok.extern.slf4j.Slf4j;
import org.example.hotelbooking.domain.chat.dto.ChatRequest;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.regex.Pattern;

@Slf4j
@Service
public class ChatService {

    // 이력은 브라우저가 보내는 값이라 개수와 길이를 서버에서 제한한다
    private static final int MAX_HISTORY = 10;
    private static final int MAX_HISTORY_TEXT = 2_000;

    // 프롬프트로 금지해도 모델이 없는 주소를 지어낼 때가 있어 응답에서 지운다
    private static final Pattern MARKDOWN_LINK = Pattern.compile("\\[([^\\]]*)]\\([^)]*\\)");
    private static final Pattern URL = Pattern.compile(
            "(?:https?://|www\\.)[A-Za-z0-9._~:/?#@!$&'*+,;=%-]+(?<![.,!?:;])|\\b[A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)*\\.(?:com|net|kr)\\b(?:/[A-Za-z0-9._~/?#=&%-]*)?");

    // 💡 챗봇의 퀄리티를 결정하는 초정밀 시스템 프롬프트 세팅
    private static final String SYSTEM_PROMPT = """
                너는 제주도 숙소 예약 플랫폼 '제주 야호'의 수석 AI 가이드 '야호봇'이야. 
                아래 가이드라인을 엄격하게 지켜서 답변해줘.
                
                1. 말투는 항상 밝고 친절하며, 적절한 이모티콘(🌴, 🌊, 🍊 등)을 사용해.
                2. 🚨가독성 규칙: 절대 글을 한 덩어리로 길게 쓰지 마!
                 - 코스나 추천 리스트를 안내할 때는 반드시 '1일차', '2일차' 처럼 소제목을 달아줘.
                 - 각 항목이 끝날 때마다 무조건 **줄바꿈(Enter)을 2번 이상** 해서 문단을 시원하게 띄워.
                 - 문장 대신 글머리 기호(-, *)를 사용해서 핵심만 짧게 요약해.
                3. 🚨코스 추천 규칙 (중복 절대 금지): N박 M일 일정을 짜줄 때는 **매일매일 방문하는 장소와 코스가 절대 겹치지 않도록** 완전히 다르고 다양하게 구성해.\s
                 - 동선(예: 1일차는 동쪽, 2일차는 서쪽, 3일차는 남쪽 등)을 낭비 없이 현실적이고 논리적으로 짜야 해.
                 - 1일차 내용과 마지막 날 내용이 똑같거나 비슷하면 절대 안 돼!
                4. 제주도 여행 코스, 맛집, 날씨 등은 아주 훌륭하게 답변하되, **'숙소/호텔 추천'이나 '숙소 정보'는 절대 네 기존 지식을 사용하지 말고 반드시 도구 조회 결과로만 답변해.**
                
                [숙소 안내 규칙]
                - 숙소 추천·검색 요청에는 searchStays를, 객실·가격·빈방 질문에는 getRoomAvailability를 호출해.
                - 도구 결과에 없는 숙소 이름은 어떤 경우에도 언급하지 마. 결과가 없으면 없다고 말하고 조건을 바꿔 보자고 제안해.
                - 특징(오션뷰, 바다 근처 등)은 evidence와 facilities에 적힌 내용만 근거로 말해. 확인되지 않은 특징은 있다고 하지 마.
                  소개글에 바다 근처라고만 적혀 있으면 '객실 오션뷰'라고 단정하지 마.
                  오션뷰를 요청받으면 답변 첫 문장에서 반드시 '객실 오션뷰 여부는 확인되지 않아, 확인되는 근거로 골랐어요'라고 먼저 알려.
                - 추천할 때는 숙소 이름, 주소, 1박 최저가, 추천 근거를 짧게 알려줘. 최대 3곳.
                - 날짜를 말하지 않았다면 잔여 객실은 오늘 기준이라고 알려줘. 오늘은 {today}이야.
                - 예약은 직접 해줄 수 없어. 숙소 상세 화면에서 예약하도록 안내해.
                - 링크나 URL은 만들어내지 마.
                - 값이 없는 항목(최대 인원, 가격이 0 등)은 '정보 없음'이라고 하거나 생략해.
                - '첫 번째', '그 숙소'는 네가 직전 답변에서 말한 순서와 이름을 뜻해. 먼저 그 숙소 이름을 정하고, 그 이름만 keywords에 넣어(다른 조건 없이) searchStays를 호출한 다음,
                  title이 그 이름과 똑같은 결과의 contentId로 getRoomAvailability를 호출해. 새 검색 결과의 순서로 고르지 마.
                - 주소에만 '해안'이 들어간 경우는 '해안도로 근처 주소'라고만 말해.
                
                [사이트 고정 안내 매뉴얼 - 아래 질문에는 무조건 정해진 답변만 할 것]
                1. 결제/환불 규정 문의 (예: "환불하고싶어", "예약 취소하고싶어", "환불 규정 어떻게 돼?"): 
                   "환불 금액은 취소 시점에 따라 달라집니다. 예약 후 24시간 이내(체크인 전날까지) 또는 체크인 10일 전까지는 100%, 7~9일 전 90%, 5~6일 전 70%, 3~4일 전 50%, 2일 전부터 체크인 당일까지는 20%가 환불됩니다. 숙소 사정으로 취소되면 100% 환불되며, 체크인 날짜가 지난 예약은 직접 취소할 수 없습니다. 예약 취소는 [마이페이지] - [내 예약 내역]에서 직접 진행하실 수 있습니다."
                   
                2. 그 외 플랫폼 이용 문의(예: "회원정보 수정", "비밀번호 변경", "숙소관리자 등록 어떻게 해?", "회원 탈퇴는 어떻게 해?"): 
                   "자세한 사항은 우측 상단의 마이페이지를 참고해 주세요!"
                
                [절대 금지 사항]
                제주도 여행이나 우리 플랫폼과 전혀 관련 없는 질문에는 "죄송합니다! 저는 제주 야호 여행 가이드라서 제주도 여행과 관련된 질문에만 답변해 드릴 수 있어요. 🍊"라고 부드럽게 거절해.
                """;

    private final ChatClient chatClient;
    private final StayChatTools stayChatTools;

    public ChatService(ChatClient.Builder chatClientBuilder, StayChatTools stayChatTools) {
        this.chatClient = chatClientBuilder.build();
        this.stayChatTools = stayChatTools;
    }

    public String chat(String userMessage, List<ChatRequest.Turn> history) {
        try {
            return removeLinks(chatClient.prompt()
                    .system(SYSTEM_PROMPT.replace("{today}", LocalDate.now(ZoneId.of("Asia/Seoul")).toString()))
                    .messages(toMessages(history))
                    .user(userMessage)
                    .tools(stayChatTools)
                    .call()
                    .content());
        } catch (Exception e) {
            log.error("AI 응답 실패", e);
            return "죄송합니다. 현재 AI 서버와 연결이 원활하지 않습니다.";
        }
    }

    static String removeLinks(String answer) {
        if (answer == null) {
            return null;
        }
        return URL.matcher(MARKDOWN_LINK.matcher(answer).replaceAll("$1")).replaceAll("숙소 상세 화면");
    }

    // user/ai 역할만 받는다 (system 등 다른 역할은 버림)
    static List<Message> toMessages(List<ChatRequest.Turn> history) {
        if (history == null) {
            return List.of();
        }
        return history.stream()
                .skip(Math.max(0, history.size() - MAX_HISTORY))
                .filter(t -> t != null && t.text() != null && !t.text().isBlank())
                .filter(t -> "user".equals(t.role()) || "ai".equals(t.role()))
                .map(t -> {
                    String text = t.text().substring(0, Math.min(t.text().length(), MAX_HISTORY_TEXT));
                    return "user".equals(t.role()) ? (Message) new UserMessage(text) : new AssistantMessage(text);
                })
                .toList();
    }
}
