package org.example.hotelbooking.domain.member.service;

import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.MailException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;

import java.io.UnsupportedEncodingException;
import java.text.NumberFormat;
import java.time.Duration;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Locale;

@Slf4j
@Service
@RequiredArgsConstructor
public class MailService {

    private final JavaMailSender javaMailSender;
    private final TemplateEngine templateEngine; // 💡 Thymeleaf 템플릿 엔진 주입
    @Value("${app.domain:http://localhost:5173}")
    private String appDomain;

    @Value("${spring.mail.username}")
    private String fromEmail;

    // 관리자 알림 받는 주소. 따로 설정하지 않으면 발신 계정으로 받는다
    @Value("${app.alert.email:${spring.mail.username}}")
    private String adminEmail;

    private static final int CONFIRMATION_ATTEMPTS = 3;

    public void sendAuthCode(String toEmail, String code) {
        MimeMessage mimeMessage = javaMailSender.createMimeMessage();

        try {
            MimeMessageHelper helper = new MimeMessageHelper(mimeMessage, false, "UTF-8");

            helper.setFrom(fromEmail, "제주 야호");
            helper.setTo(toEmail);
            helper.setSubject("[제주 야호] 비밀번호 찾기 인증번호 안내");

            // 💡 템플릿 변수 매핑 및 HTML 렌더링
            Context context = new Context();
            context.setVariable("code", code);
            String htmlContent = templateEngine.process("mail/password-reset", context);

            helper.setText(htmlContent, true);

            javaMailSender.send(mimeMessage);
            log.info("인증 메일 발송 완료 -> 수신자: {}", toEmail);

        } catch (MessagingException | UnsupportedEncodingException | MailException e) {
            log.error("메일 발송 중 오류 발생: {}", e.getMessage(), e);
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.BAD_GATEWAY, "이메일 발송에 실패했습니다. 관리자에게 문의하세요.", e);
        }
    }

    public record ReservationConfirmation(
            String toEmail, String guestName, Long reservationId, String contentId, String stayTitle,
            String stayAddr, String stayTel, String checkinTime, String checkoutTime, String roomTitle,
            LocalDate checkInDate, LocalDate checkOutDate, Integer totalPrice) {}

    // 💡 2. 숙소 예약 완료 안내 이메일. 아웃박스 테이블이 없을 때의 대체 경로: 메모리에서 3번 시도한다 (비동기)
    @Async
    public void sendReservationConfirmation(
            String toEmail,
            String guestName,
            Long reservationId,
            String contentId,
            String stayTitle,
            String stayAddr,
            String stayTel,
            String checkinTime,
            String checkoutTime,
            String roomTitle,
            LocalDate checkInDate,
            LocalDate checkOutDate,
            Integer totalPrice
    ) {
        ReservationConfirmation confirmation = new ReservationConfirmation(toEmail, guestName, reservationId, contentId,
                stayTitle, stayAddr, stayTel, checkinTime, checkoutTime, roomTitle, checkInDate, checkOutDate, totalPrice);
        for (int attempt = 1; attempt <= CONFIRMATION_ATTEMPTS; attempt++) {
            if (sendConfirmationOnce(confirmation)) {
                return;
            }
            log.error("❌ 예약 확정 이메일 발송 실패 {}/{}회 (예약 ID: {})", attempt, CONFIRMATION_ATTEMPTS, reservationId);
            if (attempt < CONFIRMATION_ATTEMPTS && !pause(Duration.ofSeconds(2L * attempt))) {
                break;
            }
        }
        sendAdminAlert("예약 확정 메일 발송 실패", "예약 ID " + reservationId + "의 확정 메일을 보내지 못했습니다.");
    }

    /** 한 번 보낸다. 보냈거나 보낼 필요가 없으면 true, 실패하면 false. (다시 보내는 것은 호출한 쪽이 정한다) */
    public boolean sendConfirmationOnce(ReservationConfirmation c) {
        // 카카오 가짜 이메일(@hotel.com)인 경우 실제 발송 생략
        if (c.toEmail() == null || (c.toEmail().startsWith("kakao_") && c.toEmail().endsWith("@hotel.com"))) {
            log.info("소셜 로그인 가짜 이메일 계정이므로 예약 확인 메일 발송을 생략합니다: {}", c.toEmail());
            return true;
        }

        MimeMessage mimeMessage = javaMailSender.createMimeMessage();
        try {
            MimeMessageHelper helper = new MimeMessageHelper(mimeMessage, false, "UTF-8");

            helper.setFrom(fromEmail, "제주 야호");
            helper.setTo(c.toEmail());
            helper.setSubject("[제주 야호] '" + c.stayTitle() + "' 숙소 예약이 확정되었습니다.");

            long nights = Math.max(1, ChronoUnit.DAYS.between(c.checkInDate(), c.checkOutDate()));
            String reservationNo = "#" + c.checkInDate().toString().replace("-", "") + "-" + String.format("%04d", c.reservationId());
            String formattedPrice = NumberFormat.getNumberInstance(Locale.KOREA).format(c.totalPrice() != null ? c.totalPrice() : 0) + "원";

            Context context = new Context();
            context.setVariable("guestName", c.guestName());
            context.setVariable("reservationNo", reservationNo);
            context.setVariable("stayTitle", c.stayTitle());
            context.setVariable("stayAddr", c.stayAddr() != null ? c.stayAddr() : "제주특별자치도");
            context.setVariable("stayTel", c.stayTel() != null ? c.stayTel() : "숙소 문의");
            context.setVariable("checkinTime", c.checkinTime() != null ? c.checkinTime() : "15:00");
            context.setVariable("checkoutTime", c.checkoutTime() != null ? c.checkoutTime() : "11:00");
            context.setVariable("roomTitle", c.roomTitle());
            context.setVariable("checkInDate", c.checkInDate().toString());
            context.setVariable("checkOutDate", c.checkOutDate().toString());
            context.setVariable("nights", nights);
            context.setVariable("totalPriceFormatted", formattedPrice);

            // 💡 프론트엔드 바로가기 링크 세팅
            context.setVariable("myReservationsUrl", appDomain + "/my-reservations");
            context.setVariable("stayDetailUrl", appDomain + "/stays/" + c.contentId());

            String htmlContent = templateEngine.process("mail/reservation-confirm", context);
            helper.setText(htmlContent, true);

            javaMailSender.send(mimeMessage);
            log.info("✅ 예약 확정 이메일 발송 완료 -> 수신자: {}, 예약번호: {}", c.toEmail(), reservationNo);
            return true;
        } catch (Exception e) {
            log.error("❌ 예약 확정 이메일 발송 실패 (수신자: {}): {}", c.toEmail(), e.getMessage());
            return false;
        }
    }

    private static boolean pause(Duration duration) {
        try {
            Thread.sleep(duration);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    // 관리자에게 보내는 알림. 실패해도 호출한 쪽에는 예외를 던지지 않는다
    @Async
    public void sendAdminAlert(String subject, String body) {
        try {
            MimeMessage mimeMessage = javaMailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(mimeMessage, false, "UTF-8");
            helper.setFrom(fromEmail, "제주 야호");
            helper.setTo(adminEmail);
            helper.setSubject("[제주 야호][관리자] " + subject);
            helper.setText(body);
            javaMailSender.send(mimeMessage);
        } catch (Exception e) {
            log.error("관리자 알림 메일 발송 실패 - {}: {}", subject, body, e);
        }
    }
}
