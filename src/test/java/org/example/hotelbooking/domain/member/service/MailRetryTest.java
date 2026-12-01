package org.example.hotelbooking.domain.member.service;

import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.util.ReflectionTestUtils;
import org.thymeleaf.TemplateEngine;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class MailRetryTest {

    private final JavaMailSender sender = mock(JavaMailSender.class);
    private final TemplateEngine templates = mock(TemplateEngine.class);
    private final MailService mail = new MailService(sender, templates);
    private final List<String> subjects = new ArrayList<>();

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(mail, "fromEmail", "from@example.test");
        ReflectionTestUtils.setField(mail, "appDomain", "http://localhost");
        if (org.springframework.util.ReflectionUtils.findField(MailService.class, "adminEmail") != null) {
            ReflectionTestUtils.setField(mail, "adminEmail", "admin@example.test");
        }
        when(sender.createMimeMessage()).thenAnswer(i -> new MimeMessage((Session) null));
        when(templates.process(anyString(), any())).thenReturn("<p>mail</p>");
    }

    private void failTimes(int failures) {
        AtomicInteger calls = new AtomicInteger();
        doAnswer(invocation -> {
            subjects.add(((MimeMessage) invocation.getArgument(0)).getSubject());
            if (calls.incrementAndGet() <= failures) throw new MailSendException("일시 오류");
            return null;
        }).when(sender).send(any(MimeMessage.class));
    }

    private void sendConfirmation() {
        mail.sendReservationConfirmation("guest@example.test", "손님", 1L, "C1", "숙소", "주소", "000",
                "15:00", "11:00", "객실", LocalDate.of(2027, 1, 1), LocalDate.of(2027, 1, 2), 10_000);
    }

    @Test
    @DisplayName("일시적인 오류로 확정 메일이 실패하면 다시 보낸다")
    void retriesTemporaryFailure() {
        failTimes(2);

        sendConfirmation();

        assertThat(subjects).hasSize(3).allMatch(s -> s.contains("확정"));
    }

    @Test
    @DisplayName("세 번 모두 실패하면 관리자에게 알린다")
    void alertsAdminAfterThreeFailures() {
        failTimes(3);

        sendConfirmation();

        assertThat(subjects).hasSize(4);
        assertThat(subjects.get(3)).contains("[관리자]");
    }
}
