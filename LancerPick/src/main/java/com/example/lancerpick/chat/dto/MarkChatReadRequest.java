package com.example.lancerpick.chat.dto;

/** 화면에 실제로 표시한 마지막 메시지 순번. 다른 ID와 같이 JSON 문자열로 받는다. */
public record MarkChatReadRequest(String sequence) {}
