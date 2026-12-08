package cb;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import javax.servlet.http.*;
public class ComputeIfAbsent extends HttpServlet {
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        Map<String, String> cache = new HashMap<>();
        String v = cache.computeIfAbsent("k", x -> req.getParameter("b"));
        Runtime.getRuntime().exec(v);
    }
}
