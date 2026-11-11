package de.fittrack.web.filter;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Proxy;

/** Testzugang zum LocalOnlyFilter: Prüfung einer Adresse und Antwortstatus für eine Anfrage von dort. */
public final class LocalOnlyFilterAccess {

    private LocalOnlyFilterAccess() {
    }

    public static boolean isLoopback(String address) {
        return LocalOnlyFilter.isLoopback(address);
    }

    /** Status, den der Filter für eine Anfrage von dieser Adresse setzt (200 = durchgelassen). */
    public static int statusFor(String remoteAddr) {
        int[] status = {200};
        HttpServletRequest req = (HttpServletRequest) Proxy.newProxyInstance(LocalOnlyFilterAccess.class.getClassLoader(),
                new Class<?>[] {HttpServletRequest.class}, (p, m, a) -> m.getName().equals("getRemoteAddr") ? remoteAddr : null);
        HttpServletResponse res = (HttpServletResponse) Proxy.newProxyInstance(LocalOnlyFilterAccess.class.getClassLoader(),
                new Class<?>[] {HttpServletResponse.class}, (p, m, a) -> {
                    if (m.getName().equals("setStatus")) status[0] = (Integer) a[0];
                    if (m.getName().equals("getWriter")) return new PrintWriter(new StringWriter());
                    return m.getReturnType() == boolean.class ? false : null;
                });
        try {
            new LocalOnlyFilter().doFilter(req, res, (rq, rs) -> { });
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        return status[0];
    }
}
