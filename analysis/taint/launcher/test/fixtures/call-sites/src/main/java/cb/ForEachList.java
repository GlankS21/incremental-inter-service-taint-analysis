package cb;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import javax.servlet.http.*;
public class ForEachList extends HttpServlet {
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        List<String> names = new ArrayList<>();
        names.add(req.getParameter("a"));
        names.forEach(n -> run(n));
    }
    static void run(String cmd) {
        try { Runtime.getRuntime().exec(cmd); } catch (IOException e) { }
    }
}
