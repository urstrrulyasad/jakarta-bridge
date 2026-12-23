package io.github.urstrrulyasad.jakartabridge.it;
/** Synthetic fixture compiled against legacy Java EE APIs. */
public class LegacyBean {
    private boolean initialized;
    @javax.annotation.PostConstruct public void init() { initialized=true; }
    public boolean initialized() { return initialized; }
    public String query(javax.servlet.ServletRequest request) { return request.getParameter("q"); }
    public javax.sql.DataSource dataSource() { return null; }
}
