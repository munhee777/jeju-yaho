package org.example.hotelbooking.domain.chat.dto;

import java.util.List;

public record ChatRequest(String message, List<Turn> history) {

    public record Turn(String role, String text) {}
}
