package com.example.lancerpick.common.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Locale;
import java.util.function.Supplier;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.CsrfTokenRequestHandler;
import org.springframework.security.web.csrf.XorCsrfTokenRequestAttributeHandler;

/**
 * 기본 CSRF 처리(XOR 마스킹)를 그대로 쓰되, 멀티파트 요청에서는 토큰을 헤더에서만 찾는다. 기본 구현은 헤더가 없으면
 * {@code request.getParameter}를 호출하는데, 멀티파트에서 이 호출은 본문 전체를 파싱해 임시 디스크에 쓴다. 업로드 동시 처리 한도
 * (ProductMediaUploadLimitFilter)는 보안 체인 뒤에 있으므로, 헤더 없는 요청이 한도 밖에서 본문을 파싱하지 못하게 막는다. 프런트는 모든
 * 변경 요청에서 헤더로 토큰을 보낸다.
 */
public final class HeaderOnlyMultipartCsrfTokenRequestHandler implements CsrfTokenRequestHandler {
    private final XorCsrfTokenRequestAttributeHandler delegate = new XorCsrfTokenRequestAttributeHandler();

    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response, Supplier<CsrfToken> csrfToken) {
        delegate.handle(request, response, csrfToken);
    }

    @Override
    public String resolveCsrfTokenValue(HttpServletRequest request, CsrfToken csrfToken) {
        String contentType = request.getContentType();
        if (contentType != null && contentType.toLowerCase(Locale.ROOT).startsWith("multipart/")) {
            return delegate.resolveCsrfTokenValue(new HeaderOnly(request), csrfToken);
        }
        return delegate.resolveCsrfTokenValue(request, csrfToken);
    }

    private static final class HeaderOnly extends HttpServletRequestWrapper {
        HeaderOnly(HttpServletRequest request) {
            super(request);
        }

        @Override
        public String getParameter(String name) {
            return null;
        }
    }
}
