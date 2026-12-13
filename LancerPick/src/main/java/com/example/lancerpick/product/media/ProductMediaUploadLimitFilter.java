package com.example.lancerpick.product.media;

import com.example.lancerpick.common.security.SecurityErrorWriter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.http.HttpHeaders;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 업로드 동시 처리 한도. Spring Security 필터 체인 바로 뒤, DispatcherServlet(멀티파트 파싱 지점) 앞에 등록한다
 * ({@link ProductMediaWebConfiguration}). 그래서 슬롯 범위는 멀티파트 본문 수신(임시 디스크 쓰기)부터 형식 검사·저장소 업로드·DB 기록까지
 * 전체다. 로그인·CSRF에 실패한 요청은 보안 체인에서 본문을 읽기 전에 끝나므로 슬롯을 쓰지 않는다(CSRF는 멀티파트에서 헤더로만 받는다).
 *
 * <p>본문을 읽기 전에: Content-Length가 없으면 411, 요청 한도를 넘으면 413, 슬롯이 없으면 기다리지 않고 409 RESOURCE_BUSY.
 */
public class ProductMediaUploadLimitFilter extends OncePerRequestFilter {
    static final String PATH = "/api/product-media";

    private final ConcurrencySlots slots;
    private final SecurityErrorWriter errors;
    private final long maxRequestBytes;

    public ProductMediaUploadLimitFilter(ConcurrencySlots slots, SecurityErrorWriter errors, long maxRequestBytes) {
        this.slots = slots;
        this.errors = errors;
        this.maxRequestBytes = maxRequestBytes;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !"POST".equals(request.getMethod())
                || !(PATH.equals(request.getRequestURI())
                        || "/api/order-media".equals(request.getRequestURI())
                        || request.getRequestURI().matches("^/api/orders/[^/]+/media$"));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        long length = request.getContentLengthLong();
        if (length < 0) {
            errors.write(request, response, 411, "CONTENT_LENGTH_REQUIRED", "업로드 요청 길이를 확인해 주세요.");
            return;
        }
        if (length > maxRequestBytes) {
            errors.write(request, response, 413, "PAYLOAD_TOO_LARGE", "파일이 너무 커요. 크기 제한을 확인해 주세요.");
            return;
        }
        if (!slots.tryAcquire()) {
            response.setHeader(HttpHeaders.RETRY_AFTER, "1");
            errors.write(request, response, 409, "RESOURCE_BUSY", "업로드 요청이 많아요. 잠시 후 다시 시도해 주세요.");
            return;
        }
        try {
            chain.doFilter(request, response);
        } finally {
            slots.release();
        }
    }
}
