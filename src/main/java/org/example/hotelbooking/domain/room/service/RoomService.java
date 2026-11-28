package org.example.hotelbooking.domain.room.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.example.hotelbooking.domain.accommodation.entity.Accommodation;
import org.example.hotelbooking.domain.accommodation.repository.AccommodationRepository;
import org.example.hotelbooking.domain.room.dto.AvailableRoomResponse;
import org.example.hotelbooking.domain.room.dto.RoomManageDto;
import org.example.hotelbooking.domain.room.entity.Room;
import org.example.hotelbooking.domain.room.entity.RoomImage;
import org.example.hotelbooking.domain.room.entity.RoomInventory;
import org.example.hotelbooking.domain.room.repository.RoomImageRepository;
import org.example.hotelbooking.domain.room.repository.RoomInventoryRepository;
import org.example.hotelbooking.domain.room.repository.RoomRepository;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class RoomService {

    // 오늘부터 며칠 치 재고를 판매할지
    public static final int INVENTORY_DAYS = 90;

    private final RoomInventoryRepository roomInventoryRepository;
    private final RoomRepository roomRepository;
    private final RoomImageRepository roomImageRepository;
    private final AccommodationRepository accommodationRepository;

    public List<AvailableRoomResponse> getAvailableRooms(Long contentId, LocalDate date) {
        return roomInventoryRepository.findAvailableRooms(contentId, date)
                .stream()
                .map(AvailableRoomResponse::from)
                .collect(Collectors.toList());
    }

    // 시간이 지나도 항상 90일 치가 판매되도록 매일 자정(한국 시간)에 채운다.
    // 서버 시작 때도 실행해, 꺼져 있던 동안 빠진 날짜를 메운다. 동시에 실행돼도 유니크 인덱스가 중복을 막는다.
    @EventListener(ApplicationReadyEvent.class)
    @Scheduled(cron = "0 0 0 * * *", zone = "Asia/Seoul")
    @Transactional
    @CacheEvict(value = "stayListCache", allEntries = true)
    public void replenishInventory() {
        int inserted = roomInventoryRepository.insertMissingDates(
                LocalDate.now(ZoneId.of("Asia/Seoul")), INVENTORY_DAYS);
        log.info("객실 재고 자동 생성: {}건", inserted);
    }

    // 💡 1. 특정 숙소의 객실 목록 조회 (호스트 관리 화면용)
    public List<RoomManageDto.Response> getRoomsByAccommodation(String contentId) {
        List<Room> rooms = roomRepository.findByAccommodation_ContentId(contentId);
        return rooms.stream().map(room -> {
            List<String> urls = roomImageRepository
                    .findByRoom_RoomIdOrderByDisplayOrderAsc(room.getRoomId())
                    .stream()
                    .map(RoomImage::getImageUrl)
                    .toList();
            return RoomManageDto.Response.of(room, urls);
        }).toList();
    }

    // 💡 2. 호스트: 새 객실 추가 (ROOM + ROOM_IMAGE + 향후 90일 ROOM_INVENTORY 자동 생성)
    @Transactional
    @CacheEvict(value = "stayListCache", allEntries = true)
    public Long createRoom(String email, String contentId, RoomManageDto.SaveRequest request) {
        Accommodation accom = validateHostOwnership(email, contentId);

        Room room = Room.builder()
                .accommodation(accom)
                .roomTitle(request.getRoomTitle())
                .roomSize(request.getRoomSize())
                .roomBaseCount(request.getRoomBaseCount())
                .roomMaxCount(request.getRoomMaxCount())
                .pricePerNight(request.getPricePerNight())
                .build();

        Room savedRoom = roomRepository.save(room);

        // 객실 이미지 저장
        saveRoomImages(savedRoom, request.getImageUrls());

        // 오늘부터 90일 치 기본 객실 재고(ROOM_INVENTORY) 자동 세팅
        int stock = (request.getInitialStock() != null && request.getInitialStock() > 0)
                ? request.getInitialStock()
                : 5;
        LocalDate today = LocalDate.now();
        List<RoomInventory> inventories = new ArrayList<>();
        for (int i = 0; i < INVENTORY_DAYS; i++) {
            inventories.add(RoomInventory.builder()
                    .room(savedRoom)
                    .inventoryDate(today.plusDays(i))
                    .availableCount(stock)
                    .build());
        }
        roomInventoryRepository.saveAll(inventories);

        return savedRoom.getRoomId();
    }

    // 💡 3. 호스트: 기존 객실 정보 및 가격 수정
    @Transactional
    @CacheEvict(value = "stayListCache", allEntries = true)
    public void updateRoom(String email, Long roomId, RoomManageDto.SaveRequest request) {
        Room room = roomRepository.findById(roomId)
                .orElseThrow(() -> new IllegalArgumentException("존재하지 않는 객실입니다. id=" + roomId));

        validateHostOwnership(email, room.getAccommodation().getContentId());

        room.updateRoom(
                request.getRoomTitle(),
                request.getRoomSize(),
                request.getRoomBaseCount(),
                request.getRoomMaxCount(),
                request.getPricePerNight()
        );

        // 이미지 목록이 전달된 경우 기존 이미지 교체
        if (request.getImageUrls() != null) {
            // 💡 끝에 Bulk 를 붙여서 새 메서드를 호출하도록 변경!
            roomImageRepository.deleteByRoom_RoomIdBulk(roomId);
            saveRoomImages(room, request.getImageUrls());
        }
    }

    // 💡 4. 호스트: 객실 삭제
    @Transactional
    @CacheEvict(value = "stayListCache", allEntries = true)
    public void deleteRoom(String email, Long roomId) {
        Room room = roomRepository.findById(roomId)
                .orElseThrow(() -> new IllegalArgumentException("존재하지 않는 객실입니다. id=" + roomId));

        validateHostOwnership(email, room.getAccommodation().getContentId());

        // 🚀 for문이나 낱개 쿼리 없이 Bulk Delete 메서드 호출
        roomImageRepository.deleteByRoom_RoomIdBulk(roomId);
        roomInventoryRepository.deleteByRoom_RoomIdBulk(roomId);

        roomRepository.delete(room);
    }

    private Accommodation validateHostOwnership(String email, String contentId) {
        Accommodation accom = accommodationRepository.findById(contentId)
                .orElseThrow(() -> new IllegalArgumentException("존재하지 않는 숙소입니다."));
        if (accom.getHost() == null || !accom.getHost().getEmail().equals(email)) {
            throw new IllegalArgumentException("본인 소유의 숙소 객실만 관리할 수 있습니다.");
        }
        return accom;
    }

    private void saveRoomImages(Room room, List<String> imageUrls) {
        if (imageUrls == null || imageUrls.isEmpty()) return;
        int order = 1;
        for (String url : imageUrls) {
            if (url != null && !url.isBlank()) {
                roomImageRepository.save(RoomImage.builder()
                        .room(room)
                        .imageUrl(url.trim())
                        .displayOrder(order++)
                        .build());
            }
        }
    }
}