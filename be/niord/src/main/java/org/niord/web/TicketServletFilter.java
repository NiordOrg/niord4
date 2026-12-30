/*
 * Copyright 2016 Danish Maritime Authority.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *       http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.niord.web;

import org.niord.core.user.TicketService;
import org.slf4j.Logger;

import jakarta.inject.Inject;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.FilterConfig;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.annotation.WebFilter;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.util.UriComponentsBuilder;

import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;

/**
 * If the address of a request carries a "ticket" parameter, attempt to set the current ticket data (domain, user,
 * roles) in a thread local.
 *
 * <p>The ticket is read from the query string and nowhere else: a ticket belongs to a link the browser opens. The
 * filter runs before the sign-in is checked, and asking the request for a parameter would make the server take in
 * a form or multipart body to look for it there.
 */
@WebFilter(urlPatterns={"/rest/*"})
public class TicketServletFilter implements Filter {

    private final static String TICKET_PARAM = "ticket";

    org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(TicketServletFilter.class);

    @Inject
    TicketService ticketService;

    /** {@inheritDoc} */
    @Override
    public void init(FilterConfig filterConfig) throws ServletException {
    }

    /** {@inheritDoc} */
    @Override
    public void destroy() {
    }

    /**
     * Main filter method
     * @param req the request
     * @param res the response
     * @param chain the filter chain
     */
    @Override
    public void doFilter(ServletRequest req, ServletResponse res, FilterChain chain) throws IOException, ServletException {

        HttpServletRequest request = (HttpServletRequest)req;
        boolean ticketResolved = ticketService.resolveTicketForCurrentThread(ticketOf(request.getQueryString()));
        if (ticketResolved) {
            // DEBUG, as ticket issuance is: anyone can mint and redeem a ticket, so one line per
            // ticket at INFO would let request volume alone drive log volume.
            log.debug("Ticket resolved for request {}", request.getRequestURI());
        }

        try {
            // Proceed with the request
            chain.doFilter(req, res);
        } finally {
            if (ticketResolved) {
                ticketService.removeTicketForCurrentThread();
            }
        }
    }

    /**
     * The value of the first "ticket" parameter of a query string, its name and value URL-decoded as any parameter's
     * @param queryString the query string as the client sent it, or null when the address has none
     * @return the ticket, or null when the query names none or its value cannot be decoded
     */
    static String ticketOf(String queryString) {
        if (queryString == null) {
            return null;
        }
        return UriComponentsBuilder.newInstance().query(queryString).build().getQueryParams().entrySet().stream()
                .filter(param -> TICKET_PARAM.equals(decode(param.getKey())))
                .findFirst()
                .map(param -> decode(param.getValue().getFirst()))
                .orElse(null);
    }

    /** URL-decodes a name or value of the query; null when there is none or it is not valid URL encoding */
    private static String decode(String encoded) {
        try {
            return encoded == null ? null : URLDecoder.decode(encoded, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
