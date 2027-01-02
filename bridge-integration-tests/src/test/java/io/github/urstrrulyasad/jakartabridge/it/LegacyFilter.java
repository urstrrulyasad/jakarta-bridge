package io.github.urstrrulyasad.jakartabridge.it;

import javax.servlet.*;
import java.io.IOException;

/** Synthetic, locally authored legacy servlet callback implementation. */
public final class LegacyFilter implements Filter {
    private String prefix;
    private boolean destroyed;

    @Override public void init(FilterConfig config) {
        prefix = config.getInitParameter("prefix");
    }

    @Override public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        request.setAttribute("migration", prefix + request.getParameter("q"));
        chain.doFilter(request, response);
    }

    @Override public void destroy() {
        destroyed = true;
    }

    public boolean destroyed() { return destroyed; }
}
