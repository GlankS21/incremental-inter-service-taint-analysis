package cb;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import javax.servlet.http.*;
public class MapForEach extends HttpServlet {
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        Map<String, String> m = new HashMap<>();
        m.put("k", req.getParameter("c"));
        m.forEach((k, v) -> runValue(v));
    }
    static void runValue(String cmd) {
        try { Runtime.getRuntime().exec(cmd); } catch (IOException e) { }
    }
}
