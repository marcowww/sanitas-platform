package com.healthcare.staffing.shared.logging;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;

import java.io.IOException;

/**
 * Servlet filter binding a validated {@code X-Correlation-Id} into SLF4J {@link MDC}
 * and echoing it on the HTTP response, clearing MDC cleanly after request completion.
 */
public class CorrelationIdServletFilter implements Filter {

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        String incoming = (request instanceof HttpServletRequest httpReq)
                ? httpReq.getHeader(CorrelationIds.HEADER_NAME)
                : null;
        String correlationId = CorrelationIds.normalizeOrGenerate(incoming);

        MDC.put(CorrelationIds.MDC_KEY, correlationId);
        if (response instanceof HttpServletResponse httpResp) {
            httpResp.setHeader(CorrelationIds.HEADER_NAME, correlationId);
        }
        try {
            chain.doFilter(request, response);
        } finally {
            MDC.remove(CorrelationIds.MDC_KEY);
        }
    }
}
