package com.example.lancerpick.product.media;

import java.util.concurrent.Semaphore;

/**
 * 서버 전체 동시 처리 한도. 기다리지 않고 바로 실패해(tryAcquire) 요청 스레드를 붙잡지 않는다. 메시지 큐 없이 t3.small 메모리·디스크를 보호한다.
 * 획득한 쪽이 반드시 {@link #release()}를 finally에서 호출한다.
 */
public class ConcurrencySlots {
    private final Semaphore permits;
    private final int capacity;

    public ConcurrencySlots(int capacity) {
        if (capacity < 1 || capacity > 64) throw new IllegalArgumentException("Invalid slot capacity");
        this.capacity = capacity;
        this.permits = new Semaphore(capacity);
    }

    public boolean tryAcquire() {
        return permits.tryAcquire();
    }

    public void release() {
        permits.release();
    }

    public int available() {
        return permits.availablePermits();
    }

    public int capacity() {
        return capacity;
    }
}
