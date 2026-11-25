-- 예약 취소 시 토스 환불에 사용할 결제 키 저장 컬럼.
-- spring.jpa.hibernate.ddl-auto=validate 이므로 앱 배포 전에 먼저 실행해야 합니다.
-- 기존 예약은 NULL이며, 취소해도 자동 환불되지 않습니다.

ALTER TABLE RESERVATION ADD (PAYMENT_KEY VARCHAR2(200));
