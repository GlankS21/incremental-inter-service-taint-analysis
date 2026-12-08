package cb;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import javax.servlet.http.*;
public class ForEachClean extends HttpServlet {
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        List<String> dirty = new ArrayList<>();
        dirty.add(req.getParameter("d"));
        List<String> names = new ArrayList<>();
        names.add("ls");
        names.forEach(n -> runClean(n));
        resp.setStatus(dirty.size());
    }
    static void runClean(String cmd) {
        try { Runtime.getRuntime().exec(cmd); } catch (IOException e) { }
    }
}
