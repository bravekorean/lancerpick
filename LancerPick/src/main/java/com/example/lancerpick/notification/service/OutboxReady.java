package com.example.lancerpick.notification.service;

/** 저장된 아웃박스가 커밋된 후 처리기를 깨우는 신호. 누락돼도 기존 주기 처리가 회수한다. */
record OutboxReady(long eventId) {}
