package cb;
import java.io.IOException;
import javax.servlet.http.*;
public class FormatHelper extends HttpServlet {
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        Runtime.getRuntime().exec(label("z"));
        Runtime.getRuntime().exec(fmt("cat %s", "/etc/hosts"));
    }
    static String label(String v) {
        return String.format("cat %s", v);
    }
    static String fmt(String f, Object... args) {
        return String.format(f, args);
    }
}
